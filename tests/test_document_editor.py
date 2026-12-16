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
