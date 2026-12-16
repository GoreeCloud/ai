"""Optional owner-local desktop text editor; no listener or provider access."""
import base64
import hashlib
import os
from pathlib import Path
import tempfile

from .accounts import AccountError
from .document_sources import DocumentSources, TEXT_SUFFIXES
from .history import HistoryError
from .document_navigation import (HIGHLIGHT_FORMATS, document_statistics, find_spans,
                                  replace_literal, syntax_spans)
from .document_layout import LineNumberGutter, markdown_blocks


def write_export(path, envelope):
    """Publish verified bytes as a new private file; never replace a target."""
    if envelope["encoding"] == "utf-8":
        raw = envelope["body"].encode("utf-8")
    elif envelope["encoding"] == "base64":
        raw = base64.b64decode(envelope["content"], validate=True)
    else:
        raise HistoryError("Unsupported export encoding")
    if len(raw) != envelope["bytes"] or hashlib.sha256(raw).hexdigest() != envelope["sha256"]:
        raise HistoryError("Export integrity mismatch")
    target = Path(path)
    if not target.is_absolute() or not target.name:
        raise HistoryError("Select an absolute export filename")
    # Stage privately in the selected directory, then atomically publish
    # without overwriting an existing file, symlink or directory.
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=target.parent, prefix=".gcai-export-",
                                         delete=False) as stream:
            temporary = stream.name
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
        os.link(temporary, target)
    except FileExistsError:
        raise HistoryError("Destination exists; choose a new filename") from None
    except OSError:
        raise HistoryError("Export failed; inspect destination before retrying") from None
    finally:
        if temporary is not None:
            try:
                os.unlink(temporary)
            except OSError:
                # Do not claim that a successfully published file failed.
                # The staging file remains OS-user-private.
                pass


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
        self.provenance = selected["provenance"]
        self.body = selected["body"]
        self.editable = selected["provenance"] in {"local-file:"+s[1:] for s in TEXT_SUFFIXES}
        self.plan = None
        self.proposed = None
        self.history_review = None

    def history(self):
        self.plan = self.proposed = self.history_review = None
        return self.documents.version_history(self.account, self.project, self.revision, self.source)

    def preview_ancestor(self, ancestor):
        history = self.history()
        selected = next((v for v in history["versions"][1:] if v["id"] == ancestor), None)
        if selected is None:
            raise HistoryError("Retained ancestor unavailable")
        # Export rechecks the reviewed workspace revision and selected digest.
        exported = self.documents.export_text(self.account, self.project, self.revision,
                                              ancestor, expected_digest=selected["sha256"])
        self.history_review = (ancestor, selected["sha256"], exported["body"])
        return exported["body"]

    def export_snapshot(self, draft, *, original=False):
        if draft != self.body:
            raise HistoryError("Save or discard your draft before exporting")
        source = self.source
        digest = hashlib.sha256(self.body.encode("utf-8")).hexdigest()
        if self.history_review is not None:
            source, digest, _ = self.history_review
        if original:
            status = self.documents.original_status(self.account, self.project, self.revision, source)
            if status["original"] is None:
                raise HistoryError("No retained original for this version")
            return self.documents.export_original(
                self.account, self.project, self.revision, source,
                expected_digest=status["original"]["sha256"])
        return self.documents.export_text(
            self.account, self.project, self.revision, source, expected_digest=digest)

    def restore(self, draft, *, confirmed=False):
        if not self.editable or self.history_review is None or confirmed is not True:
            raise HistoryError("Preview and confirm a retained version before restoring")
        if draft != self.body:
            raise HistoryError("Save or discard your draft before restoring")
        ancestor, digest, body = self.history_review
        identifier = self.documents.restore_version(
            self.account, self.project, self.revision, self.source, ancestor,
            expected_digest=digest, confirm_restore=True)
        self.source, self.revision, self.body = identifier, self.revision+1, body
        self.plan = self.proposed = self.history_review = None
        return identifier

    def review(self, body):
        self.plan = self.proposed = self.history_review = None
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
        self.plan = self.proposed = self.history_review = None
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
        root.rowconfigure(4, weight=3)
        root.rowconfigure(7, weight=2)
        self.title = ttk.Label(root, text=session.title, wraplength=520)
        self.title.grid(row=0, column=0, sticky="ew", padx=12, pady=(12,4))
        self.status = tk.StringVar(value="Editable text" if session.editable else "Read-only extracted text")
        ttk.Label(root, textvariable=self.status, wraplength=520).grid(
            row=1, column=0, sticky="ew", padx=12)
        viewing = ttk.Frame(root)
        viewing.grid(row=2,column=0,sticky="ew",padx=12,pady=4)
        self.wrap = tk.BooleanVar(value=True)
        ttk.Checkbutton(viewing,text="Wrap lines",variable=self.wrap,
                        command=self.update_view).pack(side="left")
        self.monospace = tk.BooleanVar(value=session.provenance not in
            {"local-file:txt","local-file:md","local-file:markdown","local-file:docx-text"}
            and session.editable)
        ttk.Checkbutton(viewing,text="Monospace",variable=self.monospace,
                        command=self.update_view).pack(side="left",padx=8)
        self.position = tk.StringVar()
        ttk.Label(viewing,textvariable=self.position).pack(side="right")
        navigation = ttk.Frame(root)
        navigation.grid(row=3,column=0,sticky="ew",padx=12,pady=4)
        navigation.columnconfigure(1,weight=1)
        ttk.Label(navigation,text="Find in document").grid(row=0,column=0,padx=(0,6))
        self.find_query = tk.StringVar()
        self.find_entry = ttk.Entry(navigation,textvariable=self.find_query)
        self.find_entry.grid(row=0,column=1,sticky="ew")
        self.find_entry.bind("<Return>",lambda event:self.find(1))
        self.find_case = tk.BooleanVar(value=False)
        ttk.Checkbutton(navigation,text="Match case",variable=self.find_case,
                        command=self.clear_find).grid(row=0,column=2,padx=4)
        self.find_previous = ttk.Button(navigation,text="Previous",command=lambda:self.find(-1))
        self.find_previous.grid(row=0,column=3)
        self.find_next = ttk.Button(navigation,text="Next",command=lambda:self.find(1))
        self.find_next.grid(row=0,column=4,padx=(4,0))
        self.find_status = tk.StringVar(value="")
        ttk.Label(navigation,textvariable=self.find_status).grid(row=1,column=0,columnspan=2,sticky="w")
        self.line_query = tk.StringVar()
        self.line_entry = ttk.Entry(navigation,textvariable=self.line_query,width=6)
        self.line_entry.grid(row=1,column=3,sticky="e")
        self.line_entry.bind("<Return>",lambda event:self.go_to_line())
        self.goto_button = ttk.Button(navigation,text="Go to line",command=self.go_to_line)
        self.goto_button.grid(row=1,column=4,sticky="e",padx=(4,0))
        self.line_numbers = tk.BooleanVar(value=True)
        ttk.Checkbutton(navigation,text="Line numbers",variable=self.line_numbers,
                        command=self.update_view).grid(row=1,column=2,sticky="w")
        ttk.Label(navigation,text="Replace with").grid(row=2,column=0,padx=(0,6))
        self.replace_query = tk.StringVar()
        self.replace_entry = ttk.Entry(navigation,textvariable=self.replace_query)
        self.replace_entry.grid(row=2,column=1,columnspan=2,sticky="ew")
        self.replace_button = ttk.Button(navigation,text="Replace all in draft",
                                         command=self.replace_all)
        self.replace_button.grid(row=2,column=3,columnspan=2,sticky="e",pady=(4,0))
        if not session.editable:
            self.replace_entry.configure(state="disabled")
            self.replace_button.configure(state="disabled")
        self.highlight = tk.BooleanVar(value=session.provenance in HIGHLIGHT_FORMATS)
        self.highlight_button = ttk.Checkbutton(viewing,text="Syntax colors",variable=self.highlight,
                                                command=self.update_highlight)
        self.highlight_button.pack(side="left")
        if session.provenance not in HIGHLIGHT_FORMATS:
            self.highlight_button.configure(state="disabled")
        self.statistics = tk.StringVar()
        ttk.Label(navigation,textvariable=self.statistics,wraplength=520).grid(
            row=3,column=0,columnspan=5,sticky="w",pady=(4,0))
        self.find_state = None
        self.text = self._text_area(root, 4, undo=True)
        self.gutter = LineNumberGutter(self.text)
        self.text.insert("1.0", session.body)
        self.text.edit_reset()
        if self.body() != session.body:
            raise HistoryError("Document cannot be represented exactly by this editor")
        if not session.editable:
            self.text.configure(state="disabled")
        actions = ttk.Frame(root)
        actions.grid(row=5, column=0, sticky="ew", padx=12, pady=8)
        self.review_button = ttk.Button(actions, text="Review changes", command=self.review)
        self.review_button.pack(side="left", padx=(0,8))
        self.save_button = ttk.Button(actions, text="Save new version", command=self.save, state="disabled")
        self.save_button.pack(side="left")
        self.export_text_button = ttk.Button(actions, text="Export text",
                                             command=lambda: self.export_file(original=False))
        self.export_text_button.pack(side="left", padx=(8,0))
        self.export_original_button = ttk.Button(actions, text="Export original",
                                                 command=lambda: self.export_file(original=True))
        self.export_original_button.pack(side="left", padx=(8,0))
        if not session.editable:
            self.review_button.configure(state="disabled")
        history_actions = ttk.Frame(root)
        history_actions.grid(row=6, column=0, sticky="ew", padx=12, pady=4)
        history_actions.columnconfigure(1, weight=1)
        self.history_button = ttk.Button(history_actions, text="Version history", command=self.load_history)
        self.history_button.grid(row=0, column=0, padx=(0,8))
        self.versions = ttk.Combobox(history_actions, state="readonly", width=26)
        self.versions.grid(row=0, column=1, sticky="ew")
        self.versions.bind("<<ComboboxSelected>>", self.preview_version)
        self.restore_button = ttk.Button(history_actions, text="Restore version", command=self.restore,
                                         state="disabled")
        self.restore_button.grid(row=0, column=2, padx=(8,0))
        self.markdown_button = ttk.Button(history_actions,text="Markdown preview",
                                            command=self.show_markdown)
        self.markdown_button.grid(row=1,column=0,columnspan=3,sticky="w",pady=(4,0))
        if session.provenance not in {"local-file:md","local-file:markdown"}:
            self.markdown_button.configure(state="disabled")
        self.ancestors = []
        self.preview = self._text_area(root, 7)
        self._show_preview("Review changes before saving. Original versions are preserved.")
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.text.bind("<KeyRelease>",self.update_position,add="+")
        self.text.bind("<ButtonRelease-1>",self.update_position,add="+")
        self._configure_annotations()
        self.text.edit_modified(False)
        self.text.bind("<<Modified>>",self._document_modified,add="+")
        self.find_query.trace_add("write",lambda *args:self.clear_find())
        self.update_view()
        self.update_highlight()
        self.update_statistics()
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
        horizontal = ttk.Scrollbar(frame,orient="horizontal",command=text.xview)
        text.configure(xscrollcommand=horizontal.set)
        horizontal.grid(row=1,column=0,sticky="ew")
        return text

    def update_view(self):
        for widget in (self.text,self.preview):
            widget.configure(wrap="word" if self.wrap.get() else "none",
                             font="TkFixedFont" if self.monospace.get() else "TkDefaultFont")
        self.gutter.show(self.line_numbers.get())
        self.update_position()

    def go_to_line(self):
        value = self.line_query.get()
        last = int(self.text.index("end-1c").split(".")[0])
        if not value.isascii() or not value.isdecimal() or len(value)>8 or not 1<=int(value)<=last:
            self.find_status.set(f"Enter a line from 1 to {last}")
            return
        self.text.mark_set("insert",f"{int(value)}.0")
        self.text.see("insert")
        self.text.focus_set()
        self.update_position()
        self.find_status.set(f"Moved to line {int(value)}")

    def show_markdown(self):
        import tkinter as tk
        from tkinter import font,ttk
        if self.session.provenance not in {"local-file:md","local-file:markdown"}:
            return
        try:
            blocks = markdown_blocks(self.body())
        except HistoryError as exc:
            self.status.set(str(exc))
            return
        dialog = tk.Toplevel(self.root)
        dialog.title("Markdown preview · passive block layout")
        dialog.transient(self.root)
        dialog.minsize(480,320)
        dialog.columnconfigure(0,weight=1)
        dialog.rowconfigure(1,weight=1)
        ttk.Label(dialog,text="Draft snapshot · links, images and HTML remain literal",
                  wraplength=440).grid(row=0,column=0,sticky="w",padx=12,pady=8)
        preview = self._text_area(dialog,1)
        base = font.nametofont("TkDefaultFont").actual()
        fonts = []
        for level in range(1,7):
            style = font.Font(root=dialog, family=base["family"],
                              size=abs(base["size"])+max(0,7-level),weight="bold")
            fonts.append(style)
            preview.tag_configure("heading"+str(level),font=style,spacing1=6,spacing3=4)
        preview.tag_configure("code",font="TkFixedFont",lmargin1=12,lmargin2=12)
        preview.tag_configure("code_label",font="TkFixedFont",underline=True)
        preview.tag_configure("quote",lmargin1=16,lmargin2=16)
        preview.tag_configure("list",lmargin1=12,lmargin2=24)
        for index,(kind,line) in enumerate(blocks):
            preview.insert("end",line+("\n" if index+1<len(blocks) else ""),kind)
        preview.configure(state="disabled")
        # Hold named fonts for the dialog lifetime.
        dialog.preview_fonts = fonts
        dialog.preview_text = preview
        # The workspace editor may already own a modal grab. Restore it
        # when this nested passive preview closes.
        previous = dialog.grab_current()
        def close_preview():
            dialog.destroy()
            if previous is not None and previous.winfo_exists():
                previous.grab_set()
        dialog.protocol("WM_DELETE_WINDOW",close_preview)
        ttk.Button(dialog,text="Close",command=close_preview).grid(row=2,column=0,pady=8)
        dialog.grab_set()
        return dialog

    def update_position(self,event=None):
        line,column = self.text.index("insert").split(".")
        self.position.set(f"Line {line} · Column {int(column)+1}")

    def update_statistics(self):
        body = self.body()
        state = ("Read-only" if not self.session.editable else
                 "Saved" if body == self.session.body else "Unsaved")
        try:
            counts = document_statistics(body)
        except HistoryError as exc:
            self.statistics.set(f"{state} · {exc}")
            return
        summary = (f"{state} · {counts['words']} words · {counts['characters']} code points"
                   f" · {counts['lines']} lines · {counts['bytes']}/{counts['limit']} UTF-8 bytes")
        if not counts["valid_text"]:
            summary += " · Invalid source text"
        self.statistics.set(summary)

    def _configure_annotations(self):
        red,green,blue = self.text.winfo_rgb(self.text.cget("background"))
        dark = (red*299+green*587+blue*114)/1000 < 32768
        colors = (("#c6a4ff","#a6e3a1","#b8c4d4","#ffcc99") if dark else
                  ("#663399","#17602b","#525f68","#884400"))
        for name,color in zip(("keyword","string","comment","number"),colors):
            self.text.tag_configure("syntax_"+name,foreground=color)
        self.text.tag_configure("find_match",underline=True)
        self.text.tag_configure("find_current",background=self.text.cget("selectbackground"),
                                foreground=self.text.cget("selectforeground"))
        self.text.tag_raise("find_current")
        self.text.tag_raise("sel")

    def _span_indices(self, start, end):
        # Tk's '+ N chars' advances Unicode code points even on Tcl 8.6.
        return (self.text.index(f"1.0 + {start} chars"),
                self.text.index(f"1.0 + {end} chars"))

    def clear_find(self):
        self.find_state = None
        for name in ("find_match","find_current"):
            self.text.tag_remove(name,"1.0","end")
        self.find_status.set("")

    def find(self, direction):
        body,query,case = self.body(),self.find_query.get(),self.find_case.get()
        try:
            spans,truncated = find_spans(body,query,match_case=case)
        except HistoryError as exc:
            self.clear_find()
            self.find_status.set(str(exc))
            return
        previous = self.find_state
        self.clear_find()
        if not spans:
            self.find_status.set("No matches")
            return
        key = (body,query,case)
        index = ((previous[1]+direction)%len(spans) if previous and previous[0]==key
                 else 0 if direction>0 else len(spans)-1)
        for start,end in spans:
            first,last = self._span_indices(start,end)
            if self.text.get(first,last)==body[start:end]:
                self.text.tag_add("find_match",first,last)
        first,last = self._span_indices(*spans[index])
        if self.text.get(first,last)!=body[spans[index][0]:spans[index][1]]:
            self.clear_find()
            self.find_status.set("Match cannot be represented exactly")
            return
        self.text.tag_add("find_current",first,last)
        self.text.see(first)
        self.find_state = (key,index)
        self.find_status.set(f"Match {index+1} of {len(spans)}"+(" (more matches)" if truncated else ""))

    def replace_all(self):
        from tkinter import messagebox
        if not self.session.editable:
            return
        def selection():
            return (self.body(), self.find_query.get(), self.replace_query.get(),
                    self.find_case.get(), self.session.source, self.session.revision)
        snapshot = selection()
        try:
            proposed, count = replace_literal(snapshot[0], snapshot[1], snapshot[2],
                                              match_case=snapshot[3])
        except HistoryError as exc:
            self.find_status.set(str(exc))
            return
        if not count or proposed == snapshot[0]:
            self.find_status.set("No replacements to make")
            return
        if not messagebox.askyesno("Replace all in draft?",
                f"Replace {count} literal matches in the unsaved draft? Review before saving.",
                parent=self.root):
            return
        if selection() != snapshot:
            self.find_status.set("Draft or search changed; review replacement again")
            return
        self.text.edit_separator()
        self.text.replace("1.0", "end-1c", proposed)
        self.text.edit_separator()
        self._clear_history()
        self.session.plan = self.session.proposed = None
        self.save_button.configure(state="disabled")
        self._document_modified()
        self._show_preview("Review changes before saving. Previous versions remain available.")
        self.status.set(f"Replaced {count} matches in draft only. Undo or review changes.")

    def update_highlight(self):
        for kind in ("keyword","string","comment","number"):
            self.text.tag_remove("syntax_"+kind,"1.0","end")
        if self.session.provenance not in HIGHLIGHT_FORMATS or not self.highlight.get():
            return
        body = self.body()
        for kind,start,end in syntax_spans(body,self.session.provenance):
            first,last = self._span_indices(start,end)
            if self.text.get(first,last)==body[start:end]:
                self.text.tag_add("syntax_"+kind,first,last)

    def _document_modified(self,event=None):
        if self.text.edit_modified():
            self.text.edit_modified(False)
            self.clear_find()
            if self.session.plan is not None and self.body() != self.session.proposed:
                self.session.plan = self.session.proposed = None
                self.save_button.configure(state="disabled")
                self._show_preview("Draft changed. Review changes before saving.")
                self.status.set("Review invalidated by draft changes.")
            self.update_highlight()
            self.update_position()
            self.update_statistics()
            self.gutter.schedule()

    def body(self):
        return self.text.get("1.0", "end-1c")

    def _show_preview(self, body):
        self.preview.configure(state="normal")
        self.preview.delete("1.0", "end")
        self.preview.insert("1.0", body)
        self.preview.configure(state="disabled")

    def _clear_history(self):
        self.session.history_review = None
        self.ancestors = []
        self.versions.configure(values=())
        self.versions.set("")
        self.restore_button.configure(state="disabled")

    def load_history(self):
        self._clear_history()
        self.save_button.configure(state="disabled")
        self.session.plan = self.session.proposed = None
        try:
            result = self.session.history()
            self.ancestors = result["versions"][1:]
            self.versions.configure(values=[
                f"Earlier version {i+1} · {v['bytes']} bytes · {v['sha256'][:8]}"
                for i,v in enumerate(self.ancestors)])
            self.status.set("Select a retained ancestor." if self.ancestors else "No retained ancestors.")
            self._show_preview("History is complete." if result["complete"] else
                               "History is incomplete: an earlier version was removed.")
        except (AccountError, HistoryError) as exc:
            self.status.set(str(exc))
            self._show_preview("History unavailable. Your draft is preserved.")

    def preview_version(self, event=None):
        self.restore_button.configure(state="disabled")
        self.session.history_review = None
        index = self.versions.current()
        if not 0 <= index < len(self.ancestors):
            return
        try:
            body = self.session.preview_ancestor(self.ancestors[index]["id"])
            self._show_preview(body)
            if self.preview.get("1.0", "end-1c") != body:
                self.session.history_review = None
                raise HistoryError("Version cannot be represented exactly by this editor")
            self.status.set("Earlier version preview. Restore creates a new version.")
            if self.session.editable:
                self.restore_button.configure(state="normal")
        except (AccountError, HistoryError) as exc:
            self.status.set(str(exc))
            self._show_preview("Version unavailable. Your draft is preserved.")

    def restore(self):
        from tkinter import messagebox
        if self.body() != self.session.body:
            self.status.set("Save or discard your draft before restoring.")
            return
        if not messagebox.askyesno("Restore version?", "Create a new version from the previewed text?",
                                   parent=self.root):
            return
        try:
            self.session.restore(self.body(), confirmed=True)
            self.text.delete("1.0", "end")
            self.text.insert("1.0", self.session.body)
            self.text.edit_reset()
            self.update_position()
            self._clear_history()
            self.save_button.configure(state="disabled")
            self._show_preview("Restored as a new version. Previous versions remain available.")
            self.status.set("Restored at project revision "+str(self.session.revision))
            self.update_statistics()
        except (AccountError, HistoryError) as exc:
            self._clear_history()
            self.status.set(str(exc))
            self._show_preview("Restore refused. Your draft is preserved.")

    def review(self):
        # Process pending widget edits before creating the exact review.
        self._document_modified()
        self._clear_history()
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
            self._clear_history()
            self.text.edit_reset()
            self._show_preview("Saved as a new version. Previous versions remain available.")
            self.status.set("Saved new version at project revision "+str(self.session.revision))
            self.update_statistics()
        except (AccountError, HistoryError) as exc:
            self.status.set(str(exc))
            self._show_preview("Save refused. Your draft is preserved; review again.")

    def export_file(self, *, original=False):
        from tkinter import filedialog
        try:
            if self.versions.current() >= 0 and self.session.history_review is None:
                raise HistoryError("Preview the selected ancestor successfully before exporting")
            selected = (self.session.source, self.session.revision, self.session.history_review)
            envelope = self.session.export_snapshot(self.body(), original=original)
            version_label = "previewed ancestor" if self.session.history_review else "current saved version"
            path = filedialog.asksaveasfilename(
                parent=self.root, title=f"Export {version_label} (new file only)",
                initialfile=envelope["suggested_filename"],
                defaultextension=Path(envelope["suggested_filename"]).suffix,
                confirmoverwrite=False)
            if not path:
                return
            if selected != (self.session.source, self.session.revision, self.session.history_review):
                raise HistoryError("Document selection changed; review export again")
            if self.session.export_snapshot(self.body(), original=original) != envelope:
                raise HistoryError("Document changed; review export again")
            write_export(path, envelope)
            self.status.set("Exported a new private file. No file was opened.")
        except (AccountError, HistoryError, OSError, ValueError) as exc:
            self.status.set(str(exc) if isinstance(exc,(AccountError,HistoryError))
                            else "Export failed; inspect destination before retrying")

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
