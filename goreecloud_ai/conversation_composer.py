"""Explicit one-prompt local model requests for saved project conversations."""
from dataclasses import dataclass
import os
from queue import Empty, Queue
from threading import Thread

from .accounts import Account, AccountError
from .gateway import GatewayError, MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES
from .history import HistoryError, HistoryStore
from .project_chats import ProjectChats, MAX_TURNS
from .project_models import ProjectModels


@dataclass(frozen=True)
class SendPlan:
    profile: Account
    project: str
    project_revision: int
    chat: str
    chat_revision: int
    model: str
    alias: str
    prompt: str


class ConversationComposer:
    """Keep the exact reviewed request separate from the graphical event loop."""
    def __init__(self, accounts, account, project):
        self.accounts, self.account, self.project = accounts, account, project
        self.chats = ProjectChats(accounts)
        self.models = ProjectModels(accounts)

    def prepare(self, chat, project_revision, chat_revision, prompt):
        self.chats._revision(project_revision)
        self.chats._revision(chat_revision)
        if not isinstance(prompt,str) or not prompt.strip() or "\x00" in prompt:
            raise HistoryError("Enter a nonempty text prompt")
        try:
            if len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES:
                raise HistoryError("Prompt exceeds size limit")
        except UnicodeError:
            raise HistoryError("Invalid prompt encoding") from None
        profile = self.accounts.get(self.account)
        snapshot = self.chats.browse_snapshot(self.account,self.project)
        if snapshot["revision"] != project_revision:
            raise HistoryError("Project changed; refresh before reviewing")
        selected = next((item for item in snapshot["chats"] if item["id"] == chat),None)
        if selected is None or selected["revision"] != chat_revision:
            raise HistoryError("Conversation changed; refresh before reviewing")
        if chat_revision >= MAX_TURNS:
            raise HistoryError("Project conversation turn capacity reached")
        preference = self.models.settings(self.account,self.project,project_revision)
        model = preference["model"] if preference["model"] is not None else profile.model
        alias = "project-default" if preference["model"] is not None else "default"
        HistoryStore._provenance(model,alias)
        return SendPlan(profile,self.project,project_revision,chat,chat_revision,model,alias,prompt)

    def send(self, plan, *, confirmed=False):
        if confirmed is not True or not isinstance(plan,SendPlan) or plan.project != self.project:
            raise HistoryError("Review and explicitly confirm the request")
        if self.prepare(plan.chat,plan.project_revision,plan.chat_revision,plan.prompt) != plan:
            raise HistoryError("Reviewed profile or model changed; review again")
        gateway = plan.profile.gateway(os.environ)
        # Reuse the existing numeric-loopback transport. Never replay history,
        # attach sources/instructions, use tools or fall back to another provider.
        try:
            answer = gateway.chat(plan.model,plan.prompt)
            if (not isinstance(answer,str) or "\x00" in answer or
                    len(answer.encode("utf-8")) > MAX_RESPONSE_BYTES):
                raise GatewayError("Invalid response text")
            if self.accounts.get(self.account) != plan.profile:
                raise HistoryError("Profile changed during request")
            self.chats.append_chat(self.account,self.project,plan.project_revision,
                plan.chat,plan.chat_revision,plan.prompt,answer,
                requested_model=plan.model,model_alias=plan.alias,
                project_model=plan.alias=="project-default")
        except (AccountError,HistoryError,GatewayError,UnicodeError):
            # A provider may already have received the prompt. A storage failure
            # does not prove the transaction outcome. Do not retry automatically.
            raise HistoryError("Request or save failed; no turn confirmed. Refresh before retrying.") from None
        return plan.chat_revision+1


class ComposerDialog:
    """Modal draft; network and storage work runs off the Tk event thread."""
    def __init__(self, parent, service, chat, project_revision, chat_revision, on_close):
        import tkinter as tk
        from tkinter import ttk
        from .document_editor import DocumentEditor
        self.service,self.chat = service,chat
        self.project_revision,self.chat_revision = project_revision,chat_revision
        self.on_close = on_close
        self.busy = False
        self.results = Queue(maxsize=1)
        self.root = root = tk.Toplevel(parent)
        root.title("Compose project message")
        root.transient(parent)
        root.minsize(520,340)
        root.columnconfigure(0,weight=1)
        root.rowconfigure(2,weight=1)
        ttk.Label(root,text=f"Conversation {chat}\nProject revision {project_revision} · Conversation revision {chat_revision}",
                  wraplength=500).grid(row=0,column=0,sticky="w",padx=12,pady=8)
        ttk.Label(root,text="Only this prompt is sent. No prior turns or sources are attached.").grid(
            row=1,column=0,sticky="w",padx=12)
        self.text = DocumentEditor._text_area(root,2,undo=True)
        self.status = tk.StringVar(value="Review the model and destination before sending.")
        ttk.Label(root,textvariable=self.status,wraplength=500).grid(row=3,column=0,sticky="ew",padx=12)
        actions = ttk.Frame(root)
        actions.grid(row=4,column=0,sticky="w",padx=12,pady=8)
        self.send_button = ttk.Button(actions,text="Review and send",command=self.send)
        self.send_button.pack(side="left")
        ttk.Button(actions,text="Close",command=self.cancel).pack(side="left",padx=8)
        root.protocol("WM_DELETE_WINDOW",self.cancel)
        root.grab_set()
        self.text.focus_set()

    def draft(self):
        return self.text.get("1.0","end-1c")

    def cancel(self):
        from tkinter import messagebox
        if self.busy:
            return
        if self.draft() and not messagebox.askyesno("Discard draft?","Discard the unsent draft?",parent=self.root):
            return
        self.root.destroy()
        self.on_close(None)

    def send(self):
        from tkinter import messagebox
        if self.busy:
            return
        self.busy = True
        self.send_button.configure(state="disabled")
        launched = False
        try:
            plan = self.service.prepare(self.chat,self.project_revision,self.chat_revision,self.draft())
            question = (f"Send this exact prompt ({len(plan.prompt.encode('utf-8'))} UTF-8 bytes) "
                        f"to {plan.profile.endpoint} using {plan.model} ({plan.alias})?\n"
                        "Only this prompt is sent; the response and prompt will be saved in this conversation. "
                        "The local service may forward or retain the request.")
            if not messagebox.askyesno("Confirm model request",question,parent=self.root):
                return
            if self.draft() != plan.prompt:
                raise HistoryError("Draft changed; review again")
            self.text.configure(state="disabled")
            self.status.set("Request in progress. No automatic retry; closing is disabled.")
            worker = Thread(target=self._request,args=(plan,),daemon=True)
            worker.start()
            launched = True
            self.root.after(40,self.poll)
        except (AccountError,HistoryError,GatewayError) as exc:
            self.status.set(str(exc))
        finally:
            if not launched:
                self.busy = False
                self.send_button.configure(state="normal")
                self.text.configure(state="normal")

    def _request(self, plan):
        try:
            self.results.put((self.service.send(plan,confirmed=True),None))
        except (AccountError,HistoryError,GatewayError) as exc:
            self.results.put((None,str(exc)))
        except Exception:
            self.results.put((None,"Request status uncertain; refresh before retrying."))

    def poll(self):
        try:
            sequence,error = self.results.get_nowait()
        except Empty:
            self.root.after(40,self.poll)
            return
        self.busy = False
        if error is not None:
            self.status.set(error+" Draft retained.")
            self.text.configure(state="normal")
            self.send_button.configure(state="normal")
            return
        self.root.destroy()
        self.on_close(sequence)
