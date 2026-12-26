"""Owner-local project document browser; explicit, bounded file imports."""
import hashlib
import os
import stat
from pathlib import Path

from .accounts import AccountError
from .document_editor import DocumentEditor, DocumentSession
from .document_sources import DocumentSources, MAX_DOCUMENT_BYTES, TEXT_SUFFIXES, extract_document
from .history import HistoryError


def read_selected_file(path):
    """Read a user-selected regular file once, without following final symlinks."""
    path = Path(path)
    if not path.is_absolute() or path.suffix.lower() not in TEXT_SUFFIXES | {".docx"}:
        raise HistoryError("Select a supported local document")
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as stream:
            before = os.fstat(stream.fileno())
            if not stat.S_ISREG(before.st_mode) or not 1 <= before.st_size <= MAX_DOCUMENT_BYTES:
                raise HistoryError("Invalid or oversized document")
            raw = stream.read(MAX_DOCUMENT_BYTES+1)
            after = os.fstat(stream.fileno())
            if (len(raw) != before.st_size or len(raw) > MAX_DOCUMENT_BYTES
                    or (before.st_size,before.st_mtime_ns,before.st_ctime_ns) !=
                       (after.st_size,after.st_mtime_ns,after.st_ctime_ns)):
                raise HistoryError("Document changed while reading")
    except OSError:
        raise HistoryError("Unable to read selected regular file") from None
    return path.name, raw


class WorkspaceSession:
    def __init__(self, accounts, account, project):
        self.accounts, self.account, self.project = accounts, account, project
        self.documents = DocumentSources(accounts)
        self.pending = None
        self.refresh()

    def refresh(self):
        self.pending = None
        snapshot = self.documents.inventory(self.account,self.project)
        self.revision, self.sources = snapshot["revision"], snapshot["sources"]
        return self.sources

    def search(self, query, *, provenance=None):
        """Search one reviewed project snapshot using the existing bounded backend."""
        if provenance is not None and provenance not in {s["provenance"] for s in self.sources}:
            raise HistoryError("Select a source type from this project")
        if not isinstance(query,str):
            raise HistoryError("Invalid source search query")
        if query.strip():
            result = self.documents.search(self.account,self.project,self.revision,query,provenance=provenance)
            matches, truncated = result["sources"], result["truncated"]
        else:
            matches, truncated = self.sources, False
            if provenance is not None:
                matches = [item for item in matches if item["provenance"] == provenance]
        return {"sources":matches,"truncated":truncated}

    def open(self, source):
        selected = next((item for item in self.sources if item["id"] == source), None)
        if selected is None:
            raise HistoryError("Select a source from this project")
        session = DocumentSession(self.accounts,self.account,self.project,self.revision,source)
        if (hashlib.sha256(session.body.encode("utf-8")).hexdigest() != selected["sha256"]
                or session.title != selected["title"] or session.provenance != selected["provenance"]):
            raise HistoryError("Source changed; refresh the project")
        return session

    def create_document(self, filename, body, *, revision, confirmed=False):
        if confirmed is not True:
            raise HistoryError("Review and confirm the new document")
        if revision != self.revision:
            raise HistoryError("Project changed; review the new document again")
        identifier = self.documents.create_document(
            self.account,self.project,revision,filename=filename,body=body)
        return identifier

    def prepare_import(self, path, *, retain_original=False):
        self.pending = None
        if type(retain_original) is not bool:
            raise HistoryError("Invalid retention preference")
        filename, raw = read_selected_file(path)
        document = extract_document(filename,raw)
        self.pending = (self.revision,filename,raw,retain_original)
        return {"title":filename,"format":document["format"],"body":document["body"],
                "bytes":len(raw),"retain_original":retain_original}

    def commit_import(self, *, confirmed=False):
        if confirmed is not True or self.pending is None:
            raise HistoryError("Preview and confirm the selected import")
        revision,filename,raw,retain_original = self.pending
        self.pending = None
        if revision != self.revision:
            raise HistoryError("Project changed; review the import again")
        identifier = self.documents.import_document(
            self.account,self.project,revision,filename=filename,raw=raw,
            retain_original=retain_original)
        self.refresh()
        return identifier


class DocumentWorkspace:
    def __init__(self, root, session):
        import tkinter as tk
        from tkinter import ttk
        self.root,self.session = root,session
        self.editor = None
        self.create_dialog = None
        root.title("GoreeCloud AI | Project documents (development)")
        root.minsize(600,420)
        root.columnconfigure(0,weight=1)
        root.rowconfigure(3,weight=1)
        self.status = tk.StringVar()
        ttk.Label(root,text="Project documents").grid(row=0,column=0,sticky="w",padx=12,pady=8)
        ttk.Label(root,textvariable=self.status,wraplength=560).grid(row=1,column=0,sticky="ew",padx=12)
        filters = ttk.Frame(root)
        filters.grid(row=2,column=0,sticky="ew",padx=12,pady=4)
        filters.columnconfigure(1,weight=1)
        ttk.Label(filters,text="Search").grid(row=0,column=0,padx=(0,6))
        self.query = tk.StringVar()
        self.search_entry = ttk.Entry(filters,textvariable=self.query)
        self.search_entry.grid(row=0,column=1,sticky="ew")
        self.search_entry.bind("<Return>",lambda event:self.populate())
        self.search_button = ttk.Button(filters,text="Find",command=self.populate)
        self.search_button.grid(row=0,column=2,padx=6)
        self.clear_button = ttk.Button(filters,text="Clear",command=self.clear_search)
        self.clear_button.grid(row=0,column=3)
        ttk.Label(filters,text="Source type").grid(row=1,column=0,pady=4)
        self.types = ttk.Combobox(filters,state="readonly")
        self.types.grid(row=1,column=1,columnspan=3,sticky="ew")
        self.types.bind("<<ComboboxSelected>>",lambda event:self.populate())
        self.type_options = []
        self.sort_column = "title"
        self.sort_descending = False
        self.column_labels = {"title": "Document", "format": "Source type",
                              "bytes": "Text bytes"}
        frame = ttk.Frame(root)
        frame.grid(row=3,column=0,sticky="nsew",padx=12,pady=8)
        frame.columnconfigure(0,weight=1)
        frame.rowconfigure(0,weight=1)
        self.tree = ttk.Treeview(frame,columns=("title","format","bytes"),show="headings",selectmode="browse")
        for column,label,width in (("title","Document",230),("format","Source type",140),("bytes","Text bytes",90)):
            self.tree.heading(column,text=label,command=lambda key=column:self.sort_by(key))
            self.tree.column(column,width=width)
        scroll = ttk.Scrollbar(frame,orient="vertical",command=self.tree.yview)
        self.tree.configure(yscrollcommand=scroll.set)
        self.tree.grid(row=0,column=0,sticky="nsew")
        scroll.grid(row=0,column=1,sticky="ns")
        self.tree.bind("<Double-1>",lambda event:self.open_selected())
        self.tree.bind("<Return>",lambda event:self.open_selected())
        actions = ttk.Frame(root)
        actions.grid(row=4,column=0,sticky="ew",padx=12,pady=8)
        self.refresh_button = ttk.Button(actions,text="Refresh",command=self.refresh)
        self.refresh_button.pack(side="left")
        self.open_button = ttk.Button(actions,text="Open selected",command=self.open_selected)
        self.open_button.pack(side="left",padx=8)
        self.import_button = ttk.Button(actions,text="Import file",command=self.import_file)
        self.import_button.pack(side="left")
        self.new_button = ttk.Button(actions,text="New document",command=self.new_document)
        self.new_button.pack(side="left",padx=8)
        self.retain = tk.BooleanVar(value=False)
        ttk.Checkbutton(root,text="Retain exact original upload bytes (optional)",variable=self.retain).grid(
            row=5,column=0,sticky="w",padx=12,pady=(0,12))
        self.populate()
        root.protocol("WM_DELETE_WINDOW",self.close)

    def clear_search(self):
        self.query.set("")
        self.types.current(0)
        self.populate()

    def sort_by(self, column):
        """Sort only the visible, already reviewed result set."""
        if column not in self.column_labels:
            return
        if self.sort_column == column:
            self.sort_descending = not self.sort_descending
        else:
            self.sort_column, self.sort_descending = column, False
        self._sort_rows()

    def _sort_rows(self):
        column = self.sort_column
        def key(identifier):
            value = self.tree.set(identifier,column)
            primary = int(value) if column == "bytes" else value.casefold()
            return primary, identifier
        for index, identifier in enumerate(sorted(self.tree.get_children(),key=key,
                                                   reverse=self.sort_descending)):
            self.tree.move(identifier,"",index)
        for name,label in self.column_labels.items():
            suffix = (" ↓" if self.sort_descending else " ↑") if name == column else ""
            self.tree.heading(name,text=label+suffix)

    def populate(self):
        selected = self.types.get() if self.types.current() > 0 else None
        self.type_options = sorted({s["provenance"] for s in self.session.sources})
        self.types.configure(values=["All source types"]+self.type_options)
        self.types.current(self.type_options.index(selected)+1 if selected in self.type_options else 0)
        previous = self.tree.selection()
        self.tree.delete(*self.tree.get_children())
        try:
            result = self.session.search(self.query.get(),
                provenance=self.types.get() if self.types.current()>0 else None)
            for item in result["sources"]:
                self.tree.insert("","end",iid=item["id"],values=(item["title"],item["provenance"],item["bytes"]))
            self._sort_rows()
            if len(previous) == 1 and self.tree.exists(previous[0]):
                self.tree.selection_set(previous[0])
                self.tree.see(previous[0])
            suffix = " · results truncated; narrow search" if result["truncated"] else ""
            self.status.set(f"{len(result['sources'])} of {len(self.session.sources)} retained sources"
                            f" · project revision {self.session.revision}"+suffix)
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def refresh(self):
        try:
            self.session.refresh()
            self.populate()
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))

    def open_selected(self):
        import tkinter as tk
        if self.create_dialog is not None or self.session.pending is not None:
            return
        if self.editor is not None:
            self.editor.root.lift()
            return
        selected = self.tree.selection()
        if len(selected) != 1:
            self.status.set("Select a document first.")
            return
        window = None
        try:
            session = self.session.open(selected[0])
            window = tk.Toplevel(self.root)
            self.editor = DocumentEditor(window,session)
            window.transient(self.root)
            window.grab_set()
            window.bind("<Destroy>",self._editor_closed,add="+")
        except (AccountError,HistoryError,tk.TclError) as exc:
            if window is not None:
                window.destroy()
            self.editor = None
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Editor unavailable")

    def _editor_closed(self,event):
        if self.editor is not None and event.widget == self.editor.root:
            self.editor = None
            self.refresh()

    def new_document(self):
        import tkinter as tk
        from tkinter import messagebox, ttk
        if self.editor is not None or self.session.pending is not None:
            return
        if self.create_dialog is not None:
            self.create_dialog.lift()
            return
        revision = self.session.revision
        busy = False
        dialog = self.create_dialog = tk.Toplevel(self.root)
        dialog.title("New project document")
        dialog.transient(self.root)
        dialog.columnconfigure(0,weight=1)
        dialog.rowconfigure(2,weight=1)
        ttk.Label(dialog,text="Filename (.txt, .md or .markdown)").grid(
            row=0,column=0,sticky="w",padx=12,pady=(12,4))
        self.new_filename = ttk.Entry(dialog)
        self.new_filename.grid(row=1,column=0,sticky="ew",padx=12)
        self.new_text = DocumentEditor._text_area(dialog,2,undo=True)
        error = tk.StringVar(value=f"Project revision {revision}. Enter text, then confirm creation.")
        ttk.Label(dialog,textvariable=error,wraplength=480).grid(
            row=3,column=0,sticky="ew",padx=12)
        def close():
            self.create_dialog = None
            dialog.destroy()
        def cancel():
            if busy:
                return
            if (self.new_filename.get() or self.new_text.get("1.0","end-1c")) and not messagebox.askyesno(
                    "Discard new document?","Discard this unsaved text?",parent=dialog):
                return
            close()
        def snapshot():
            return self.new_filename.get(),self.new_text.get("1.0","end-1c")
        def refresh_target():
            nonlocal revision
            if busy or self.create_dialog is not dialog:
                return
            try:
                self.session.refresh()
                revision = self.session.revision
                self.populate()
                error.set(f"Project revision {revision} refreshed. Draft preserved; review and create again.")
            except (AccountError,HistoryError) as exc:
                error.set(str(exc))
        def create():
            nonlocal busy
            if busy or self.create_dialog is not dialog:
                return
            busy = True
            self.new_save_button.configure(state="disabled")
            self.new_refresh_button.configure(state="disabled")
            selected = snapshot()
            reviewed_revision = revision
            try:
                _, raw = self.session.documents.validate_authored(*selected)
                if not messagebox.askyesno("Create document?",
                        f"Create {selected[0]} ({len(raw)} UTF-8 bytes) at project revision {reviewed_revision}?",
                        parent=dialog):
                    return
                if self.create_dialog is not dialog:
                    return
                if snapshot() != selected or revision != reviewed_revision:
                    raise HistoryError("Draft or project revision changed; review again")
                identifier = self.session.create_document(*selected,revision=reviewed_revision,confirmed=True)
            except (AccountError,HistoryError) as exc:
                error.set(str(exc)+". Use Refresh project if the revision changed.")
                return
            finally:
                busy = False
                if self.create_dialog is dialog:
                    self.new_save_button.configure(state="normal")
                    self.new_refresh_button.configure(state="normal")
            close()
            try:
                self.session.refresh()
                self.clear_search()
                self.tree.selection_set(identifier)
                self.tree.see(identifier)
            except (AccountError,HistoryError,tk.TclError):
                self.status.set("Document created; refresh to locate it. Do not retry creation.")
        buttons = ttk.Frame(dialog)
        buttons.grid(row=4,column=0,sticky="ew",padx=12,pady=8)
        self.new_save_button = ttk.Button(buttons,text="Review and create",command=create)
        self.new_save_button.pack(side="left")
        self.new_refresh_button = ttk.Button(buttons,text="Refresh project",command=refresh_target)
        self.new_refresh_button.pack(side="left",padx=8)
        ttk.Button(buttons,text="Cancel",command=cancel).pack(side="left",padx=8)
        dialog.protocol("WM_DELETE_WINDOW",cancel)
        dialog.grab_set()
        self.new_filename.focus_set()

    def import_file(self):
        import tkinter as tk
        from tkinter import filedialog,ttk
        if self.editor is not None or self.session.pending is not None or self.create_dialog is not None:
            return
        dialog = None
        try:
            path = filedialog.askopenfilename(parent=self.root,title="Select a local document",
                filetypes=[("Supported documents"," ".join("*"+s for s in sorted(TEXT_SUFFIXES | {".docx"})))])
            if not path:
                self.retain.set(False)
                return
            preview = self.session.prepare_import(path,retain_original=self.retain.get())
            dialog = tk.Toplevel(self.root)
            dialog.title("Review import")
            dialog.transient(self.root)
            dialog.columnconfigure(0,weight=1)
            dialog.rowconfigure(1,weight=1)
            ttk.Label(dialog,text=f"{preview['title']} · {preview['bytes']} bytes\n"
                       f"Retain original: {'Yes' if preview['retain_original'] else 'No'}").grid(
                row=0,column=0,padx=12,pady=8,sticky="w")
            text = DocumentEditor._text_area(dialog,1)
            text.insert("1.0",preview["body"])
            if text.get("1.0","end-1c") != preview["body"]:
                dialog.destroy()
                raise HistoryError("Document cannot be previewed exactly")
            text.configure(state="disabled")
            def finish(confirmed):
                try:
                    if confirmed:
                        identifier = self.session.commit_import(confirmed=True)
                        self.clear_search()
                        self.tree.selection_set(identifier)
                        self.tree.see(identifier)
                except (AccountError,HistoryError) as exc:
                    self.status.set(str(exc))
                finally:
                    self.session.pending = None
                    self.retain.set(False)
                    dialog.destroy()
            buttons = ttk.Frame(dialog)
            buttons.grid(row=2,column=0,sticky="ew",padx=12,pady=8)
            ttk.Button(buttons,text="Import reviewed file",command=lambda:finish(True)).pack(side="left")
            ttk.Button(buttons,text="Cancel",command=lambda:finish(False)).pack(side="left",padx=8)
            dialog.protocol("WM_DELETE_WINDOW",lambda:finish(False))
            dialog.grab_set()
        except (AccountError,HistoryError,tk.TclError) as exc:
            if dialog is not None and dialog.winfo_exists():
                dialog.destroy()
            self.session.pending = None
            self.retain.set(False)
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError)) else "Import preview unavailable")

    def close(self):
        if self.editor is not None:
            self.editor.root.lift()
        elif self.create_dialog is not None:
            self.create_dialog.lift()
        elif self.session.pending is None:
            self.root.destroy()


def launch_workspace(accounts, account, project):
    try:
        import tkinter as tk
    except ImportError:
        raise HistoryError("Optional workspace requires Python Tk support") from None
    session = WorkspaceSession(accounts,account,project)
    try:
        root = tk.Tk()
    except tk.TclError:
        raise HistoryError("Desktop display unavailable") from None
    try:
        DocumentWorkspace(root,session)
        root.mainloop()
    except tk.TclError:
        raise HistoryError("Desktop workspace unavailable") from None
    finally:
        try:
            root.destroy()
        except tk.TclError:
            pass
