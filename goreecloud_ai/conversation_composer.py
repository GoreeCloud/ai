"""Explicit local model requests with reviewed optional conversation context."""
from contextlib import closing
from dataclasses import dataclass
import os
import gc
from queue import Empty, Queue
from threading import Thread, Lock

from .accounts import Account, AccountError
from .gateway import GatewayError, MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES, MAX_CONTEXT_TURNS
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
    context: tuple = ()
    streaming: bool = False


class RequestStopped(HistoryError):
    """The local request was stopped before entering its save phase."""


class RequestControl:
    """Serialize stop acceptance with the irreversible save boundary."""
    def __init__(self):
        self._lock = Lock()
        self._state = "active"

    def stop(self):
        with self._lock:
            if self._state != "active":
                return False
            self._state = "stopped"
            return True

    def check(self):
        with self._lock:
            if self._state == "stopped":
                raise RequestStopped("Stopped locally; no turn saved. Provider cancellation unconfirmed.")

    def begin_save(self):
        with self._lock:
            if self._state == "stopped":
                raise RequestStopped("Stopped locally; no turn saved. Provider cancellation unconfirmed.")
            if self._state != "active":
                raise HistoryError("Request cannot enter save phase twice")
            self._state = "saving"

    def finish(self):
        with self._lock:
            if self._state != "stopped":
                self._state = "finished"


class ConversationComposer:
    """Keep the exact reviewed request separate from the graphical event loop."""
    def __init__(self, accounts, account, project):
        self.accounts, self.account, self.project = accounts, account, project
        self.chats = ProjectChats(accounts)
        self.models = ProjectModels(accounts)

    def prepare(self, chat, project_revision, chat_revision, prompt, *, history_count=0, streaming=False):
        self.chats._revision(project_revision)
        self.chats._revision(chat_revision)
        if not isinstance(prompt,str) or not prompt.strip() or "\x00" in prompt:
            raise HistoryError("Enter a nonempty text prompt")
        try:
            if len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES:
                raise HistoryError("Prompt exceeds size limit")
        except UnicodeError:
            raise HistoryError("Invalid prompt encoding") from None
        if type(history_count) is not int or not 0 <= history_count <= min(chat_revision, MAX_CONTEXT_TURNS):
            raise HistoryError("Invalid conversation history selection")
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
        if type(streaming) is not bool:
            raise HistoryError("Invalid streaming selection")
        if streaming and preference["model"] is not None and not preference["streaming_declared"]:
            raise HistoryError("Configured project model has no streaming declaration")
        model = preference["model"] if preference["model"] is not None else profile.model
        alias = "project-default" if preference["model"] is not None else "default"
        HistoryStore._provenance(model,alias)
        context = []
        remaining = MAX_PROMPT_BYTES - len(prompt.encode("utf-8"))
        for sequence in range(chat_revision-history_count+1,chat_revision+1):
            turn = self.chats.read_turn(self.account,self.project,project_revision,
                                        chat,chat_revision,sequence)["turn"]
            user, assistant = turn["user"],turn["assistant"]
            try:
                if not user.strip() or "\x00" in user or "\x00" in assistant:
                    raise HistoryError("Selected history contains invalid text")
                remaining -= len(user.encode("utf-8")) + len(assistant.encode("utf-8"))
            except (AttributeError,UnicodeError):
                raise HistoryError("Selected history contains invalid text") from None
            if remaining < 0:
                raise HistoryError("Prompt and selected history exceed 32 KiB; select fewer turns")
            context.append((user,assistant))
        return SendPlan(profile,self.project,project_revision,chat,chat_revision,model,alias,prompt,tuple(context),streaming)

    def send(self, plan, *, confirmed=False, on_chunk=None, control=None):
        if confirmed is not True or not isinstance(plan,SendPlan) or plan.project != self.project:
            raise HistoryError("Review and explicitly confirm the request")
        control = RequestControl() if control is None else control
        try:
            return self._send(plan,on_chunk,control)
        finally:
            control.finish()

    def _send(self, plan, on_chunk, control):
        control.check()
        if self.prepare(plan.chat,plan.project_revision,plan.chat_revision,plan.prompt,
                        history_count=len(plan.context),streaming=plan.streaming) != plan:
            raise HistoryError("Reviewed profile or model changed; review again")
        control.check()
        gateway = plan.profile.gateway(os.environ)
        # Only the exact reviewed, bounded suffix is sent; no implicit
        # sources/instructions, tools or fallback.
        try:
            control.check()
            if plan.streaming:
                fragments = []
                total = 0
                with closing(gateway.stream_chat_with_history(plan.model,plan.prompt,plan.context)) as stream:
                    for chunk in stream:
                        control.check()
                        if not isinstance(chunk,str) or "\x00" in chunk:
                            raise GatewayError("Invalid stream text")
                        total += len(chunk.encode("utf-8"))
                        if total > MAX_RESPONSE_BYTES:
                            raise GatewayError("Stream text exceeds size limit")
                        fragments.append(chunk)
                        if on_chunk is not None:
                            on_chunk(chunk)
                        control.check()
                answer = "".join(fragments)
            else:
                answer = (gateway.chat_with_history(plan.model,plan.prompt,plan.context)
                          if plan.context else gateway.chat(plan.model,plan.prompt))
            control.check()
            if (not isinstance(answer,str) or "\x00" in answer or
                    len(answer.encode("utf-8")) > MAX_RESPONSE_BYTES):
                raise GatewayError("Invalid response text")
            if self.accounts.get(self.account) != plan.profile:
                raise HistoryError("Profile changed during request")
            control.begin_save()
            self.chats.append_chat(self.account,self.project,plan.project_revision,
                plan.chat,plan.chat_revision,plan.prompt,answer,
                requested_model=plan.model,model_alias=plan.alias,
                project_model=plan.alias=="project-default",
                replayed_turns=tuple(range(plan.chat_revision-len(plan.context)+1,plan.chat_revision+1)))
        except RequestStopped:
            raise
        except (AccountError,HistoryError,GatewayError,UnicodeError):
            control.check()
            # A provider may already have received the prompt. A storage failure
            # does not prove the transaction outcome. Do not retry automatically.
            raise HistoryError("Request or save failed; no turn confirmed. Refresh before retrying.") from None
        return plan.chat_revision+1


def _run_request(service, plan, results, chunk_lock, pending_chunks, control):
    """Worker owns plain request data only; never retain Tk widgets or variables."""
    def chunk(text):
        with chunk_lock:
            pending_chunks.append(text)
    try:
        results.put((service.send(plan,confirmed=True,on_chunk=chunk,control=control),None))
    except (AccountError,HistoryError,GatewayError) as exc:
        results.put((None,str(exc)))
    except Exception:
        results.put((None,"Request status uncertain; refresh before retrying."))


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
        self.control = None
        self.results = Queue(maxsize=1)
        self.chunk_lock = Lock()
        self.pending_chunks = []
        self.root = root = tk.Toplevel(parent)
        root.title("Compose project message")
        root.transient(parent)
        root.minsize(600,560)
        root.columnconfigure(0,weight=1)
        root.rowconfigure(2,weight=1)
        root.rowconfigure(4,weight=1)
        self.scope_label = ttk.Label(root,text=self.scope_text(),wraplength=500)
        self.scope_label.grid(row=0,column=0,sticky="w",padx=12,pady=8)
        options = ttk.Frame(root)
        options.grid(row=1,column=0,sticky="ew",padx=12)
        ttk.Label(options,text="Recent complete turns to include:").pack(side="left")
        self.history_count = tk.StringVar(value="0")
        self.history_choice = ttk.Combobox(options,textvariable=self.history_count,
            values=[str(n) for n in range(min(chat_revision,MAX_CONTEXT_TURNS)+1)],
            state="readonly",width=4)
        self.history_choice.pack(side="left",padx=8)
        ttk.Label(options,text="0 = prompt only").pack(side="left")
        self.streaming = tk.BooleanVar(value=False)
        self.stream_choice = ttk.Checkbutton(options,text="Stream",variable=self.streaming)
        self.stream_choice.pack(side="left",padx=8)
        self.text = DocumentEditor._text_area(root,2,undo=True)
        ttk.Label(root,text="Response preview (provisional until saved)").grid(row=3,column=0,sticky="w",padx=12)
        self.preview = DocumentEditor._text_area(root,4)
        self.preview.configure(state="disabled")
        self.status = tk.StringVar(value="Review the model and destination before sending.")
        ttk.Label(root,textvariable=self.status,wraplength=500).grid(row=5,column=0,sticky="ew",padx=12)
        actions = ttk.Frame(root)
        actions.grid(row=6,column=0,sticky="w",padx=12,pady=8)
        self.send_button = ttk.Button(actions,text="Review and send",command=self.send)
        self.send_button.pack(side="left")
        self.stop_button = ttk.Button(actions,text="Stop request",command=self.stop,state="disabled")
        self.stop_button.pack(side="left",padx=8)
        self.refresh_button = ttk.Button(actions,text="Refresh target",command=self.refresh_target)
        self.refresh_button.pack(side="left")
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

    def stop(self):
        if not self.busy or self.control is None:
            return
        self.stop_button.configure(state="disabled")
        if self.control.stop():
            self.status.set("Stopping locally; waiting for transport to return. No turn will be saved. Provider cancellation unconfirmed.")
        else:
            self.status.set("Request has entered save or finished; awaiting result.")

    def refresh_target(self):
        if self.busy:
            return
        try:
            snapshot = self.service.chats.browse_snapshot(self.service.account,self.service.project)
            item = next((item for item in snapshot["chats"] if item["id"] == self.chat),None)
            if item is None:
                raise HistoryError("Conversation unavailable; close draft after copying it")
            self.project_revision,self.chat_revision = snapshot["revision"],item["revision"]
            self.history_count.set("0")
            self.history_choice.configure(values=[str(n) for n in range(min(self.chat_revision,MAX_CONTEXT_TURNS)+1)])
            self.scope_label.configure(text=self.scope_text())
            self.status.set("Target refreshed; draft retained. History selection reset. Review before sending.")
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def scope_text(self):
        return (f"Conversation {self.chat}\nProject revision {self.project_revision} · "
                f"Conversation revision {self.chat_revision}")

    def _confirm_context(self, plan, question):
        import tkinter as tk
        from tkinter import ttk
        from .document_editor import DocumentEditor
        review = tk.Toplevel(self.root)
        review.title("Review exact conversation context")
        review.transient(self.root)
        review.minsize(600,420)
        review.columnconfigure(0,weight=1)
        review.rowconfigure(1,weight=1)
        ttk.Label(review,text=question,wraplength=560).grid(row=0,column=0,sticky="ew",padx=12,pady=8)
        preview = DocumentEditor._text_area(review,1)
        # JSON string encoding separates message boundaries even when saved
        # text contains role-like labels or terminal control characters.
        import json
        messages = []
        for user, assistant in plan.context:
            messages.extend([{"role":"user","content":user},{"role":"assistant","content":assistant}])
        messages.append({"role":"user","content":plan.prompt})
        body = json.dumps(messages,ensure_ascii=True,indent=2)
        preview.insert("1.0",body)
        preview.configure(state="disabled")
        approved = False
        def finish(value):
            nonlocal approved
            approved = value
            review.destroy()
        buttons = ttk.Frame(review)
        buttons.grid(row=2,column=0,sticky="w",padx=12,pady=8)
        ttk.Button(buttons,text="Send reviewed request",command=lambda:finish(True)).pack(side="left")
        ttk.Button(buttons,text="Cancel",command=lambda:finish(False)).pack(side="left",padx=8)
        review.protocol("WM_DELETE_WINDOW",lambda:finish(False))
        review.grab_set()
        preview.focus_set()
        self.root.wait_window(review)
        self.root.grab_set()
        return approved

    def send(self):
        from tkinter import messagebox
        if self.busy:
            return
        self.busy = True
        self.send_button.configure(state="disabled")
        self.refresh_button.configure(state="disabled")
        launched = False
        try:
            count = int(self.history_count.get())
            plan = self.service.prepare(self.chat,self.project_revision,self.chat_revision,self.draft(),
                                        history_count=count,streaming=self.streaming.get())
            context_bytes = sum(len(user.encode("utf-8"))+len(assistant.encode("utf-8"))
                                for user,assistant in plan.context)
            detail = (f"Include complete turns {plan.chat_revision-count+1}–{plan.chat_revision} "
                      f"({context_bytes} UTF-8 bytes). Review the exact messages below. " if count
                      else "Only this prompt is sent. ")
            question = (f"Send this exact prompt ({len(plan.prompt.encode('utf-8'))} UTF-8 bytes) "
                        f"to {plan.profile.endpoint} using {plan.model} ({plan.alias})?\n"
                        + detail + ("Streaming response. " if plan.streaming else "Complete response. ")
                        + "The response and prompt will be saved in this conversation. "
                        "The local service may forward or retain the request.")
            approved = (self._confirm_context(plan,question) if count else
                        messagebox.askyesno("Confirm model request",question,parent=self.root))
            if not approved:
                return
            if (self.draft() != plan.prompt or self.history_count.get() != str(count)
                    or self.streaming.get() != plan.streaming):
                raise HistoryError("Draft or context selection changed; review again")
            self.text.configure(state="disabled")
            self.history_choice.configure(state="disabled")
            self.stream_choice.configure(state="disabled")
            self.preview.configure(state="normal")
            self.preview.delete("1.0","end")
            self.preview.configure(state="disabled")
            with self.chunk_lock:
                self.pending_chunks.clear()
            self.control = RequestControl()
            self.stop_button.configure(state="normal")
            self.status.set("Request in progress. Stop prevents saving if accepted before save begins.")
            # Collect unreachable closed-dialog Tk objects on their owning
            # thread before allowing allocations in a request worker.
            gc.collect()
            worker = Thread(target=_run_request,
                args=(self.service,plan,self.results,self.chunk_lock,self.pending_chunks,self.control),daemon=True)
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
                self.history_choice.configure(state="readonly")
                self.stream_choice.configure(state="normal")
                self.refresh_button.configure(state="normal")
                self.stop_button.configure(state="disabled")
                self.control = None

    def _drain_preview(self):
        with self.chunk_lock:
            text = "".join(self.pending_chunks)
            self.pending_chunks.clear()
        if text:
            self.preview.configure(state="normal")
            self.preview.insert("end-1c",text)
            self.preview.see("end")
            self.preview.configure(state="disabled")

    def poll(self):
        self._drain_preview()
        try:
            sequence,error = self.results.get_nowait()
        except Empty:
            self.root.after(40,self.poll)
            return
        self._drain_preview()
        self.busy = False
        self.control = None
        self.stop_button.configure(state="disabled")
        self.refresh_button.configure(state="normal")
        if error is not None:
            self.status.set(error+" Draft retained; any preview is unsaved.")
            self.text.configure(state="normal")
            self.history_choice.configure(state="readonly")
            self.stream_choice.configure(state="normal")
            self.send_button.configure(state="normal")
            return
        self.root.destroy()
        self.on_close(sequence)
