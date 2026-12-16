import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.document_sources import DocumentSources, MAX_DOCUMENT_BYTES
from goreecloud_ai.document_workspace import WorkspaceSession, DocumentWorkspace, read_selected_file
from goreecloud_ai.history import HistoryError
from goreecloud_ai.projects import ProjectStore


@pytest.fixture
def workspace(tmp_path):
    accounts = AccountStore(tmp_path/"profiles")
    accounts.add(Account("alpha","Alpha","http://127.0.0.1:8080","fixture"))
    project = ProjectStore(accounts).create("alpha","Notes")
    return WorkspaceSession(accounts,"alpha",project)


def test_reviewed_import_uses_snapshot(workspace,tmp_path):
    path = tmp_path/"note.md"
    path.write_bytes(b"\xef\xbb\xbfhello\r\n")
    result = workspace.prepare_import(path,retain_original=True)
    assert result["body"] == "hello\r\n"
    assert workspace.sources == []
    path.write_bytes(b"changed")
    with pytest.raises(HistoryError):
        workspace.commit_import()
    identifier = workspace.commit_import(confirmed=True)
    assert workspace.open(identifier).body == "hello\r\n"
    assert workspace.documents.original_status("alpha",workspace.project,1,identifier)["original"]["bytes"] == 10
    assert workspace.pending is None


def test_stale_import_and_open(workspace,tmp_path):
    path = tmp_path/"note.txt"
    path.write_text("hello")
    workspace.prepare_import(path)
    ProjectStore(workspace.accounts).rename("alpha",workspace.project,0,"Changed")
    with pytest.raises(HistoryError):
        workspace.commit_import(confirmed=True)
    workspace.refresh()
    assert workspace.sources == []
    workspace.prepare_import(path)
    identifier = workspace.commit_import(confirmed=True)
    ProjectStore(workspace.accounts).rename("alpha",workspace.project,2,"Again")
    with pytest.raises(HistoryError):
        workspace.open(identifier)
    workspace.refresh()
    assert workspace.open(identifier).body == "hello"


def test_selected_file_rejects_nonregular_and_oversize(tmp_path):
    path = tmp_path/"note.txt"
    path.write_bytes(b"a"*(MAX_DOCUMENT_BYTES+1))
    with pytest.raises(HistoryError):
        read_selected_file(path)
    path.write_text("hello")
    link = tmp_path/"link.txt"
    link.symlink_to(path)
    with pytest.raises(HistoryError):
        read_selected_file(link)
    directory = tmp_path/"dir.txt"
    directory.mkdir()
    with pytest.raises(HistoryError):
        read_selected_file(directory)


def test_workspace_scope(workspace):
    other = ProjectStore(workspace.accounts).create("alpha","Other")
    source = DocumentSources(workspace.accounts).import_document("alpha",other,0,filename="note.txt",raw=b"Other")
    with pytest.raises(HistoryError):
        workspace.open(source)


def test_widget_browser_open_close(workspace,tmp_path):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        path = tmp_path/"note.txt"
        path.write_text("hello")
        workspace.prepare_import(path)
        source = workspace.commit_import(confirmed=True)
        view = DocumentWorkspace(root,workspace)
        view.tree.selection_set(source)
        view.open_button.invoke()
        assert view.editor.body() == "hello"
        view.editor.text.insert("end-1c"," world")
        view.editor.review_button.invoke()
        view.editor.save_button.invoke()
        view.editor.close()
        assert view.editor is None
        assert len(view.tree.get_children()) == 2
    finally:
        root.destroy()


def test_widget_reviewed_import_cancel_and_confirm(workspace,tmp_path,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        path = tmp_path/"sample.txt"
        path.write_bytes(b"original\r\n")
        view = DocumentWorkspace(root,workspace)
        monkeypatch.setattr("tkinter.filedialog.askopenfilename",lambda **kw:"")
        view.retain.set(True)
        view.import_button.invoke()
        assert workspace.pending is None and not view.retain.get()
        monkeypatch.setattr("tkinter.filedialog.askopenfilename",lambda **kw:str(path))
        def button(parent, label):
            for child in parent.winfo_children():
                if child.winfo_class() == "TButton" and child.cget("text") == label:
                    return child
                found = button(child,label)
                if found is not None:
                    return found
            return None
        view.import_button.invoke()
        assert workspace.pending is not None and not workspace.sources
        button(root,"Cancel").invoke()
        assert workspace.pending is None and not workspace.sources
        view.retain.set(True)
        view.import_button.invoke()
        path.write_bytes(b"changed")
        button(root,"Import reviewed file").invoke()
        assert len(workspace.sources) == 1
        source = view.tree.selection()[0]
        assert workspace.open(source).body == "original\r\n"
        assert workspace.documents.original_status("alpha",workspace.project,1,source)["original"]["bytes"] == 10
        assert not view.retain.get()
    finally:
        root.destroy()


def test_workspace_search_scope_and_stale(workspace):
    d = workspace.documents
    a,p = workspace.account,workspace.project
    first = d.import_document(a,p,0,filename="Notes.md",raw="Straße plan".encode())
    second = d.import_document(a,p,1,filename="Code.py",raw=b"print('plan')")
    other = ProjectStore(workspace.accounts).create(a,"Other")
    d.import_document(a,other,0,filename="Other.txt",raw=b"plan")
    workspace.refresh()
    assert [s["id"] for s in workspace.search("STRASSE")["sources"]] == [first]
    assert {s["id"] for s in workspace.search("plan")["sources"]} == {first,second}
    assert [s["id"] for s in workspace.search("",provenance="local-file:py")["sources"]] == [second]
    with pytest.raises(HistoryError):
        workspace.search("plan",provenance="invalid")
    ProjectStore(workspace.accounts).rename(a,p,2,"Changed")
    with pytest.raises(HistoryError):
        workspace.search("plan")


def test_widget_search_filter_clear(workspace):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        d = workspace.documents
        a,p = workspace.account,workspace.project
        first = d.import_document(a,p,0,filename="Notes.md",raw=b"hello")
        second = d.import_document(a,p,1,filename="Code.py",raw=b"hello world")
        workspace.refresh()
        view = DocumentWorkspace(root,workspace)
        view.query.set("world")
        view.search_button.invoke()
        assert view.tree.get_children() == (second,)
        view.clear_button.invoke()
        view.types.current(view.type_options.index("local-file:md")+1)
        view.populate()
        assert view.tree.get_children() == (first,)
        view.clear_button.invoke()
        assert set(view.tree.get_children()) == {first,second}
        ProjectStore(workspace.accounts).rename(a,p,2,"Changed")
        view.query.set("hello")
        view.search_button.invoke()
        assert not view.tree.get_children()
        assert "changed" in view.status.get().lower()
    finally:
        root.destroy()


def test_workspace_filter_before_result_limit(workspace):
    a,p,d = workspace.account,workspace.project,workspace.documents
    for i in range(16):
        d.import_document(a,p,i,filename=f"a{i:02}.txt",raw=b"shared")
    last = d.import_document(a,p,16,filename="z.py",raw=b"shared")
    workspace.refresh()
    assert workspace.search("shared")["truncated"]
    result = workspace.search("shared",provenance="local-file:py")
    assert not result["truncated"]
    assert [item["id"] for item in result["sources"]] == [last]


def test_widget_sort_numeric_filter_and_selection(workspace):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        a,p,d = workspace.account,workspace.project,workspace.documents
        z = d.import_document(a,p,0,filename="Zebra.txt",raw=b"x"*2)
        b = d.import_document(a,p,1,filename="beta.py",raw=b"x"*10)
        c = d.import_document(a,p,2,filename="Alpha.md",raw=b"x"*100)
        workspace.refresh()
        view = DocumentWorkspace(root,workspace)
        assert view.tree.get_children() == (c,b,z)
        view.tree.selection_set(b)
        view.sort_by("bytes")
        assert view.tree.get_children() == (z,b,c)
        assert view.tree.heading("bytes","text") == "Text bytes ↑"
        view.sort_by("bytes")
        assert view.tree.get_children() == (c,b,z)
        assert view.tree.heading("bytes","text") == "Text bytes ↓"
        assert view.tree.selection() == (b,)
        view.refresh()
        assert view.tree.get_children() == (c,b,z)
        assert view.tree.selection() == (b,)
        view.types.current(view.type_options.index("local-file:py")+1)
        view.populate()
        assert view.tree.get_children() == (b,)
        assert view.tree.selection() == (b,)
        view.types.current(view.type_options.index("local-file:md")+1)
        view.populate()
        assert view.tree.get_children() == (c,)
        assert not view.tree.selection()
        view.clear_search()
        view.sort_by("format")
        assert view.tree.get_children() == (c,b,z)
        assert not view.tree.selection()
        view.tree.selection_set(z)
        view.open_selected()
        assert view.editor.session.source == z
        assert view.editor.body() == "xx"
        view.editor.close()
        assert view.tree.selection() == (z,)
    finally:
        root.destroy()


def test_widget_sort_does_not_expand_truncated_results(workspace):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        a,p,d = workspace.account,workspace.project,workspace.documents
        for i in range(17):
            d.import_document(a,p,i,filename=f"a{i:02}.txt",raw=b"shared")
        workspace.refresh()
        view = DocumentWorkspace(root,workspace)
        view.query.set("shared")
        view.populate()
        before = set(view.tree.get_children())
        assert len(before) == 16 and "truncated" in view.status.get()
        view.sort_by("bytes")
        assert set(view.tree.get_children()) == before
        assert view.tree.get_children() == tuple(sorted(before))
        view.sort_by("bytes")
        assert view.tree.get_children() == tuple(sorted(before,reverse=True))
        assert "truncated" in view.status.get()
        assert workspace.revision == 17
    finally:
        root.destroy()


def test_authored_document_version_export_and_scope(workspace):
    a,p,d = workspace.account,workspace.project,workspace.documents
    body = "\ufeffCafé\r\n# Heading 😀"
    with pytest.raises(HistoryError):
        workspace.create_document("draft.md",body,revision=0)
    identifier = workspace.create_document("draft.md",body,revision=0,confirmed=True)
    workspace.refresh()
    session = workspace.open(identifier)
    assert session.editable and session.provenance == "local-authored:md"
    assert session.body == body
    assert session.export_snapshot(body)["body"] == body
    assert d.original_status(a,p,1,identifier)["original"] is None
    session.review(body+"!")
    child = session.save(body+"!")
    assert session.provenance == "local-authored:md"
    assert d.read_source(a,p,identifier)["body"] == body
    assert d.read_source(a,p,child)["body"] == body+"!"
    assert session.preview_ancestor(identifier) == body
    assert session.restore(session.body,confirmed=True)
    assert session.body == body
    other = ProjectStore(workspace.accounts).create(a,"Other")
    with pytest.raises(HistoryError):
        WorkspaceSession(workspace.accounts,a,other).open(identifier)


@pytest.mark.parametrize("filename,body",[
    ("../x.txt","text"),("x\\\\y.md","text"),("x.docx","text"),(" x.md","text"),
    ("x.md"," "),("x.txt","x"*16385),("x.txt","bad\x00text")])
def test_authored_invalid_draft_refused(workspace,filename,body):
    with pytest.raises(HistoryError):
        workspace.create_document(filename,body,revision=0,confirmed=True)
    assert workspace.refresh() == [] and workspace.revision == 0


def test_authored_stale_revision_refused(workspace):
    ProjectStore(workspace.accounts).rename(workspace.account,workspace.project,0,"Changed")
    with pytest.raises(HistoryError):
        workspace.create_document("x.txt","text",revision=0,confirmed=True)
    assert workspace.refresh() == [] and workspace.revision == 1


def test_widget_new_document_confirm_cancel_and_stale(workspace,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        view = DocumentWorkspace(root,workspace)
        view.new_button.invoke()
        view.new_filename.insert(0,"draft.md")
        view.new_text.insert("1.0","# Draft\nCafé")
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
        view.new_save_button.invoke()
        assert view.create_dialog is not None and not workspace.sources
        def change(*args,**kwargs):
            view.new_text.insert("end-1c","!")
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",change)
        view.new_save_button.invoke()
        assert not workspace.sources and view.create_dialog is not None
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        view.new_save_button.invoke()
        assert view.create_dialog is None
        identifier = view.tree.selection()[0]
        assert workspace.open(identifier).body == "# Draft\nCafé!"
        view.open_selected()
        assert view.editor.markdown_button.instate(["!disabled"])
        view.editor.close()
        view.new_button.invoke()
        view.new_filename.insert(0,"other.txt")
        view.new_text.insert("1.0","unsaved")
        ProjectStore(workspace.accounts).rename(workspace.account,workspace.project,1,"Changed")
        view.new_save_button.invoke()
        assert view.create_dialog is not None
        assert view.new_text.get("1.0","end-1c") == "unsaved"
        assert len(workspace.documents.inventory(workspace.account,workspace.project)["sources"]) == 1
    finally:
        root.destroy()


def test_widget_new_document_refresh_preserves_draft(workspace,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        view = DocumentWorkspace(root,workspace)
        view.new_button.invoke()
        view.new_filename.insert(0,"draft.md")
        draft = "# Café\r\n😀"
        view.new_text.insert("1.0",draft)
        a,p = workspace.account,workspace.project
        ProjectStore(workspace.accounts).rename(a,p,0,"Changed")
        prompts = []
        def confirm(title,message,**kwargs):
            prompts.append(message)
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",confirm)
        view.new_save_button.invoke()
        assert view.create_dialog is not None
        assert not workspace.documents.inventory(a,p)["sources"]
        view.new_refresh_button.invoke()
        assert workspace.revision == 1
        assert view.new_filename.get() == "draft.md"
        assert view.new_text.get("1.0","end-1c") == draft
        assert not workspace.documents.inventory(a,p)["sources"]
        view.new_save_button.invoke()
        assert view.create_dialog is None
        assert "revision 1" in prompts[-1]
        identifier = view.tree.selection()[0]
        assert workspace.open(identifier).body == draft
        assert workspace.revision == 2
    finally:
        root.destroy()


def test_widget_new_document_revision_race_requires_new_confirmation(workspace,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        view = DocumentWorkspace(root,workspace)
        view.new_button.invoke()
        view.new_filename.insert(0,"draft.txt")
        view.new_text.insert("1.0","exact text")
        a,p = workspace.account,workspace.project
        def race(*args,**kwargs):
            ProjectStore(workspace.accounts).rename(a,p,0,"Changed")
            view.new_refresh_button.invoke()
            view.new_save_button.invoke()
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",race)
        view.new_save_button.invoke()
        assert view.create_dialog is not None
        assert view.new_text.get("1.0","end-1c") == "exact text"
        assert not workspace.documents.inventory(a,p)["sources"]
        view.new_refresh_button.invoke()
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        view.new_save_button.invoke()
        assert view.create_dialog is None
        assert len(workspace.sources) == 1
        assert workspace.revision == 2
    finally:
        root.destroy()
