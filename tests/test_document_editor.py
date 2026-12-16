import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.document_editor import DocumentEditor, DocumentSession
from goreecloud_ai.document_sources import DocumentSources
from goreecloud_ai.history import HistoryError
from goreecloud_ai.projects import ProjectStore


@pytest.fixture
def store(tmp_path):
    accounts = AccountStore(tmp_path/"profiles")
    accounts.add(Account("alpha","Alpha","http://127.0.0.1:8080","fixture"))
    project = ProjectStore(accounts).create("alpha","Notes")
    documents = DocumentSources(accounts)
    source = documents.import_document("alpha",project,0,filename="note.md",
                                       raw="Café\r\nold 😀\n".encode())
    return accounts, project, documents, source


def test_reviewed_session_and_stale_save(store):
    accounts, project, documents, source = store
    session = DocumentSession(accounts,"alpha",project,1,source)
    with pytest.raises(HistoryError,match="Review"):
        session.save("New")
    session.review("New")
    with pytest.raises(HistoryError,match="Review"):
        session.save("Different")
    new = session.save("New")
    assert session.source == new and session.revision == 2
    assert documents.read_source("alpha",project,source)["body"] == "Café\r\nold 😀\n"
    assert documents.read_source("alpha",project,new)["body"] == "New"
    session.review("Another")
    ProjectStore(accounts).rename("alpha",project,2,"Renamed")
    with pytest.raises(HistoryError):
        session.save("Another")
    assert session.proposed == "Another"
    assert len(documents.inventory("alpha",project)["sources"]) == 2


def test_read_only_and_stale_open(store):
    accounts, project, documents, source = store
    with pytest.raises(HistoryError):
        DocumentSession(accounts,"alpha",project,0,source)
    manual = documents.add("alpha",project,1,title="Extracted",provenance="local-file:docx-text",body="<b>text</b>")
    session = DocumentSession(accounts,"alpha",project,2,manual)
    assert not session.editable
    with pytest.raises(HistoryError,match="read-only"):
        session.review("changed")


@pytest.fixture
def root():
    tk = pytest.importorskip("tkinter")
    try:
        window = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display available")
    window.withdraw()
    yield window
    try:
        window.destroy()
    except tk.TclError:
        pass


def test_widget_review_save_and_modified_draft(store,root):
    accounts, project, documents, source = store
    session = DocumentSession(accounts,"alpha",project,1,source)
    editor = DocumentEditor(root,session)
    assert editor.body() == session.body
    editor.text.delete("1.0","end")
    editor.text.insert("1.0","<script>literal</script>\n新")
    editor.review_button.invoke()
    assert "Proposed text:" in editor.preview.get("1.0","end-1c")
    editor.text.insert("end-1c","!")
    editor.save_button.invoke()
    assert "Review" in editor.status.get()
    assert documents.inventory("alpha",project)["revision"] == 1
    editor.review_button.invoke()
    editor.save_button.invoke()
    assert session.revision == 2
    assert documents.read_source("alpha",project,session.source)["body"] == "<script>literal</script>\n新!"
    assert editor.body() == session.body


def test_widget_readonly(store,root):
    accounts, project, documents, _ = store
    source = documents.add("alpha",project,1,title="Extracted",provenance="local-file:docx-text",body="<b>literal</b>")
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,source))
    assert editor.body() == "<b>literal</b>"
    assert str(editor.text.cget("state")) == "disabled"
    assert str(editor.review_button.cget("state")) == "disabled"
    assert str(editor.save_button.cget("state")) == "disabled"


def test_session_restore_requires_review_clean_draft_and_confirmation(store):
    accounts, project, documents, source = store
    child = documents.revise_text("alpha",project,1,source,body="Latest")
    session = DocumentSession(accounts,"alpha",project,2,child)
    assert [v["id"] for v in session.history()["versions"]] == [child,source]
    with pytest.raises(HistoryError):
        session.restore("Latest",confirmed=True)
    assert session.preview_ancestor(source) == "Café\r\nold 😀\n"
    with pytest.raises(HistoryError):
        session.restore("Latest")
    with pytest.raises(HistoryError):
        session.restore("Unsaved",confirmed=True)
    restored = session.restore("Latest",confirmed=True)
    assert session.body == "Café\r\nold 😀\n"
    assert session.revision == 3
    assert documents.read_source("alpha",project,child)["body"] == "Latest"
    assert documents.lineage("alpha",project,restored)["parent"]["id"] == child


def test_session_restore_stale_and_invalid_selection(store):
    accounts, project, documents, source = store
    child = documents.revise_text("alpha",project,1,source,body="Latest")
    session = DocumentSession(accounts,"alpha",project,2,child)
    with pytest.raises(HistoryError):
        session.preview_ancestor(child)
    session.preview_ancestor(source)
    session.review("Draft")
    with pytest.raises(HistoryError):
        session.restore("Latest",confirmed=True)
    session.preview_ancestor(source)
    with pytest.raises(HistoryError,match="Review"):
        session.save("Draft")
    ProjectStore(accounts).rename("alpha",project,2,"Changed")
    with pytest.raises(HistoryError):
        session.restore("Latest",confirmed=True)
    assert session.source == child
    assert len(documents.inventory("alpha",project)["sources"]) == 2


def test_widget_history_restore_and_draft_preservation(store,root,monkeypatch):
    accounts, project, documents, source = store
    child = documents.revise_text("alpha",project,1,source,body="Latest")
    session = DocumentSession(accounts,"alpha",project,2,child)
    editor = DocumentEditor(root,session)
    editor.history_button.invoke()
    assert len(editor.ancestors) == 1
    editor.versions.current(0)
    editor.preview_version()
    assert editor.preview.get("1.0","end-1c") == "Café\r\nold 😀\n"
    editor.text.insert("end-1c"," draft")
    editor.restore_button.invoke()
    assert editor.body() == "Latest draft"
    assert session.revision == 2
    editor.text.delete("1.0","end")
    editor.text.insert("1.0","Latest")
    monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
    editor.restore_button.invoke()
    assert session.revision == 2
    monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
    editor.restore_button.invoke()
    assert editor.body() == session.body == "Café\r\nold 😀\n"
    assert session.revision == 3
    assert str(editor.restore_button.cget("state")) == "disabled"


def test_widget_incomplete_history(store,root):
    accounts, project, documents, source = store
    child = documents.revise_text("alpha",project,1,source,body="Latest")
    documents.remove("alpha",project,2,source)
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,3,child))
    editor.history_button.invoke()
    assert editor.ancestors == []
    assert "incomplete" in editor.preview.get("1.0","end-1c")
    assert str(editor.restore_button.cget("state")) == "disabled"


def test_export_selected_ancestor_and_original(store,tmp_path):
    from goreecloud_ai.document_editor import write_export
    accounts, project, documents, _ = store
    raw = b"\xef\xbb\xbfOriginal\r\n"
    source = documents.import_document("alpha",project,1,filename="note.txt",raw=raw,retain_original=True)
    child = documents.revise_text("alpha",project,2,source,body="Latest")
    session = DocumentSession(accounts,"alpha",project,3,child)
    with pytest.raises(HistoryError):
        session.export_snapshot("Unsaved")
    with pytest.raises(HistoryError):
        session.export_snapshot("Latest",original=True)
    session.preview_ancestor(source)
    text = session.export_snapshot("Latest")
    original = session.export_snapshot("Latest",original=True)
    write_export(tmp_path/"text.txt",text)
    write_export(tmp_path/"original.txt",original)
    assert (tmp_path/"text.txt").read_bytes() == b"Original\r\n"
    assert (tmp_path/"original.txt").read_bytes() == raw
    assert (tmp_path/"original.txt").stat().st_mode & 0o777 == 0o600
    assert documents.inventory("alpha",project)["revision"] == 3


def test_export_never_overwrites_and_rejects_corruption(store,tmp_path):
    from goreecloud_ai.document_editor import write_export
    accounts, project, documents, source = store
    session = DocumentSession(accounts,"alpha",project,1,source)
    envelope = session.export_snapshot(session.body)
    existing = tmp_path/"existing.txt"
    existing.write_bytes(b"preserve")
    link = tmp_path/"link.txt"
    link.symlink_to(existing)
    for path in (existing,link):
        with pytest.raises(HistoryError,match="exists"):
            write_export(path,envelope)
    assert existing.read_bytes() == b"preserve"
    assert link.is_symlink()
    with pytest.raises(HistoryError,match="integrity"):
        write_export(tmp_path/"bad.txt",{**envelope,"body":"changed"})
    assert not (tmp_path/"bad.txt").exists()
    assert not list(tmp_path.glob(".gcai-export-*"))


def test_widget_export_dialog_cancel_and_stale(store,root,tmp_path,monkeypatch):
    accounts, project, documents, source = store
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,1,source))
    monkeypatch.setattr("tkinter.filedialog.asksaveasfilename",lambda **kw:"")
    editor.export_text_button.invoke()
    assert not (tmp_path/"out.md").exists()
    monkeypatch.setattr("tkinter.filedialog.asksaveasfilename",lambda **kw:str(tmp_path/"out.md"))
    editor.export_text_button.invoke()
    assert (tmp_path/"out.md").read_bytes() == editor.session.body.encode("utf-8")
    def stale(**kw):
        ProjectStore(accounts).rename("alpha",project,1,"Changed")
        return str(tmp_path/"stale.md")
    monkeypatch.setattr("tkinter.filedialog.asksaveasfilename",stale)
    editor.export_text_button.invoke()
    assert not (tmp_path/"stale.md").exists()
    assert "changed" in editor.status.get().lower()


def test_widget_export_refuses_unpreviewed_ancestor(store,root,tmp_path,monkeypatch):
    accounts, project, documents, source = store
    child = documents.revise_text("alpha",project,1,source,body="Latest")
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,child))
    editor.history_button.invoke()
    editor.versions.current(0)
    monkeypatch.setattr("tkinter.filedialog.asksaveasfilename",lambda **kw:str(tmp_path/"wrong.txt"))
    editor.export_text_button.invoke()
    assert not (tmp_path/"wrong.txt").exists()
    assert "Preview" in editor.status.get()


def test_widget_view_controls_preserve_exact_text(store,root):
    accounts,project,documents,source = store
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,1,source))
    original = editor.body()
    editor.wrap.set(False)
    editor.monospace.set(True)
    editor.update_view()
    assert str(editor.text.cget("wrap")) == "none"
    assert str(editor.text.cget("font")) == "TkFixedFont"
    editor.text.mark_set("insert","2.0")
    editor.update_position()
    assert editor.position.get() == "Line 2 · Column 1"
    assert editor.body() == original
    assert documents.inventory("alpha",project)["revision"] == 1


def test_widget_find_wrap_and_invalidate(store,root):
    accounts,project,documents,source = store
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,1,source))
    editor.text.delete("1.0","end")
    editor.text.insert("1.0","😀 a.b A.B aXb")
    root.update()
    before = editor.body()
    editor.find_query.set("a.b")
    editor.find_next.invoke()
    assert editor.find_status.get() == "Match 1 of 2"
    assert editor.text.get(*editor.text.tag_ranges("find_current")) == "a.b"
    editor.find_previous.invoke()
    assert editor.text.get(*editor.text.tag_ranges("find_current")) == "A.B"
    assert editor.body() == before
    editor.text.insert("end-1c","!")
    root.update()
    assert not editor.text.tag_ranges("find_current")
    assert editor.find_state is None
    assert documents.inventory("alpha",project)["revision"] == 1


def test_widget_python_annotations_do_not_modify_text(store,root):
    accounts,project,documents,_ = store
    body = 'x = "😀"; if True: # comment\n    n = 12'
    source = documents.import_document("alpha",project,1,filename="code.py",raw=body.encode())
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,source))
    assert editor.body() == body
    ranges = editor.text.tag_ranges("syntax_keyword")
    assert [editor.text.get(a,b) for a,b in zip(ranges[::2],ranges[1::2])] == ["if","True"]
    editor.highlight.set(False)
    editor.update_highlight()
    assert not editor.text.tag_ranges("syntax_keyword")
    assert editor.body() == body
    assert documents.inventory("alpha",project)["revision"] == 2


def test_widget_line_navigation_and_gutter(store,root):
    accounts,project,documents,_ = store
    body = "\n".join(f"Line {i}" for i in range(1,101))
    source = documents.import_document("alpha",project,1,filename="numbered.txt",raw=body.encode())
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,source))
    root.deiconify()
    root.geometry("850x650")
    root.update()
    editor.line_query.set("50")
    editor.goto_button.invoke()
    root.update()
    assert editor.text.index("insert") == "50.0"
    editor.gutter.draw()
    labels = [editor.gutter.canvas.itemcget(i,"text") for i in editor.gutter.canvas.find_all()]
    assert "50" in labels
    editor.line_query.set("101")
    editor.goto_button.invoke()
    assert editor.text.index("insert") == "50.0"
    assert "1 to 100" in editor.find_status.get()
    editor.line_numbers.set(False)
    editor.update_view()
    root.update()
    assert not editor.gutter.canvas.winfo_ismapped()
    assert editor.body() == body
    assert documents.inventory("alpha",project)["revision"] == 2


def test_widget_markdown_preview_is_passive(store,root):
    accounts,project,documents,_ = store
    body = "# Heading\n<img src='https://example.invalid/x'>\n[link](https://example.invalid)"
    source = documents.import_document("alpha",project,1,filename="readme.md",raw=body.encode())
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,source))
    editor.text.insert("end-1c","\nDraft")
    before = editor.body()
    dialog = editor.show_markdown()
    preview = dialog.preview_text
    assert preview.get("1.0","end-1c") == before[2:]
    assert str(preview.cget("state")) == "disabled"
    assert preview.tag_ranges("heading1")
    assert editor.body() == before
    assert editor.session.plan is None
    assert documents.inventory("alpha",project)["revision"] == 2
    dialog.destroy()


def test_widget_wrapped_lines_numbered_once(store,root):
    accounts,project,documents,_ = store
    body = "word "*100+"\nsecond\nthird"
    source = documents.import_document("alpha",project,1,filename="wrap.txt",raw=body.encode())
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,source))
    root.deiconify()
    root.geometry("680x850")
    root.update()
    editor.gutter.draw()
    labels = [editor.gutter.canvas.itemcget(i,"text") for i in editor.gutter.canvas.find_all()]
    assert labels.count("1") == 1
    assert "2" in labels
    assert editor.text.dlineinfo("2.0")[1] > editor.text.dlineinfo("1.0")[1]
    editor.line_query.set("2")
    editor.goto_button.invoke()
    root.update()
    assert editor.text.index("insert") == "2.0"
    assert editor.body() == body


def test_markdown_close_restores_modal_editor_and_review(store,root):
    import tkinter as tk
    accounts,project,documents,source = store
    root.deiconify()
    window = tk.Toplevel(root)
    editor = DocumentEditor(window,DocumentSession(accounts,"alpha",project,1,source))
    window.grab_set()
    editor.text.insert("end-1c","Draft")
    editor.review_button.invoke()
    plan = editor.session.plan
    assert plan is not None
    dialog = editor.show_markdown()
    assert dialog.grab_current() == dialog
    close = next(child for child in dialog.winfo_children()
                 if child.winfo_class()=="TButton" and child.cget("text")=="Close")
    close.invoke()
    assert window.grab_current() == window
    assert editor.session.plan == plan
    assert editor.session.proposed == editor.body()
    window.destroy()


@pytest.mark.parametrize("filename,body,expected",[
    ("data.json",'{"😀":true}',["true"]),
    ("page.html",'<p title="😀">text</p>',["<p",">","</p>"]),
    ("data.xml",'<x a="😀">text</x>',["<x",">","</x>"]),
])
def test_widget_additional_syntax_formats(store,root,filename,body,expected):
    accounts,project,documents,_ = store
    source = documents.import_document("alpha",project,1,filename=filename,raw=body.encode())
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,source))
    ranges = editor.text.tag_ranges("syntax_keyword")
    assert [editor.text.get(a,b) for a,b in zip(ranges[::2],ranges[1::2])] == expected
    editor.highlight.set(False)
    editor.update_highlight()
    assert not editor.text.tag_ranges("syntax_keyword")
    assert editor.body()==body
    assert documents.inventory("alpha",project)["revision"]==2


def test_widget_replace_confirm_review_undo(store,root,monkeypatch):
    accounts, project, documents, source = store
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,1,source))
    original = editor.body()
    editor.find_query.set("old")
    editor.replace_query.set("new")
    monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
    editor.replace_button.invoke()
    assert editor.body() == original
    monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
    editor.replace_button.invoke()
    assert editor.body() == original.replace("old","new")
    assert editor.save_button.instate(["disabled"])
    assert documents.inventory("alpha",project)["revision"] == 1
    editor.text.edit_undo()
    assert editor.body() == original
    editor.text.edit_redo()
    assert editor.body() == original.replace("old","new")
    editor.review_button.invoke()
    editor.save_button.invoke()
    assert documents.inventory("alpha",project)["revision"] == 2
    assert documents.read_source("alpha",project,source)["body"] == original


def test_widget_replace_refuses_changed_confirmation_and_readonly(store,root,monkeypatch):
    accounts, project, documents, source = store
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,1,source))
    original = editor.body()
    editor.find_query.set("old")
    editor.replace_query.set("new")
    def changed(*a,**kw):
        editor.replace_query.set("different")
        return True
    monkeypatch.setattr("tkinter.messagebox.askyesno",changed)
    editor.replace_button.invoke()
    assert editor.body() == original
    assert "changed" in editor.find_status.get()
    manual = documents.add("alpha",project,1,title="Extracted",provenance="local-file:docx-text",body="old")
    import tkinter as tk
    window = tk.Toplevel(root)
    readonly = DocumentEditor(window,DocumentSession(accounts,"alpha",project,2,manual))
    assert readonly.replace_button.instate(["disabled"])
    readonly.find_query.set("old")
    readonly.replace_query.set("new")
    readonly.replace_all()
    assert readonly.body() == "old"
    window.destroy()


def test_widget_typing_invalidates_review_immediately(store,root):
    accounts, project, documents, source = store
    session = DocumentSession(accounts,"alpha",project,1,source)
    editor = DocumentEditor(root,session)
    editor.text.insert("end-1c","first")
    root.update()
    editor.review_button.invoke()
    assert editor.save_button.instate(["!disabled"])
    assert session.plan is not None
    # View-only changes must not invalidate the exact review.
    editor.wrap.set(False)
    editor.update_view()
    root.update()
    assert editor.save_button.instate(["!disabled"])
    editor.text.insert("end-1c","second")
    root.update()
    assert editor.save_button.instate(["disabled"])
    assert session.plan is None and session.proposed is None
    assert "Review" in editor.status.get()
    assert "Proposed text:" not in editor.preview.get("1.0","end-1c")
    # Undo cannot silently reactivate a review that was invalidated.
    editor.text.edit_undo()
    root.update()
    assert editor.save_button.instate(["disabled"])
    assert documents.inventory("alpha",project)["revision"] == 1
    editor.text.insert("end-1c","final")
    editor.review_button.invoke()
    root.update()
    assert editor.save_button.instate(["!disabled"])
    reviewed = editor.body()
    editor.save_button.invoke()
    root.update()
    assert session.revision == 2
    assert documents.read_source("alpha",project,session.source)["body"] == reviewed
    assert documents.read_source("alpha",project,source)["body"] == "Café\r\nold 😀\n"


def test_widget_pending_modification_before_review_is_flushed(store,root):
    accounts, project, documents, source = store
    session = DocumentSession(accounts,"alpha",project,1,source)
    editor = DocumentEditor(root,session)
    editor.text.insert("end-1c","first")
    editor.review_button.invoke()
    editor.text.insert("end-1c","second")
    root.update()
    assert editor.save_button.instate(["disabled"])
    assert session.plan is None
    assert documents.inventory("alpha",project)["revision"] == 1


def test_widget_statistics_follow_draft_save_and_undo(store,root):
    accounts, project, documents, source = store
    session = DocumentSession(accounts,"alpha",project,1,source)
    editor = DocumentEditor(root,session)
    assert editor.statistics.get() == "Saved · 3 words · 12 code points · 3 lines · 16/16384 UTF-8 bytes"
    editor.text.insert("end-1c","é"*8192)
    root.update()
    assert editor.statistics.get() == "Unsaved · Draft exceeds document size limit"
    assert editor.body().endswith("é"*8192)
    editor.text.edit_undo()
    root.update()
    assert editor.statistics.get().startswith("Saved · 3 words")
    editor.text.insert("end-1c","new")
    root.update()
    assert editor.statistics.get().startswith("Unsaved · 4 words")
    editor.review_button.invoke()
    assert editor.save_button.instate(["!disabled"])
    editor.save_button.invoke()
    assert editor.statistics.get().startswith("Saved · 4 words")
    assert session.revision == 2
    assert documents.read_source("alpha",project,source)["body"] == "Café\r\nold 😀\n"


def test_widget_statistics_readonly_and_restore(store,root,monkeypatch):
    accounts, project, documents, source = store
    child = documents.revise_text("alpha",project,1,source,body="Latest")
    editor = DocumentEditor(root,DocumentSession(accounts,"alpha",project,2,child))
    assert editor.statistics.get().startswith("Saved · 1 words")
    editor.history_button.invoke()
    editor.versions.current(0)
    editor.preview_version()
    monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
    editor.restore_button.invoke()
    assert editor.statistics.get().startswith("Saved · 3 words")
    manual = documents.add("alpha",project,3,title="Extracted",provenance="local-file:docx-text",body="one two")
    import tkinter as tk
    window = tk.Toplevel(root)
    readonly = DocumentEditor(window,DocumentSession(accounts,"alpha",project,4,manual))
    assert readonly.statistics.get().startswith("Read-only · 2 words")
    assert readonly.body() == "one two"
    window.destroy()
