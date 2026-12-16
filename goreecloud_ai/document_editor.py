"""Optional owner-local desktop text editor; no listener or provider access."""
from .accounts import AccountError
from .document_sources import DocumentSources, TEXT_SUFFIXES
from .history import HistoryError


class DocumentSession:
    """A single explicit project/source snapshot and reviewed edit."""

    def __init__(self, accounts, account, project, revision, source):
        self.documents = DocumentSources(accounts)
        self.documents._revision(revision)
        self.account, self.project = account, project
        selected = self.documents.read_source(account, project, source)
        if selected["revision"] != revision:
            raise HistoryError("Project changed; review current revision")
        self.source, self.revision = source, revision
        self.title = selected["title"]
        self.body = selected["body"]
        self.editable = selected["provenance"] in {"local-file:"+s[1:] for s in TEXT_SUFFIXES}
        self.plan = None
        self.proposed = None

    def review(self, body):
        self.plan = self.proposed = None
        if not self.editable:
            raise HistoryError("Document is read-only")
        result = self.documents.preview_edit(self.account, self.project, self.revision,
                                             self.source, body=body)
        self.plan, self.proposed = result, body
        return result

    def save(self, body):
        if (not self.editable or self.plan is None or not self.plan["changed"]
                or body != self.proposed):
            raise HistoryError("Review the exact changed text before saving")
        identifier = self.documents.revise_text(
            self.account, self.project, self.revision, self.source, body=body,
            expected_plan=self.plan["plan_digest"])
        self.source, self.revision, self.body = identifier, self.revision+1, body
        self.plan = self.proposed = None
        return identifier


class DocumentEditor:
    """Plain native widgets. HTML/code are text, never rendered or executed."""

    def __init__(self, root, session):
        import tkinter as tk
        from tkinter import ttk
        self.root, self.session = root, session
        root.title("GoreeCloud AI | Document editor (development)")
        root.minsize(560, 420)
        root.columnconfigure(0, weight=1)
        root.rowconfigure(2, weight=3)
        root.rowconfigure(4, weight=2)
        self.title = ttk.Label(root, text=session.title, wraplength=520)
        self.title.grid(row=0, column=0, sticky="ew", padx=12, pady=(12,4))
        self.status = tk.StringVar(value="Editable text" if session.editable else "Read-only extracted text")
        ttk.Label(root, textvariable=self.status, wraplength=520).grid(
            row=1, column=0, sticky="ew", padx=12)
        self.text = self._text_area(root, 2, undo=True)
        self.text.insert("1.0", session.body)
        self.text.edit_reset()
        if self.body() != session.body:
            raise HistoryError("Document cannot be represented exactly by this editor")
        if not session.editable:
            self.text.configure(state="disabled")
        actions = ttk.Frame(root)
        actions.grid(row=3, column=0, sticky="ew", padx=12, pady=8)
        self.review_button = ttk.Button(actions, text="Review changes", command=self.review)
        self.review_button.pack(side="left", padx=(0,8))
        self.save_button = ttk.Button(actions, text="Save new version", command=self.save, state="disabled")
        self.save_button.pack(side="left")
        if not session.editable:
            self.review_button.configure(state="disabled")
        self.preview = self._text_area(root, 4)
        self._show_preview("Review changes before saving. Original versions are preserved.")
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.text.focus_set()

    @staticmethod
    def _text_area(root, row, **kwargs):
        import tkinter as tk
        from tkinter import ttk
        frame = ttk.Frame(root)
        frame.grid(row=row, column=0, sticky="nsew", padx=12, pady=(4,8))
        frame.columnconfigure(0, weight=1)
        frame.rowconfigure(0, weight=1)
        text = tk.Text(frame, wrap="word", height=6, **kwargs)
        scroll = ttk.Scrollbar(frame, orient="vertical", command=text.yview)
        text.configure(yscrollcommand=scroll.set)
        text.grid(row=0, column=0, sticky="nsew")
        scroll.grid(row=0, column=1, sticky="ns")
        return text

    def body(self):
        return self.text.get("1.0", "end-1c")

    def _show_preview(self, body):
        self.preview.configure(state="normal")
        self.preview.delete("1.0", "end")
        self.preview.insert("1.0", body)
        self.preview.configure(state="disabled")

    def review(self):
        self.save_button.configure(state="disabled")
        try:
            result = self.session.review(self.body())
            span = result["replacement"]
            self._show_preview("Previous text:\n"+span["old_text"]+"\n\nProposed text:\n"+span["new_text"])
            self.status.set("Review the proposed replacement." if result["changed"] else "No changes.")
            if result["changed"]:
                self.save_button.configure(state="normal")
        except (AccountError, HistoryError) as exc:
            self.status.set(str(exc))
            self._show_preview("Review unavailable. Your draft is preserved.")

    def save(self):
        self.save_button.configure(state="disabled")
        try:
            self.session.save(self.body())
            self.text.edit_reset()
            self._show_preview("Saved as a new version. Previous versions remain available.")
            self.status.set("Saved new version at project revision "+str(self.session.revision))
        except (AccountError, HistoryError) as exc:
            self.status.set(str(exc))
            self._show_preview("Save refused. Your draft is preserved; review again.")

    def close(self):
        from tkinter import messagebox
        if self.body() != self.session.body and not messagebox.askyesno(
                "Discard unsaved changes?", "Close without saving the current draft?", parent=self.root):
            return
        self.root.destroy()


def launch(accounts, account, project, revision, source):
    try:
        import tkinter as tk
    except ImportError:
        raise HistoryError("Optional desktop editor requires Python Tk support") from None
    session = DocumentSession(accounts, account, project, revision, source)
    try:
        root = tk.Tk()
    except tk.TclError:
        raise HistoryError("Desktop display unavailable") from None
    try:
        DocumentEditor(root, session)
        root.mainloop()
    except tk.TclError:
        raise HistoryError("Desktop editor unavailable") from None
    finally:
        try:
            root.destroy()
        except tk.TclError:
            pass
