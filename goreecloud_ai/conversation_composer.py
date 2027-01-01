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
from .project_drafts import ProjectDrafts
from .projects import build_project_prompt, MAX_CONTEXT_ITEMS, MAX_ITEMS
from .project_sources import ProjectSources, MAX_SOURCES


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
    include_instructions: bool = False
    contextual_prompt: str | None = None
    source_refs: tuple = ()
    item_ids: tuple = ()

    @property
    def request_prompt(self):
        return self.prompt if self.contextual_prompt is None else self.contextual_prompt


@dataclass(frozen=True)
class ModelPreference:
    profile: Account
    project: str
    revision: int
    model: str | None
    streaming_declared: bool | None

    @property
    def effective_model(self):
        return self.model if self.model is not None else self.profile.model


@dataclass(frozen=True)
class RegenerationPlan:
    preference: ModelPreference
    chat: str
    chat_revision: int
    sequence: int
    prompt: str


class RequestStopped(HistoryError):
    """The local request was stopped before entering its save phase."""


class RequestControl:
    """Serialize stop acceptance with the irreversible save boundary."""
    def __init__(self):
        self._lock = Lock()
        self._state = "active"
        self._gateway = None

    def watch(self, gateway):
        """Let Stop also end a request that is still waiting for the model."""
        with self._lock:
            self._gateway = gateway
        self.check()

    def stop(self):
        with self._lock:
            if self._state != "active":
                return False
            self._state = "stopped"
            gateway = self._gateway
        if gateway is not None:
            gateway.stop()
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
        self.drafts = ProjectDrafts(accounts)
        self.sources = ProjectSources(accounts)

    def model_preference(self, revision):
        self.chats._revision(revision)
        profile = self.accounts.get(self.account)
        preference = self.models.settings(self.account,self.project,revision)
        return ModelPreference(profile,self.project,revision,preference["model"],preference["streaming_declared"])

    def prepare_regeneration(self, chat, revision, chat_revision, sequence):
        preference = self.model_preference(revision)
        turn = self.chats.read_turn(self.account,self.project,revision,chat,chat_revision,sequence)["turn"]
        prompt = turn["user"]
        if not prompt.strip() or "\x00" in prompt or len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES:
            raise HistoryError("Invalid regeneration prompt")
        return RegenerationPlan(preference,chat,chat_revision,sequence,prompt)

    def regenerate(self, plan, *, confirmed=False, control=None):
        if (confirmed is not True or not isinstance(plan,RegenerationPlan)
                or plan.preference.project != self.project
                or plan.preference.profile.id != self.account):
            raise HistoryError("Review and explicitly confirm regeneration")
        control = RequestControl() if control is None else control
        try:
            control.check()
            preference = plan.preference
            if self.prepare_regeneration(plan.chat,preference.revision,plan.chat_revision,plan.sequence) != plan:
                raise HistoryError("Reviewed regeneration selection changed")
            return self.chats.regenerate_chat(self.account,self.project,preference.revision,
                plan.chat,plan.chat_revision,plan.sequence,env=os.environ,
                reviewed=(preference.profile,plan.prompt,preference.effective_model),control=control)
        except RequestStopped:
            raise
        except (AccountError,HistoryError,GatewayError,UnicodeError):
            control.check()
            raise HistoryError("Regeneration failed; no branch confirmed. Refresh before retrying.") from None
        finally:
            control.finish()

    def change_preference(self, reviewed, model, streaming, *, confirmed=False):
        if (confirmed is not True or not isinstance(reviewed,ModelPreference)
                or reviewed.project != self.project):
            raise HistoryError("Confirm the reviewed project model change")
        if type(streaming) is not bool:
            raise HistoryError("Invalid streaming declaration")
        if model is None:
            if streaming:
                raise HistoryError("Clear the streaming declaration when restoring the profile default")
        else:
            HistoryStore._provenance(model,"project-default")
        if self.model_preference(reviewed.revision) != reviewed:
            raise HistoryError("Model preference changed; refresh and review again")
        if (model,streaming if model is not None else None) == (reviewed.model,reviewed.streaming_declared):
            return False
        if model is None:
            self.models.clear_model(self.account,self.project,reviewed.revision)
        else:
            self.models.set_model(self.account,self.project,reviewed.revision,model,streaming=streaming)
        return True

    def source_inventory(self, revision):
        self.chats._revision(revision)
        result = self.sources.inventory(self.account,self.project)
        if result["revision"] != revision:
            raise HistoryError("Project changed; refresh before selecting sources")
        if len(result["sources"]) > MAX_SOURCES:
            raise HistoryError("Project source capacity exceeded")
        return result["sources"]

    def item_inventory(self, revision):
        self.chats._revision(revision)
        result = self.chats.read(self.account,self.project)
        if result["revision"] != revision:
            raise HistoryError("Project changed; refresh before selecting items")
        if len(result["items"]) > MAX_ITEMS:
            raise HistoryError("Project item capacity exceeded")
        return result["items"]

    def prepare(self, chat, project_revision, chat_revision, prompt, *, history_count=0,
                streaming=False, include_instructions=False, source_ids=(), item_ids=()):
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
        snapshot = self.chats.browse_snapshot(self.account,self.project)
        if snapshot["revision"] != project_revision:
            raise HistoryError("Project changed; refresh before reviewing")
        selected = next((item for item in snapshot["chats"] if item["id"] == chat),None)
        if selected is None or selected["revision"] != chat_revision:
            raise HistoryError("Conversation changed; refresh before reviewing")
        if chat_revision >= MAX_TURNS:
            raise HistoryError("Project conversation turn capacity reached")
        preference = self.model_preference(project_revision)
        profile = preference.profile
        if type(streaming) is not bool:
            raise HistoryError("Invalid streaming selection")
        if streaming and preference.model is not None and not preference.streaming_declared:
            raise HistoryError("Configured project model has no streaming declaration")
        model = preference.effective_model
        alias = "project-default" if preference.model is not None else "default"
        HistoryStore._provenance(model,alias)
        if type(include_instructions) is not bool:
            raise HistoryError("Invalid project instruction selection")
        if (not isinstance(source_ids,(list,tuple)) or not isinstance(item_ids,(list,tuple))
                or len(source_ids)+len(item_ids)>MAX_CONTEXT_ITEMS):
            raise HistoryError("Select at most four saved references in total")
        source_ids = tuple(self.chats.history._id(identifier) for identifier in source_ids)
        item_ids = tuple(self.chats.history._id(identifier) for identifier in item_ids)
        contextual_prompt = None
        source_refs = ()
        if include_instructions or source_ids or item_ids:
            selected_context = self.chats.select_context(self.account,self.project,project_revision,
                items=item_ids,include_instructions=include_instructions,sources=source_ids)
            source_refs = tuple((r["copy"]["id"],r["copy"]["sha256"])
                                for r in selected_context["references"] if r["kind"]=="source")
            if "\x00" in selected_context["instructions"]:
                raise HistoryError("Invalid project instruction text")
            contextual_prompt = build_project_prompt(prompt,selected_context)
        context = []
        remaining = MAX_PROMPT_BYTES - len((contextual_prompt if contextual_prompt is not None else prompt).encode("utf-8"))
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
        return SendPlan(profile,self.project,project_revision,chat,chat_revision,model,alias,prompt,tuple(context),streaming,include_instructions,contextual_prompt,source_refs,item_ids)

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
                        history_count=len(plan.context),streaming=plan.streaming,
                        include_instructions=plan.include_instructions,
                        source_ids=tuple(identifier for identifier,_ in plan.source_refs),
                        item_ids=plan.item_ids) != plan:
            raise HistoryError("Reviewed request changed; review again")
        control.check()
        gateway = plan.profile.gateway(os.environ)
        control.watch(gateway)
        # Only exact reviewed messages are sent, including opt-in instructions.
        # No implicit source bodies, tools or fallback.
        try:
            control.check()
            if plan.streaming:
                fragments = []
                total = 0
                with closing(gateway.stream_chat_with_history(plan.model,plan.request_prompt,plan.context)) as stream:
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
                answer = (gateway.chat_with_history(plan.model,plan.request_prompt,plan.context)
                          if plan.context else gateway.chat(plan.model,plan.request_prompt))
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
                include_instructions=plan.include_instructions,
                items=plan.item_ids,
                sources=tuple({"id":identifier,"sha256":digest} for identifier,digest in plan.source_refs),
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


def run_regeneration(service, plan, control, results):
    """Only plain request data enters the worker; never access Tk here."""
    try:
        results.put((service.regenerate(plan,confirmed=True,control=control),None))
    except (AccountError,HistoryError,GatewayError) as exc:
        results.put((None,str(exc)))
    except Exception:
        results.put((None,"Regeneration status uncertain; refresh before retrying."))


class ComposerDialog:
    """Modal draft; network and storage work runs off the Tk event thread."""
    def __init__(self, parent, service, chat, project_revision, chat_revision, on_close):
        import tkinter as tk
        from tkinter import ttk
        from .document_editor import DocumentEditor
        self.service,self.chat = service,chat
        self.project_revision,self.chat_revision = project_revision,chat_revision
        self.on_close = on_close
        self.model_snapshot = service.model_preference(project_revision)
        self.busy = False
        self.control = None
        self.results = Queue(maxsize=1)
        self.chunk_lock = Lock()
        self.pending_chunks = []
        self.root = root = tk.Toplevel(parent)
        root.title("Compose project message")
        root.transient(parent)
        root.minsize(660,620)
        root.columnconfigure(0,weight=1)
        root.rowconfigure(3,weight=1)
        root.rowconfigure(5,weight=1)
        self.scope_label = ttk.Label(root,text=self.scope_text(),wraplength=500)
        self.scope_label.grid(row=0,column=0,sticky="w",padx=12,pady=8)
        model_frame = ttk.Frame(root)
        model_frame.grid(row=1,column=0,sticky="ew",padx=12,pady=4)
        model_frame.columnconfigure(1,weight=1)
        ttk.Label(model_frame,text="Project model ID").grid(row=0,column=0,sticky="w")
        self.model_id = tk.StringVar()
        self.model_entry = ttk.Entry(model_frame,textvariable=self.model_id)
        self.model_entry.grid(row=0,column=1,sticky="ew",padx=8)
        self.model_apply = ttk.Button(model_frame,text="Apply model",command=self.apply_model)
        self.model_apply.grid(row=0,column=2,sticky="e")
        self.model_declaration = tk.BooleanVar()
        self.model_check = ttk.Checkbutton(model_frame,text="Declare streaming support",variable=self.model_declaration)
        self.model_check.grid(row=1,column=0,columnspan=2,sticky="w")
        self.model_clear = ttk.Button(model_frame,text="Use profile default",command=self.clear_model)
        self.model_clear.grid(row=1,column=2,sticky="e")
        self.model_label = ttk.Label(model_frame,wraplength=600)
        self.model_label.grid(row=2,column=0,columnspan=3,sticky="w")
        self._show_model(self.model_snapshot)
        options = ttk.Frame(root)
        options.grid(row=2,column=0,sticky="ew",padx=12)
        ttk.Label(options,text="Recent complete turns to include:").pack(side="left")
        self.history_count = tk.StringVar(value="0")
        self.history_choice = ttk.Combobox(options,textvariable=self.history_count,
            values=[str(n) for n in range(min(chat_revision,MAX_CONTEXT_TURNS)+1)],
            state="readonly",width=4)
        self.history_choice.pack(side="left",padx=8)
        ttk.Label(options,text="0 = no history").pack(side="left")
        self.streaming = tk.BooleanVar(value=False)
        self.stream_choice = ttk.Checkbutton(options,text="Stream",variable=self.streaming)
        self.stream_choice.pack(side="left",padx=8)
        instruction_frame = ttk.Frame(root)
        instruction_frame.grid(row=9,column=0,sticky="ew",padx=12,pady=(0,8))
        self.include_instructions = tk.BooleanVar(value=False)
        self.instructions_choice = ttk.Checkbutton(instruction_frame,text="Include saved project instructions for this request",variable=self.include_instructions)
        self.instructions_choice.pack(side="left")
        self.source_ids = ()
        source_frame = ttk.Frame(root)
        source_frame.grid(row=10,column=0,sticky="ew",padx=12,pady=(0,8))
        self.source_button = ttk.Button(source_frame,text="Choose saved sources",command=self.choose_sources)
        self.source_button.pack(side="left")
        self.source_label = ttk.Label(source_frame,text="No sources selected")
        self.source_label.pack(side="left",padx=8)
        self.clear_sources_button = ttk.Button(source_frame,text="Clear",command=self.clear_sources)
        self.clear_sources_button.pack(side="left")
        self.item_ids = ()
        item_frame = ttk.Frame(root)
        item_frame.grid(row=11,column=0,sticky="ew",padx=12,pady=(0,8))
        self.item_button = ttk.Button(item_frame,text="Choose saved items",command=self.choose_items)
        self.item_button.pack(side="left")
        self.item_label = ttk.Label(item_frame,text="No items selected")
        self.item_label.pack(side="left",padx=8)
        self.clear_items_button = ttk.Button(item_frame,text="Clear",command=self.clear_items)
        self.clear_items_button.pack(side="left")
        self.text = DocumentEditor._text_area(root,3,undo=True)
        ttk.Label(root,text="Response preview (provisional until saved)").grid(row=4,column=0,sticky="w",padx=12)
        self.preview = DocumentEditor._text_area(root,5)
        self.preview.configure(state="disabled")
        self.status = tk.StringVar(value="Review the model and destination before sending.")
        ttk.Label(root,textvariable=self.status,wraplength=500).grid(row=6,column=0,sticky="ew",padx=12)
        actions = ttk.Frame(root)
        actions.grid(row=7,column=0,sticky="w",padx=12,pady=8)
        self.send_button = ttk.Button(actions,text="Review and send",command=self.send)
        self.send_button.pack(side="left")
        self.stop_button = ttk.Button(actions,text="Stop request",command=self.stop,state="disabled")
        self.stop_button.pack(side="left",padx=8)
        self.refresh_button = ttk.Button(actions,text="Refresh target",command=self.refresh_target)
        self.refresh_button.pack(side="left")
        ttk.Button(actions,text="Close",command=self.cancel).pack(side="left",padx=8)
        checkpoints = ttk.Frame(root)
        checkpoints.grid(row=8,column=0,sticky="ew",padx=12,pady=(0,8))
        self.save_draft_button = ttk.Button(checkpoints,text="Save local draft",command=lambda:self._draft_action("save"))
        self.save_draft_button.pack(side="left")
        self.restore_draft_button = ttk.Button(checkpoints,text="Restore saved draft",command=lambda:self._draft_action("restore"))
        self.restore_draft_button.pack(side="left",padx=8)
        self.remove_draft_button = ttk.Button(checkpoints,text="Remove saved draft",command=lambda:self._draft_action("remove"))
        self.remove_draft_button.pack(side="left")
        root.protocol("WM_DELETE_WINDOW",self.cancel)
        from .project_theme import apply_child_theme
        apply_child_theme(parent,root)
        root.grab_set()
        self.text.focus_set()

    def _set_sources(self, identifiers):
        self.source_ids = tuple(identifiers)
        count = len(self.source_ids)
        self.source_label.configure(text=f"{count} source(s) selected" if count else "No sources selected")

    def clear_sources(self):
        if not self.busy:
            self._set_sources(())

    def _set_items(self, identifiers):
        self.item_ids = tuple(identifiers)
        count = len(self.item_ids)
        self.item_label.configure(text=f"{count} item(s) selected" if count else "No items selected")

    def clear_items(self):
        if not self.busy:
            self._set_items(())

    def choose_sources(self):
        self._choose_references("sources")

    def choose_items(self):
        self._choose_references("items")

    def _choose_references(self, kind):
        """Select local metadata; review exact selected content before send."""
        if self.busy:
            return
        import tkinter as tk
        from tkinter import ttk
        review = None
        self.busy = True
        try:
            revision = self.project_revision
            source_picker = kind == "sources"
            load = self.service.source_inventory if source_picker else self.service.item_inventory
            current = self.source_ids if source_picker else self.item_ids
            other = self.item_ids if source_picker else self.source_ids
            setter = self._set_sources if source_picker else self._set_items
            inventory = load(revision)
            remaining = MAX_CONTEXT_ITEMS-len(other)
            review = tk.Toplevel(self.root)
            review.title(f"Choose saved project {kind}")
            review.transient(self.root)
            review.minsize(620,360)
            review.columnconfigure(0,weight=1)
            review.rowconfigure(1,weight=1)
            ttk.Label(review,text=f"Select up to {remaining} {kind}; four references total across sources and items. Exact saved content appears in request review. No request is sent here.",wraplength=560).grid(row=0,column=0,sticky="w",padx=12,pady=8)
            frame = ttk.Frame(review)
            frame.grid(row=1,column=0,sticky="nsew",padx=12)
            frame.columnconfigure(0,weight=1)
            frame.rowconfigure(0,weight=1)
            listing = tk.Listbox(frame,selectmode="multiple",exportselection=False)
            listing.grid(row=0,column=0,sticky="nsew")
            scroll = ttk.Scrollbar(frame,orient="vertical",command=listing.yview)
            scroll.grid(row=0,column=1,sticky="ns")
            listing.configure(yscrollcommand=scroll.set)
            horizontal = ttk.Scrollbar(frame,orient="horizontal",command=listing.xview)
            horizontal.grid(row=1,column=0,sticky="ew")
            listing.configure(xscrollcommand=horizontal.set)
            for index,item in enumerate(inventory):
                label = (f"{item['title']} | {item['provenance']} | {item['bytes']} bytes"
                         if source_picker else f"{item['name']} | {item['kind']} copy")
                listing.insert("end",f"{label} | {item['id']}")
                if item["id"] in current:
                    listing.selection_set(index)
            note = tk.StringVar(value="")
            ttk.Label(review,textvariable=note,wraplength=560).grid(row=2,column=0,sticky="w",padx=12)
            def accept():
                indices = listing.curselection()
                if len(indices)>remaining:
                    note.set("Select at most four references across sources and items.")
                    return
                try:
                    if (self.project_revision != revision or load(revision) != inventory
                            or (self.item_ids if source_picker else self.source_ids) != other
                            or (self.source_ids if source_picker else self.item_ids) != current):
                        raise HistoryError("Project references changed; refresh and select again")
                    setter(inventory[i]["id"] for i in indices)
                    review.destroy()
                except (AccountError,HistoryError) as exc:
                    note.set(str(exc))
            buttons = ttk.Frame(review)
            buttons.grid(row=3,column=0,sticky="w",padx=12,pady=8)
            ttk.Button(buttons,text=f"Use selected {kind}",command=accept).pack(side="left")
            ttk.Button(buttons,text="Cancel",command=review.destroy).pack(side="left",padx=8)
            review.protocol("WM_DELETE_WINDOW",review.destroy)
            from .project_theme import apply_child_theme
            apply_child_theme(self.root,review)
            review.grab_set()
            listing.focus_set()
            self.root.wait_window(review)
        except (AccountError,HistoryError,tk.TclError) as exc:
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Reference selection unavailable")
        finally:
            self.busy = False
            try:
                if review is not None and review.winfo_exists():
                    review.destroy()
                if self.root.winfo_exists():
                    self.root.grab_set()
            except tk.TclError:
                pass

    def _draft_action(self, action):
        """Checkpoints are explicit; they never alter a request or history."""
        from tkinter import messagebox
        if self.busy:
            return
        store = self.service.drafts
        scope = (self.service.account, self.service.project, self.chat)
        self.busy = True
        try:
            saved = store.read(*scope)
            prompt = self.draft()
            revisions = (self.project_revision, self.chat_revision)
            if action == "save":
                question = ("Replace the existing saved checkpoint? " if saved else
                            "Save this prompt as a local checkpoint? ")
                question += ("Draft text is stored as plaintext in the private OS-user database. "
                             "Use synthetic data only. It is retained until explicitly removed, "
                             "even after sending. No model request is sent.")
            elif saved is None:
                self.status.set("No saved draft for this conversation.")
                return
            elif action == "restore":
                question = ("Replace the current editor text with this saved checkpoint? "
                            f"Saved at project revision {saved.project_revision}, "
                            f"conversation revision {saved.chat_revision}. "
                            "It may have been sent previously or the conversation may have changed. "
                            "History, instructions, sources, items and streaming will reset; review the target before sending.")
            else:
                question = ("Remove this saved checkpoint? Current editor text is unchanged. "
                            "This is logical removal, not secure erasure.")
            if not messagebox.askyesno("Confirm draft action",question,parent=self.root):
                return
            if self.draft() != prompt or revisions != (self.project_revision,self.chat_revision):
                raise HistoryError("Draft selection changed; review again")
            if action == "save":
                store.save(*scope,*revisions,prompt,
                           expected_token=saved.token if saved else None,confirmed=True)
                self.status.set("Local draft saved. It remains until explicitly removed.")
            elif action == "restore":
                if store.read(*scope) != saved:
                    raise HistoryError("Saved draft changed; review again")
                self.text.delete("1.0","end")
                self.text.insert("1.0",saved.prompt)
                self.history_count.set("0")
                self.include_instructions.set(False)
                self._set_sources(())
                self._set_items(())
                self.streaming.set(False)
                self.status.set("Draft restored; refresh target and review before sending. No request sent.")
            else:
                store.remove(*scope,expected_token=saved.token,confirmed=True)
                self.status.set("Saved draft removed; current editor unchanged.")
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))
        finally:
            self.busy = False

    def draft(self):
        return self.text.get("1.0","end-1c")

    def cancel(self):
        from tkinter import messagebox
        if self.busy:
            return
        if self.draft() and not messagebox.askyesno("Discard draft?","Discard the editor text? Any explicitly saved checkpoint remains.",parent=self.root):
            return
        self.root.destroy()
        self.on_close(None)

    def stop(self):
        if not self.busy or self.control is None:
            return
        self.stop_button.configure(state="disabled")
        if self.control.stop():
            self.status.set("Stopping locally. No turn will be saved. Provider cancellation unconfirmed.")
        else:
            self.status.set("Request has entered save or finished; awaiting result.")

    def _show_model(self, preference):
        self.model_id.set(preference.model or "")
        self.model_declaration.set(preference.streaming_declared is True)
        scope = "project" if preference.model is not None else "profile default"
        self.model_label.configure(text=f"Current: {preference.effective_model} ({scope}). Declaration is not provider qualification.")

    def _model_draft(self):
        return self.model_id.get(), self.model_declaration.get()

    def _model_controls(self, state):
        for widget in (self.model_entry,self.model_apply,self.model_clear,self.model_check):
            widget.configure(state=state)

    def apply_model(self):
        model,streaming = self._model_draft()
        if not model:
            self.status.set("Enter a project model ID or choose Use profile default.")
            return
        self._change_model(model,streaming)

    def clear_model(self):
        self._change_model(None,False)

    def _change_model(self, model, streaming):
        from tkinter import messagebox
        if self.busy:
            return
        reviewed = self.model_snapshot
        if reviewed is None:
            self.status.set("Refresh target before changing the model.")
            return
        selected = self._model_draft()
        self.busy = True
        self._model_controls("disabled")
        self.send_button.configure(state="disabled")
        self.refresh_button.configure(state="disabled")
        changed = False
        try:
            if model is not None:
                HistoryStore._provenance(model,"project-default")
            target = model if model is not None else reviewed.profile.model
            scope = "project model" if model is not None else "profile default"
            question = (f"Change this project's model at revision {reviewed.revision} from "
                        f"{reviewed.effective_model} to {target} ({scope})? "
                        f"Streaming declaration: {'yes' if streaming else 'no'}. "
                        "No model request will be sent. Other projects and profile settings are unchanged.")
            if not messagebox.askyesno("Confirm project model change",question,parent=self.root):
                return
            if self.model_snapshot is not reviewed or self._model_draft() != selected:
                raise HistoryError("Model selection changed; review again")
            changed = self.service.change_preference(reviewed,model,streaming,confirmed=True)
            if not changed:
                self._show_model(reviewed)
                self.status.set("Project model unchanged.")
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))
        finally:
            self.busy = False
            self._model_controls("normal")
            self.send_button.configure(state="normal")
            self.refresh_button.configure(state="normal")
        if changed:
            # The setting was saved; do not repeat the write if readback fails.
            self.model_snapshot = None
            self.refresh_target()
            if self.model_snapshot is not None:
                self.streaming.set(False)
                self.status.set("Project model updated. Draft retained; history, instructions, sources, items and streaming reset. Review before sending.")
            else:
                self.status.set("Model change saved; refresh target to verify. Do not repeat the change.")

    def refresh_target(self):
        if self.busy:
            return
        try:
            snapshot = self.service.chats.browse_snapshot(self.service.account,self.service.project)
            item = next((item for item in snapshot["chats"] if item["id"] == self.chat),None)
            if item is None:
                raise HistoryError("Conversation unavailable; close draft after copying it")
            preference = self.service.model_preference(snapshot["revision"])
            self.project_revision,self.chat_revision = snapshot["revision"],item["revision"]
            self.model_snapshot = preference
            self._show_model(preference)
            self.history_count.set("0")
            self.include_instructions.set(False)
            self._set_sources(())
            self._set_items(())
            self.streaming.set(False)
            self.history_choice.configure(values=[str(n) for n in range(min(self.chat_revision,MAX_CONTEXT_TURNS)+1)])
            self.scope_label.configure(text=self.scope_text())
            self.status.set("Target refreshed; draft retained. Model reloaded; history, instructions, sources, items and streaming reset. Review before sending.")
        except (AccountError,HistoryError) as exc:
            self.model_snapshot = None
            self.model_label.configure(text="Current model unverified; refresh target.")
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
        messages.append({"role":"user","content":plan.request_prompt})
        body = json.dumps(messages,ensure_ascii=True,indent=2)
        preview.insert("1.0",body)
        if preview.get("1.0","end-1c") != body:
            review.destroy()
            raise HistoryError("Exact request preview unavailable")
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
        from .project_theme import apply_child_theme
        apply_child_theme(self.root,review)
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
        self._model_controls("disabled")
        launched = False
        try:
            preference = self.model_snapshot
            if preference is None:
                raise HistoryError("Refresh target to verify model")
            selected_model = self._model_draft()
            if selected_model != (preference.model or "",preference.streaming_declared is True):
                raise HistoryError("Apply or refresh the model setting before sending")
            if self.service.model_preference(self.project_revision) != preference:
                raise HistoryError("Model preference changed; refresh before sending")
            count = int(self.history_count.get())
            plan = self.service.prepare(self.chat,self.project_revision,self.chat_revision,self.draft(),
                                        history_count=count,streaming=self.streaming.get(),
                                        include_instructions=self.include_instructions.get(),source_ids=self.source_ids,item_ids=self.item_ids)
            if plan.profile != preference.profile or plan.model != preference.effective_model:
                raise HistoryError("Model changed; refresh before sending")
            context_bytes = sum(len(user.encode("utf-8"))+len(assistant.encode("utf-8"))
                                for user,assistant in plan.context)
            detail = (f"Include complete turns {plan.chat_revision-count+1}–{plan.chat_revision} "
                      f"({context_bytes} UTF-8 bytes). Review the exact messages below. " if count
                      else "No earlier conversation turns are sent. ")
            if plan.include_instructions:
                detail += "Include saved project instructions in the exact contextualized message below. "
            if plan.source_refs:
                detail += f"Include exact saved text from {len(plan.source_refs)} selected source(s). "
            if plan.item_ids:
                detail += f"Include exact saved content from {len(plan.item_ids)} selected project item(s). "
            if not count and not plan.include_instructions and not plan.source_refs and not plan.item_ids:
                detail += "Only this prompt is sent. "
            question = (f"Send this exact prompt ({len(plan.prompt.encode('utf-8'))} UTF-8 bytes) "
                        f"to {plan.profile.endpoint} using {plan.model} ({plan.alias})?\n"
                        + detail + ("Streaming response. " if plan.streaming else "Complete response. ")
                        + "The response and prompt will be saved in this conversation. "
                        "The local service may forward or retain the request.")
            approved = (self._confirm_context(plan,question) if count or plan.include_instructions or plan.source_refs or plan.item_ids else
                        messagebox.askyesno("Confirm model request",question,parent=self.root))
            if not approved:
                return
            if (self.draft() != plan.prompt or self.history_count.get() != str(count)
                    or self.include_instructions.get() != plan.include_instructions
                    or self.source_ids != tuple(identifier for identifier,_ in plan.source_refs)
                    or self.item_ids != plan.item_ids
                    or self.streaming.get() != plan.streaming
                    or self.model_snapshot is not preference or self._model_draft() != selected_model):
                raise HistoryError("Draft or context selection changed; review again")
            self.text.configure(state="disabled")
            self.history_choice.configure(state="disabled")
            self.stream_choice.configure(state="disabled")
            self.instructions_choice.configure(state="disabled")
            self.source_button.configure(state="disabled")
            self.clear_sources_button.configure(state="disabled")
            self.item_button.configure(state="disabled")
            self.clear_items_button.configure(state="disabled")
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
                self.instructions_choice.configure(state="normal")
                self.source_button.configure(state="normal")
                self.clear_sources_button.configure(state="normal")
                self.item_button.configure(state="normal")
                self.clear_items_button.configure(state="normal")
                self.refresh_button.configure(state="normal")
                self._model_controls("normal")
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
        self._model_controls("normal")
        if error is not None:
            self.status.set(error+" Draft retained; any preview is unsaved.")
            self.text.configure(state="normal")
            self.history_choice.configure(state="readonly")
            self.stream_choice.configure(state="normal")
            self.instructions_choice.configure(state="normal")
            self.source_button.configure(state="normal")
            self.clear_sources_button.configure(state="normal")
            self.item_button.configure(state="normal")
            self.clear_items_button.configure(state="normal")
            self.send_button.configure(state="normal")
            return
        self.root.destroy()
        self.on_close(sequence)
