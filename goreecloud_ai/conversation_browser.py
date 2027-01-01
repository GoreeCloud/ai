"""Owner-local project conversation browser and explicit model composition."""
from . import icons
from .accounts import AccountError
from .gateway import MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES
from .history import HistoryError
from .project_chats import ProjectChats
from .project_connections import ProjectConnections, MAX_CONNECTIONS
from .project_theme import ProjectTheme, BrowserTheme, ThemeDialog, apply_child_theme


class ConversationSession:
    def __init__(self, accounts, account, project):
        self.accounts = accounts
        self.chats = ProjectChats(accounts)
        self.connections = ProjectConnections(accounts)
        self.themes = ProjectTheme(accounts)
        self.account, self.project = account, project
        self.snapshot = None
        self.refresh()

    def refresh(self):
        self.snapshot = None
        self.snapshot = self.chats.browse_snapshot(self.account,self.project)
        return self.snapshot

    def _current(self):
        if self.snapshot is None:
            raise HistoryError("Refresh project conversations")
        return self.snapshot

    def project_theme(self):
        revision = self._current()["revision"]
        return revision,self.themes.read_theme(self.account,self.project,revision)

    def change_theme(self,reviewed,theme,*,confirmed=False):
        if confirmed is not True or self.project_theme()!=reviewed:
            raise HistoryError("Confirm the current reviewed project theme")
        theme = self.themes.validate(theme)
        if theme==reviewed[1]:
            return False
        self.themes.set_theme(self.account,self.project,reviewed[0],theme)
        self.snapshot = None
        return True

    def project_appearance(self):
        snapshot = self._current()
        appearance = self.chats.appearance(self.account,self.project)
        if appearance["revision"] != snapshot["revision"]:
            raise HistoryError("Project changed; refresh before reviewing appearance")
        return appearance

    def change_appearance(self, reviewed, values, *, confirmed=False):
        if confirmed is not True:
            raise HistoryError("Confirm the reviewed project appearance")
        if self.project_appearance() != reviewed:
            raise HistoryError("Project appearance changed; refresh and review again")
        description,glyph,color = self.chats._validate_appearance(*values)
        if (description,glyph,color) == (reviewed["description"],reviewed["glyph"],reviewed["color"]):
            return False
        self.chats.set_appearance(self.account,self.project,reviewed["revision"],
                                 description=description,glyph=glyph,color=color)
        self.snapshot = None
        return True

    def connection_inventory(self):
        snapshot = self._current()
        inventory = self.connections.inventory(self.account,self.project)
        if inventory["revision"] != snapshot["revision"]:
            raise HistoryError("Project changed; refresh before reviewing connections")
        if len(inventory["connections"]) > MAX_CONNECTIONS:
            raise HistoryError("Project connection capacity exceeded")
        return inventory

    def change_connection(self, reviewed, *, values=None, identifier=None, confirmed=False):
        if confirmed is not True or (values is None) == (identifier is None):
            raise HistoryError("Confirm one reviewed connection definition change")
        if self.connection_inventory() != reviewed:
            raise HistoryError("Connection inventory changed; refresh and review again")
        revision = reviewed["revision"]
        if identifier is not None:
            if not any(row["id"] == identifier for row in reviewed["connections"]):
                raise HistoryError("Select a connection in this project")
            self.connections.remove(self.account,self.project,revision,identifier)
            result = identifier
        else:
            label,provider,account_label = self.connections._values(*values)
            result = self.connections.add(self.account,self.project,revision,
                label=label,provider=provider,account_label=account_label)
        # The write is committed; caller must refresh before another mutation.
        self.snapshot = None
        return result

    def references(self, chat):
        snapshot = self._current()
        item = next((c for c in snapshot["chats"] if c["id"] == chat),None)
        if item is None:
            raise HistoryError("Select a conversation from this project")
        return [{"conversation":chat,"conversation_revision":item["revision"],"sequence":n}
                for n in item["turns"]]

    def related(self, chat):
        snapshot = self._current()
        item = next((c for c in snapshot["chats"] if c["id"] == chat),None)
        if item is None:
            raise HistoryError("Select a conversation from this project")
        relations = self.chats.related_chats(self.account,self.project,chat,
                                             snapshot["revision"],item["revision"])
        inventory = {c["id"]:c["revision"] for c in snapshot["chats"]}
        if any(inventory.get(r["conversation"]) != r["conversation_revision"] for r in relations):
            raise HistoryError("Related conversation changed; refresh project")
        return relations

    def compare_related(self, chat, relation):
        snapshot = self._current()
        if relation not in self.related(chat):
            raise HistoryError("Related selection changed; refresh project")
        revisions = {c["id"]:c["revision"] for c in snapshot["chats"]}
        target = relation["conversation"]
        original, alternative = (target,chat) if relation["relation"] == "parent" else (chat,target)
        return self.chats.compare_regeneration(self.account,self.project,snapshot["revision"],
                                                original,revisions[original],alternative,revisions[alternative])

    def provenance(self, ref):
        snapshot = self._current()
        if ref not in self.references(ref["conversation"]):
            raise HistoryError("Select a retained conversation turn")
        return self.chats.turn_provenance(self.account,self.project,snapshot["revision"],
                    ref["conversation"],ref["conversation_revision"],ref["sequence"])

    def search(self, query):
        snapshot = self._current()
        result = self.chats.search_chats(self.account,self.project,snapshot["revision"],query)
        # A conversation can change independently of the workspace revision.
        # Never mix new references with the older inventory.
        if any(ref not in self.references(ref["conversation"]) for ref in result["matches"]):
            raise HistoryError("Conversation changed; refresh project")
        return result

    def create(self, *, revision, confirmed=False):
        if confirmed is not True or self._current()["revision"] != revision:
            raise HistoryError("Confirm creation at the current project revision")
        identifier = self.chats.create_chat(self.account,self.project,revision)
        self.snapshot = None
        return identifier

    def fork(self, ref, *, revision, confirmed=False):
        if confirmed is not True or self._current()["revision"] != revision:
            raise HistoryError("Confirm branch creation at the current project revision")
        if ref not in self.references(ref["conversation"]):
            raise HistoryError("Select a retained conversation turn")
        identifier = self.chats.fork_chat(self.account,self.project,revision,
                                         ref["conversation"],ref["conversation_revision"],ref["sequence"])
        self.snapshot = None
        return identifier

    def read(self, ref):
        snapshot = self._current()
        if ref not in self.references(ref["conversation"]):
            raise HistoryError("Select a retained conversation turn")
        result = self.chats.read_turn(self.account,self.project,snapshot["revision"],
                                     ref["conversation"],ref["conversation_revision"],ref["sequence"])
        turn = result["turn"]
        try:
            if (len(turn["user"].encode("utf-8")) > MAX_PROMPT_BYTES or
                    len(turn["assistant"].encode("utf-8")) > MAX_RESPONSE_BYTES or
                    "\x00" in turn["user"] or "\x00" in turn["assistant"]):
                raise HistoryError("Saved turn cannot be displayed safely")
        except (UnicodeError,AttributeError):
            raise HistoryError("Invalid saved turn text") from None
        return turn


class ConversationBrowser:
    def __init__(self, root, session):
        import tkinter as tk
        from tkinter import ttk
        from .document_editor import DocumentEditor
        self.root,self.session = root,session
        self.refs = {}
        self.reviewed = None
        self.busy = False
        self.composer = None
        self.regeneration = None
        self.comparison = None
        self.provenance_dialog = None
        self.connection_dialog = None
        self.appearance_dialog = None
        self.theme_dialog = None
        root.title("GoreeCloud AI | Project conversations (development)")
        root.minsize(700,580)
        root.columnconfigure(0,weight=1)
        root.rowconfigure(3,weight=1)
        root.rowconfigure(6,weight=1)
        root.rowconfigure(8,weight=2)
        self.status = tk.StringVar()
        self.scope = tk.StringVar()
        header = ttk.Frame(root)
        header.grid(row=0,column=0,sticky="ew",padx=12,pady=6)
        header.columnconfigure(1,weight=1)
        self.project_badge = tk.Canvas(header,width=36,height=36,highlightthickness=0)
        self.project_badge.grid(row=0,column=0,rowspan=2,padx=(0,8),sticky="nw")
        ttk.Label(header,textvariable=self.scope,wraplength=590).grid(row=0,column=1,sticky="w")
        self.appearance_label = tk.StringVar(value="")
        ttk.Label(header,textvariable=self.appearance_label,wraplength=590).grid(row=1,column=1,sticky="w")
        ttk.Label(root,textvariable=self.status,wraplength=650).grid(row=1,column=0,sticky="w",padx=12)
        controls = ttk.Frame(root)
        controls.grid(row=2,column=0,sticky="ew",padx=12,pady=6)
        controls.columnconfigure(1,weight=1)
        ttk.Label(controls,text="Find saved turns").grid(row=0,column=0,padx=(0,8))
        self.query = ttk.Entry(controls)
        self.query.grid(row=0,column=1,sticky="ew")
        self.query.bind("<Return>",lambda event:self.search())
        self.search_button = ttk.Button(controls,text="Search",command=self.search)
        self.search_button.grid(row=0,column=2,padx=4)
        ttk.Button(controls,text="Refresh project",command=self.refresh).grid(row=0,column=3)
        self.connections_button = ttk.Button(controls,text="Project connections",command=self.manage_connections)
        self.connections_button.grid(row=1,column=0,columnspan=2,sticky="w",pady=(6,0))
        self.appearance_button = ttk.Button(controls,text="Project appearance",command=self.manage_appearance)
        self.appearance_button.grid(row=1,column=2,sticky="e",pady=(6,0))
        self.theme_button = ttk.Button(controls,text="Browser theme",command=self.manage_theme)
        self.theme_button.grid(row=1,column=3,sticky="e",pady=(6,0))
        frame = ttk.Frame(root)
        frame.grid(row=3,column=0,sticky="nsew",padx=12)
        frame.columnconfigure(0,weight=1)
        frame.columnconfigure(1,weight=1)
        frame.rowconfigure(0,weight=1)
        self.chats = self._tree(frame,0,("conversation","turns"),("Conversation ID","Turns"))
        self.turns = self._tree(frame,1,("conversation","turn"),("Conversation ID","Turn"))
        self.chats.bind("<<TreeviewSelect>>",lambda event:self.select_chat())
        self.chats.bind("<Return>",lambda event:self.select_chat())
        self.turns.bind("<<TreeviewSelect>>",lambda event:self.selection_changed())
        self.turns.bind("<Return>",lambda event:self.review())
        self.turns.bind("<Double-1>",lambda event:self.review())
        actions = ttk.Frame(root)
        actions.grid(row=4,column=0,sticky="ew",padx=12,pady=6)
        self.review_button = ttk.Button(actions,text="Review selected turn",command=self.review)
        self.review_button.pack(side="left")
        self.new_button = ttk.Button(actions,text="New conversation",command=self.create_chat)
        self.new_button.pack(side="left",padx=8)
        self.fork_button = ttk.Button(actions,text="Branch through turn",command=self.fork_chat)
        self.fork_button.pack(side="left")
        self.compose_button = ttk.Button(actions,text="Compose message",command=self.compose)
        self.compose_button.pack(side="left",padx=8)
        ttk.Label(root,text="User (saved text)").grid(row=5,column=0,sticky="w",padx=12)
        self.user = DocumentEditor._text_area(root,6)
        ttk.Label(root,text="Assistant (saved text)").grid(row=7,column=0,sticky="w",padx=12)
        self.assistant = DocumentEditor._text_area(root,8)
        alternatives = ttk.Frame(root)
        alternatives.grid(row=9,column=0,sticky="ew",padx=12,pady=6)
        self.regenerate_button = ttk.Button(alternatives,text="Regenerate reviewed response",
                                           command=self.regenerate,state="disabled")
        self.regenerate_button.pack(side="left")
        self.regenerate_stop = ttk.Button(alternatives,text="Stop regeneration",
                                         command=self.stop_regeneration,state="disabled")
        self.regenerate_stop.pack(side="left",padx=8)
        self.provenance_button = ttk.Button(alternatives,text="Inspect provenance",command=self.inspect_provenance,state="disabled")
        self.provenance_button.pack(side="left")
        navigation = ttk.Frame(root)
        navigation.grid(row=10,column=0,sticky="ew",padx=12,pady=(0,8))
        navigation.columnconfigure(1,weight=1)
        self.related_button = ttk.Button(navigation,text="Find related",command=self.show_related)
        self.related_button.grid(row=0,column=0)
        self.related_choice = ttk.Combobox(navigation,state="readonly")
        self.related_choice.grid(row=0,column=1,sticky="ew",padx=8)
        self.open_related_button = ttk.Button(navigation,text="Open related",command=self.open_related)
        self.open_related_button.grid(row=0,column=2)
        self.compare_button = ttk.Button(navigation,text="Compare responses",command=self.compare_related)
        self.compare_button.grid(row=0,column=3,padx=(8,0))
        self.clear_related()
        self.clear_preview()
        self.browser_theme = BrowserTheme(root)
        self.populate()
        root.protocol("WM_DELETE_WINDOW",self.close)

    @staticmethod
    def _tree(parent,column,columns,labels):
        from tkinter import ttk
        frame = ttk.Frame(parent)
        frame.grid(row=0,column=column,sticky="nsew",padx=4)
        frame.columnconfigure(0,weight=1)
        frame.rowconfigure(0,weight=1)
        tree = ttk.Treeview(frame,columns=columns,show="headings",selectmode="browse",height=5)
        for key,label in zip(columns,labels):
            tree.heading(key,text=label)
            tree.column(key,width=210 if key=="conversation" else 65)
        scrollbar = ttk.Scrollbar(frame,orient="vertical",command=tree.yview)
        tree.configure(yscrollcommand=scrollbar.set)
        tree.grid(row=0,column=0,sticky="nsew")
        scrollbar.grid(row=0,column=1,sticky="ns")
        return tree

    @staticmethod
    def _set_text(widget,body):
        widget.configure(state="normal")
        widget.delete("1.0","end")
        widget.insert("1.0",body)
        exact = widget.get("1.0","end-1c") == body
        if not exact:
            widget.delete("1.0","end")
        widget.configure(state="disabled")
        if not exact:
            raise HistoryError("Saved turn cannot be displayed exactly")

    def selection_changed(self):
        if self.turns.selection() != self.reviewed:
            self.clear_preview()

    def clear_preview(self):
        self.reviewed = None
        self.fork_button.configure(state="disabled")
        self.regenerate_button.configure(state="disabled")
        self.provenance_button.configure(state="disabled")
        self._set_text(self.user,"")
        self._set_text(self.assistant,"")

    def clear_related(self):
        self.related_source = None
        self.related_refs = []
        self.related_choice.configure(values=())
        self.related_choice.set("")
        self.open_related_button.configure(state="disabled")
        self.compare_button.configure(state="disabled")

    def show_related(self):
        if self.busy:
            return
        self.clear_related()
        selected = self.chats.selection()
        if len(selected) != 1:
            self.status.set("Select a conversation before finding related conversations.")
            return
        try:
            refs = self.session.related(selected[0])
            self.related_source,self.related_refs = selected[0],refs
            labels = [f"{r['relation'].title()} · {r['conversation']} · prefix {r['through']}"
                      for r in refs]
            self.related_choice.configure(values=labels)
            if refs:
                self.related_choice.current(0)
                self.open_related_button.configure(state="normal")
                self.compare_button.configure(state="normal")
            self.status.set(f"{len(refs)} direct related conversations. Select one to open.")
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def open_related(self):
        if self.busy:
            return
        try:
            index = self.related_choice.current()
            if (self.chats.selection() != (self.related_source,) or
                    not 0 <= index < len(self.related_refs)):
                raise HistoryError("Select a current related conversation")
            if self.session.related(self.related_source) != self.related_refs:
                raise HistoryError("Related conversations changed; refresh project")
            target = self.related_refs[index]["conversation"]
            if not self.chats.exists(target):
                raise HistoryError("Related conversation unavailable; refresh project")
            self.chats.selection_set(target)
            self.chats.see(target)
            self.select_chat()
        except (AccountError,HistoryError) as exc:
            self.clear_related()
            self.status.set(str(exc))

    def compare_related(self):
        if self.busy:
            return
        import tkinter as tk
        from tkinter import ttk
        from .document_editor import DocumentEditor
        dialog = None
        try:
            index = self.related_choice.current()
            if (self.chats.selection() != (self.related_source,) or
                    not 0 <= index < len(self.related_refs)):
                raise HistoryError("Select a current related conversation")
            if self.session.related(self.related_source) != self.related_refs:
                raise HistoryError("Related conversations changed; refresh project")
            result = self.session.compare_related(self.related_source,self.related_refs[index])
            dialog = tk.Toplevel(self.root)
            dialog.title("Compare saved responses")
            dialog.transient(self.root)
            dialog.minsize(720,450)
            dialog.columnconfigure(0,weight=1)
            dialog.rowconfigure(2,weight=1)
            dialog.rowconfigure(3,weight=3)
            ttk.Label(dialog,text=f"Turn {result['sequence']} · Project revision {result['project_revision']} · Read-only snapshot").grid(row=0,column=0,sticky="w",padx=12,pady=8)
            ttk.Label(dialog,text="Shared saved prompt").grid(row=1,column=0,sticky="w",padx=12)
            prompt = DocumentEditor._text_area(dialog,2)
            self._set_text(prompt,result["prompt"])
            panels = ttk.Frame(dialog)
            panels.grid(row=3,column=0,sticky="nsew")
            panels.rowconfigure(0,weight=1)
            responses = []
            for column,key,label in ((0,"original","Original"),(1,"alternative","Regenerated")):
                panels.columnconfigure(column,weight=1,uniform="comparison")
                panel = ttk.Frame(panels)
                panel.grid(row=0,column=column,sticky="nsew")
                panel.columnconfigure(0,weight=1)
                panel.rowconfigure(1,weight=1)
                ttk.Label(panel,text=f"{label}\n{result[key+'_id']}\nRevision {result[key+'_revision']}",wraplength=340).grid(row=0,column=0,sticky="w",padx=12)
                response = DocumentEditor._text_area(panel,1)
                self._set_text(response,result[key])
                responses.append(response)
            def close():
                self.comparison = None
                self.busy = False
                dialog.destroy()
            ttk.Button(dialog,text="Close comparison",command=close).grid(row=4,column=0,sticky="e",padx=12,pady=8)
            dialog.protocol("WM_DELETE_WINDOW",close)
            self.comparison = (dialog,prompt,*responses)
            self.busy = True
            apply_child_theme(self.root,dialog)
            dialog.grab_set()
            dialog.focus_set()
            self.status.set("Comparing two saved responses. No request sent.")
        except (AccountError,HistoryError,tk.TclError) as exc:
            if dialog is not None:
                dialog.destroy()
            self.comparison = None
            self.busy = False
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Comparison unavailable")

    def inspect_provenance(self):
        if self.busy:
            return
        import tkinter as tk
        from tkinter import ttk
        import json
        from .document_editor import DocumentEditor
        dialog = None
        selection = self.turns.selection()
        if selection != self.reviewed or len(selection)!=1 or selection[0] not in self.refs:
            self.status.set("Review a saved turn before inspecting provenance.")
            return
        try:
            ref = self.refs[selection[0]]
            metadata = self.session.provenance(ref)
            # An explicit allowlist is returned by the store; missing keys
            # are not reconstructed from today's settings.
            fields = ("requested_model","model_alias","model_scope","project_revision",
                      "instructions_included","item_ids","source_refs","replayed_turns",
                      "regenerated_from","history_requested")
            body = "\n\n".join(f"{key.replace('_',' ')}: " +
                (json.dumps(metadata[key],ensure_ascii=True,indent=2) if key in metadata else "Not recorded")
                for key in fields)
            dialog = tk.Toplevel(self.root)
            dialog.title("Saved request provenance")
            dialog.transient(self.root)
            dialog.minsize(620,460)
            dialog.columnconfigure(0,weight=1)
            dialog.rowconfigure(1,weight=1)
            ttk.Label(dialog,text=f"Turn {ref['sequence']} · Conversation {ref['conversation']}\n"
                "Saved local request metadata only. Not provider attestation or a complete replay log.",
                wraplength=580).grid(row=0,column=0,sticky="w",padx=12,pady=8)
            text = DocumentEditor._text_area(dialog,1)
            self._set_text(text,body)
            def close():
                self.provenance_dialog = None
                self.busy = False
                dialog.destroy()
            ttk.Button(dialog,text="Close",command=close).grid(row=2,column=0,sticky="e",padx=12,pady=8)
            dialog.protocol("WM_DELETE_WINDOW",close)
            self.provenance_dialog = (dialog,text)
            self.busy = True
            apply_child_theme(self.root,dialog)
            dialog.grab_set()
            dialog.focus_set()
        except (AccountError,HistoryError,tk.TclError) as exc:
            if dialog is not None:
                dialog.destroy()
            self.provenance_dialog = None
            self.busy = False
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Provenance unavailable")

    def manage_theme(self):
        if self.busy:
            return
        import tkinter as tk
        try:
            reviewed = self.session.project_theme()
            self.busy = True
            def finished(changed):
                self.theme_dialog = None
                self.busy = False
                if changed:
                    self.refresh()
            self.theme_dialog = ThemeDialog(self.root,self.session,reviewed,finished)
        except (AccountError,HistoryError,tk.TclError) as exc:
            self.busy = False
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Theme editor unavailable")

    def manage_appearance(self):
        if self.busy:
            return
        from .project_appearance import AppearanceDialog
        import tkinter as tk
        try:
            reviewed = self.session.project_appearance()
            self.busy = True
            def finished(changed):
                self.appearance_dialog = None
                self.busy = False
                if changed:
                    self.refresh()
                    if self.session.snapshot is None:
                        self.status.set("Appearance saved; refresh to verify. Do not repeat the change.")
                    else:
                        self.status.set("Project appearance saved locally.")
            self.appearance_dialog = AppearanceDialog(self.root,self.session,reviewed,finished)
        except (AccountError,HistoryError,tk.TclError) as exc:
            self.busy = False
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Appearance editor unavailable")

    def manage_connections(self):
        """Manage local labels only; no transport, credentials or executable grants."""
        if self.busy:
            return
        from .connection_manager import ConnectionDialog
        import tkinter as tk
        try:
            reviewed = self.session.connection_inventory()
            self.busy = True
            def finished(changed):
                self.connection_dialog = None
                self.busy = False
                if changed:
                    self.refresh()
                    if self.session.snapshot is None:
                        self.status.set("Definition changed; refresh to verify. Do not repeat the change.")
                    else:
                        self.status.set("Project connection definition changed. No live connection was made.")
            self.connection_dialog = ConnectionDialog(self.root,self.session,reviewed,finished)
        except (AccountError,HistoryError,tk.TclError) as exc:
            self.busy = False
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Connection manager unavailable")

    def show_references(self,refs):
        self.clear_related()
        self.clear_preview()
        self.refs = {}
        self.turns.delete(*self.turns.get_children())
        for ref in refs:
            identifier = f"{ref['conversation']}:{ref['sequence']}"
            self.refs[identifier] = ref
            self.turns.insert("","end",iid=identifier,
                              values=(ref["conversation"],ref["sequence"]))

    def populate(self):
        self.show_references([])
        self.chats.delete(*self.chats.get_children())
        snapshot = self.session._current()
        self.scope.set(f"Profile {self.session.account} · {snapshot['name']} · Project revision {snapshot['revision']}")
        try:
            self.browser_theme.apply(self.session.project_theme()[1])
        except (AccountError,HistoryError):
            self.browser_theme.apply("system")
        from .project_appearance import draw_badge
        self.project_badge.delete("all")
        self.appearance_label.set("Appearance unavailable; refresh project.")
        try:
            appearance = self.session.project_appearance()
            draw_badge(self.project_badge,appearance["glyph"],appearance["color"])
            self.appearance_label.set(f"{appearance['glyph']} · {appearance['color']}"+
                (f" · {appearance['description']}" if appearance["description"] else ""))
        except (AccountError,HistoryError):
            pass
        for item in snapshot["chats"]:
            self.chats.insert("","end",iid=item["id"],values=(item["id"],len(item["turns"])))
        self.status.set(f"{len(snapshot['chats'])} saved conversations. Select one or search.")

    def refresh(self):
        if self.busy:
            return
        self.show_references([])
        self.chats.delete(*self.chats.get_children())
        self.scope.set("")
        self.browser_theme.apply("system")
        self.project_badge.delete("all")
        self.appearance_label.set("")
        try:
            self.session.refresh()
            self.populate()
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def select_chat(self):
        selected = self.chats.selection()
        if len(selected)!=1:
            return
        self.show_references([])
        try:
            refs = self.session.references(selected[0])
            self.show_references(refs)
            self.status.set(f"{len(refs)} retained turns. Review one explicitly.")
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def search(self):
        if self.busy:
            return
        self.show_references([])
        # Clear the chat selection before presenting search results.
        self.chats.selection_remove(*self.chats.selection())
        try:
            result = self.session.search(self.query.get())
            self.show_references(result["matches"])
            suffix = " · truncated; narrow search" if result["truncated"] else ""
            self.status.set(f"{len(result['matches'])} matching turns"+suffix)
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def _confirm_mutation(self, ref=None):
        from tkinter import messagebox
        if self.busy:
            return
        self.busy = True
        self.new_button.configure(state="disabled")
        self.fork_button.configure(state="disabled")
        identifier = None
        try:
            snapshot = self.session._current()
            revision = snapshot["revision"]
            if ref is None:
                question = f"Create an empty conversation in this project at revision {revision}?"
            else:
                question = (f"Copy all {ref['sequence']} complete turns through the reviewed turn "
                            f"into a new conversation in this project? The original is unchanged. "
                            f"Project revision {revision}, conversation revision {ref['conversation_revision']}.")
            if not messagebox.askyesno("Confirm conversation change",question,parent=self.root):
                return
            if self.session.snapshot is not snapshot:
                raise HistoryError("Project snapshot changed; review again")
            if ref is None:
                identifier = self.session.create(revision=revision,confirmed=True)
            else:
                selection = self.turns.selection()
                if selection != self.reviewed or len(selection)!=1 or self.refs.get(selection[0]) != ref:
                    raise HistoryError("Selected turn changed; review again")
                identifier = self.session.fork(ref,revision=revision,confirmed=True)
        except (AccountError,HistoryError) as exc:
            self.clear_preview()
            self.status.set(str(exc))
        finally:
            self.busy = False
            self.new_button.configure(state="normal")
            if self.reviewed is not None and self.turns.selection() == self.reviewed:
                self.fork_button.configure(state="normal")
        if identifier is not None:
            # A committed mutation must not be retried if the refresh fails.
            self.refresh()
            if self.chats.exists(identifier):
                self.chats.selection_set(identifier)
                self.chats.see(identifier)
                self.select_chat()
            else:
                self.status.set("Conversation created; refresh to locate it. Do not retry creation.")

    def create_chat(self):
        self._confirm_mutation()

    def fork_chat(self):
        selection = self.turns.selection()
        if self.busy:
            return
        if selection != self.reviewed or len(selection)!=1 or selection[0] not in self.refs:
            self.status.set("Review a saved turn before branching.")
            return
        self._confirm_mutation(dict(self.refs[selection[0]]))

    def regenerate(self):
        import gc
        from queue import Queue
        from threading import Thread
        from tkinter import messagebox
        from .conversation_composer import ConversationComposer,RequestControl,run_regeneration
        if self.busy:
            return
        selected = self.turns.selection()
        if selected != self.reviewed or len(selected)!=1 or selected[0] not in self.refs:
            self.status.set("Review a saved turn before regenerating.")
            return
        ref = dict(self.refs[selected[0]])
        snapshot = self.session._current()
        self.busy = True
        self.regenerate_button.configure(state="disabled")
        launched = False
        try:
            service = ConversationComposer(self.session.accounts,self.session.account,self.session.project)
            plan = service.prepare_regeneration(ref["conversation"],snapshot["revision"],
                         ref["conversation_revision"],ref["sequence"])
            if self.user.get("1.0","end-1c") != plan.prompt:
                raise HistoryError("Displayed prompt changed; review again")
            preference = plan.preference
            question = (f"Regenerate turn {plan.sequence} with {preference.effective_model} at "
                        f"{preference.profile.endpoint}? Only the reviewed user prompt will be sent. "
                        f"A successful response creates a new branch with the preceding {plan.sequence-1} "
                        "complete turns; the original remains unchanged. No prior turns, old answer, "
                        "sources or instructions are automatically transmitted. The local service may "
                        "retain or forward the prompt.")
            if not messagebox.askyesno("Confirm response regeneration",question,parent=self.root):
                return
            if (self.session.snapshot is not snapshot or self.turns.selection()!=selected
                    or self.reviewed!=selected or self.refs.get(selected[0])!=ref
                    or self.user.get("1.0","end-1c")!=plan.prompt):
                raise HistoryError("Reviewed turn changed; review again")
            control,results = RequestControl(),Queue(maxsize=1)
            self.regeneration = (control,results)
            self.regenerate_stop.configure(state="normal")
            self.status.set("Regenerating response; original remains unchanged.")
            gc.collect()
            Thread(target=run_regeneration,args=(service,plan,control,results),daemon=True).start()
            launched = True
            self.root.after(40,self.poll_regeneration)
        except (AccountError,HistoryError) as exc:
            self.clear_preview()
            self.status.set(str(exc))
        finally:
            if not launched:
                self.busy = False
                self.regeneration = None
                self.regenerate_stop.configure(state="disabled")
                if self.reviewed==self.turns.selection() and self.reviewed is not None:
                    self.regenerate_button.configure(state="normal")

    def stop_regeneration(self):
        if self.regeneration is None:
            return
        control,_ = self.regeneration
        self.regenerate_stop.configure(state="disabled")
        if control.stop():
            self.status.set("Stopping locally; no branch will be saved. Provider cancellation unconfirmed.")
        else:
            self.status.set("Regeneration entered save or finished; awaiting result.")

    def poll_regeneration(self):
        from queue import Empty
        _,results = self.regeneration
        try:
            child,error = results.get_nowait()
        except Empty:
            self.root.after(40,self.poll_regeneration)
            return
        self.busy = False
        self.regeneration = None
        self.regenerate_stop.configure(state="disabled")
        self.clear_preview()
        if error is not None:
            self.status.set(error)
            return
        self.refresh()
        if self.chats.exists(child):
            self.chats.selection_set(child)
            self.chats.see(child)
            self.select_chat()
            self.status.set("Alternative response saved in new branch. Review its last turn.")
        else:
            self.status.set("Alternative saved; refresh to locate it. Do not regenerate again.")

    def close(self):
        if self.composer is not None:
            self.composer.root.lift()
        elif not self.busy:
            self.root.destroy()

    def compose(self):
        from .conversation_composer import ConversationComposer, ComposerDialog
        import tkinter as tk
        if self.busy:
            return
        selected = self.chats.selection()
        if len(selected)!=1:
            self.status.set("Select a conversation before composing.")
            return
        try:
            snapshot = self.session._current()
            item = next((c for c in snapshot["chats"] if c["id"]==selected[0]),None)
            if item is None:
                raise HistoryError("Select a retained conversation")
            service = ConversationComposer(self.session.accounts,self.session.account,self.session.project)
            chat = item["id"]
            def finished(sequence):
                self.composer = None
                self.busy = False
                # The composer may have changed the project model or refreshed
                # its target even when no message was saved.
                self.refresh()
                if self.chats.exists(chat):
                    self.chats.selection_set(chat)
                    self.chats.see(chat)
                    self.select_chat()
                    if sequence is not None:
                        self.status.set(f"Saved turn {sequence}. Select it to review the response.")
                elif sequence is not None:
                    self.status.set("Turn saved; refresh to locate it. Do not resend.")
            self.busy = True
            self.composer = ComposerDialog(self.root,service,chat,snapshot["revision"],item["revision"],finished)
        except (AccountError,HistoryError,tk.TclError) as exc:
            self.busy = False
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Composer unavailable")

    def review(self):
        if self.busy:
            return
        import tkinter as tk
        self.clear_preview()
        selection = self.turns.selection()
        if len(selection)!=1 or selection[0] not in self.refs:
            self.status.set("Select a turn to review.")
            return
        try:
            ref = self.refs[selection[0]]
            turn = self.session.read(ref)
            self._set_text(self.user,turn["user"])
            self._set_text(self.assistant,turn["assistant"])
            self.reviewed = selection
            self.fork_button.configure(state="normal")
            self.regenerate_button.configure(state="normal")
            self.provenance_button.configure(state="normal")
            self.status.set(f"Saved turn {ref['sequence']} · conversation revision {ref['conversation_revision']}")
        except (AccountError,HistoryError,tk.TclError) as exc:
            self.clear_preview()
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Turn preview unavailable")


def launch_browser(accounts,account,project):
    try:
        import tkinter as tk
    except ImportError:
        raise HistoryError("Optional conversation browser requires Python Tk support") from None
    session = ConversationSession(accounts,account,project)
    try:
        root = tk.Tk()
    except tk.TclError:
        raise HistoryError("Desktop display unavailable") from None
    try:
        icons.show(root)
        ConversationBrowser(root,session)
        root.mainloop()
    except tk.TclError:
        raise HistoryError("Desktop conversation browser unavailable") from None
    finally:
        try:
            root.destroy()
        except tk.TclError:
            pass
