import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.conversation_browser import ConversationSession, ConversationBrowser
from goreecloud_ai.history import HistoryError
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.account_cli import main


@pytest.fixture
def data(tmp_path):
    accounts = AccountStore(tmp_path/"profiles")
    for name in ("alpha","beta"):
        accounts.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    chats = ProjectChats(accounts)
    project = chats.create("alpha","Research")
    first = chats.create_chat("alpha",project,0)
    empty = chats.create_chat("alpha",project,1)
    chats.append_chat("alpha",project,2,first,0,"Straße 😀","Answer\r\nexact",
                      requested_model="fixture",model_alias="default")
    chats.append_chat("alpha",project,2,first,1,"Second","Different",
                      requested_model="fixture",model_alias="default")
    return accounts,chats,project,first,empty


def test_snapshot_metadata_and_exact_turn(data):
    accounts,chats,project,first,empty = data
    session = ConversationSession(accounts,"alpha",project)
    assert session.snapshot == {"name":"Research","revision":2,"chats":[
        {"id":empty,"revision":0,"turns":[]},{"id":first,"revision":2,"turns":[1,2]}]}
    assert session.references(empty) == []
    refs = session.search("STRASSE")["matches"]
    assert refs == session.references(first)[:1]
    assert session.read(refs[0]) == {"sequence":1,"user":"Straße 😀","assistant":"Answer\r\nexact"}
    with pytest.raises(HistoryError):
        ConversationSession(accounts,"beta",project)
    other = chats.create("alpha","Other")
    other_chat = chats.create_chat("alpha",other,0)
    with pytest.raises(HistoryError):
        session.references(other_chat)


def test_stale_conversation_and_project(data):
    accounts,chats,project,first,_ = data
    session = ConversationSession(accounts,"alpha",project)
    ref = session.references(first)[0]
    chats.append_chat("alpha",project,2,first,2,"new","turn",
                      requested_model="fixture",model_alias="default")
    with pytest.raises(HistoryError,match="changed"):
        session.read(ref)
    with pytest.raises(HistoryError,match="changed"):
        session.search("Straße")
    session.refresh()
    assert session.read(session.references(first)[0])["user"] == "Straße 😀"
    chats.rename("alpha",project,2,"Changed")
    with pytest.raises(HistoryError,match="changed"):
        session.read(session.references(first)[0])


def test_inconsistent_index_refused(data):
    accounts,chats,project,first,_ = data
    session = ConversationSession(accounts,"alpha",project)
    with chats.history._db() as db:
        db.execute("DELETE FROM project_chat_turns WHERE account=? AND project=? AND chat=? AND seq=1",
                   ("alpha",project,first))
    with pytest.raises(HistoryError,match="inconsistent"):
        session.refresh()
    with pytest.raises(HistoryError,match="Refresh"):
        session.references(first)


def test_widget_search_and_review(data):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,empty = data
        session = ConversationSession(accounts,"alpha",project)
        view = ConversationBrowser(root,session)
        view.chats.selection_set(first)
        root.update()
        assert len(view.turns.get_children()) == 2
        view.query.insert(0,"STRASSE")
        view.search_button.invoke()
        root.update()
        assert len(view.turns.get_children()) == 1
        assert view.user.get("1.0","end-1c") == ""
        view.turns.selection_set(view.turns.get_children()[0])
        view.review_button.invoke()
        root.update()
        assert view.user.get("1.0","end-1c") == "Straße 😀"
        assert view.assistant.get("1.0","end-1c") == "Answer\r\nexact"
        assert view.user.cget("state") == "disabled"
        chats.append_chat("alpha",project,2,first,2,"new","turn",
                          requested_model="fixture",model_alias="default")
        view.review_button.invoke()
        assert view.user.get("1.0","end-1c") == ""
        assert view.assistant.get("1.0","end-1c") == ""
        assert "changed" in view.status.get().lower()
        view.refresh()
        root.update()
        view.chats.selection_set(empty)
        root.update()
        assert not view.turns.get_children()
        assert view.user.get("1.0","end-1c") == ""
    finally:
        root.destroy()


def test_cli_route(data,monkeypatch):
    accounts,_,project,_,_ = data
    called = []
    monkeypatch.setattr("goreecloud_ai.conversation_browser.launch_browser",
                        lambda store,a,p:called.append((store.root,a,p)))
    result = main(["--state-dir",str(accounts.root),"project-chat-browser",
                   "--id","alpha","--project",project])
    assert result == 0
    assert called == [(accounts.root,"alpha",project)]


def test_session_lifecycle_confirmation_scope_and_lineage(data):
    accounts,chats,project,first,_ = data
    session = ConversationSession(accounts,"alpha",project)
    ref = session.references(first)[0]
    with pytest.raises(HistoryError):
        session.create(revision=2)
    with pytest.raises(HistoryError):
        session.fork(ref,revision=2)
    new = session.create(revision=2,confirmed=True)
    assert session.snapshot is None
    session.refresh()
    assert session.references(new) == []
    with pytest.raises(HistoryError):
        session.fork(ref,revision=2,confirmed=True)
    child = session.fork(ref,revision=3,confirmed=True)
    session.refresh()
    assert session.snapshot["revision"] == 4
    assert session.references(child)[0]["sequence"] == 1
    assert session.read(session.references(child)[0]) == session.read(ref)
    assert len(session.references(first)) == 2
    assert chats.chat_lineage("alpha",project,child)["parent"] == {
        "conversation":first,"conversation_revision":2,"through":1}


def test_session_fork_stale_chat_rejected(data):
    accounts,chats,project,first,_ = data
    session = ConversationSession(accounts,"alpha",project)
    ref = session.references(first)[0]
    chats.append_chat("alpha",project,2,first,2,"later","turn",
                      requested_model="fixture",model_alias="default")
    with pytest.raises(HistoryError,match="changed"):
        session.fork(ref,revision=2,confirmed=True)
    assert len(chats.browse_snapshot("alpha",project)["chats"]) == 2


def test_widget_create_and_fork_confirmation(data,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,_ = data
        session = ConversationSession(accounts,"alpha",project)
        view = ConversationBrowser(root,session)
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
        view.new_button.invoke()
        assert len(session.snapshot["chats"]) == 2
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        view.new_button.invoke()
        root.update()
        new = view.chats.selection()[0]
        assert session.references(new) == []
        view.chats.selection_set(first)
        root.update()
        view.turns.selection_set(view.turns.get_children()[0])
        assert view.fork_button.instate(["disabled"])
        view.review_button.invoke()
        root.update()
        assert view.fork_button.instate(["!disabled"])
        view.fork_button.invoke()
        root.update()
        child = view.chats.selection()[0]
        assert child not in (first,new)
        assert len(session.references(child)) == 1
        assert len(session.references(first)) == 2
        assert view.user.get("1.0","end-1c") == ""
        assert view.fork_button.instate(["disabled"])
    finally:
        root.destroy()


def test_widget_branch_selection_change_during_confirm(data,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,_ = data
        session = ConversationSession(accounts,"alpha",project)
        view = ConversationBrowser(root,session)
        view.chats.selection_set(first)
        root.update()
        first_row,second_row = view.turns.get_children()
        view.turns.selection_set(first_row)
        view.review_button.invoke()
        root.update()
        def change(*args,**kwargs):
            view.new_button.invoke()
            view.turns.selection_set(second_row)
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",change)
        view.fork_button.invoke()
        assert len(chats.browse_snapshot("alpha",project)["chats"]) == 2
        assert "changed" in view.status.get().lower()
        assert view.user.get("1.0","end-1c") == ""
    finally:
        root.destroy()


def test_related_metadata_scope_and_stale_revisions(data):
    accounts,chats,project,first,empty = data
    child = chats.fork_chat("alpha",project,2,first,2,1)
    grandchild = chats.fork_chat("alpha",project,3,child,1,1)
    session = ConversationSession(accounts,"alpha",project)
    assert session.related(empty) == []
    assert session.related(first) == [{"relation":"branch","conversation":child,
        "conversation_revision":1,"parent_revision":2,"through":1}]
    refs = session.related(child)
    assert [r["conversation"] for r in refs] == [first,grandchild]
    assert [r["relation"] for r in refs] == ["parent","branch"]
    with pytest.raises(HistoryError):
        chats.related_chats("beta",project,first,4,2)
    other = chats.create("alpha","Other")
    outside = chats.create_chat("alpha",other,0)
    with pytest.raises(HistoryError):
        session.related(outside)
    chats.append_chat("alpha",project,4,child,1,"new","answer",
                      requested_model="fixture",model_alias="default")
    with pytest.raises(HistoryError,match="changed"):
        session.related(first)
    session.refresh()
    assert session.related(first)[0]["conversation_revision"] == 2
    chats.rename("alpha",project,4,"Changed")
    with pytest.raises(HistoryError,match="changed"):
        session.related(first)


def test_widget_related_navigation_clears_preview_and_refuses_stale(data):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,empty = data
        child = chats.fork_chat("alpha",project,2,first,2,1)
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(first)
        root.update()
        view.turns.selection_set(view.turns.get_children()[0])
        view.review_button.invoke()
        root.update()
        assert view.user.get("1.0","end-1c")
        view.related_button.invoke()
        assert view.related_refs[0]["conversation"] == child
        view.open_related_button.invoke()
        root.update()
        assert view.chats.selection() == (child,)
        assert view.user.get("1.0","end-1c") == ""
        view.related_button.invoke()
        assert view.related_refs[0]["conversation"] == first
        chats.append_chat("alpha",project,3,first,2,"new","answer",
                          requested_model="fixture",model_alias="default")
        view.open_related_button.invoke()
        assert view.chats.selection() == (child,)
        assert "changed" in view.status.get().lower()
        view.refresh()
        root.update()
        view.chats.selection_set(child)
        root.update()
        view.related_button.invoke()
        view.open_related_button.invoke()
        root.update()
        assert view.chats.selection() == (first,)
        assert view.user.get("1.0","end-1c") == ""
    finally:
        root.destroy()


def test_saved_provenance_scope_and_staleness(data):
    accounts,chats,project,first,_ = data
    session = ConversationSession(accounts,"alpha",project)
    ref = session.references(first)[0]
    assert session.provenance(ref) == {"requested_model":"fixture","model_alias":"default",
        "project_revision":2,"instructions_included":False,"item_ids":[]}
    with pytest.raises(HistoryError):
        chats.turn_provenance("beta",project,2,first,2,1)
    other = chats.create("alpha","Other")
    with pytest.raises(HistoryError):
        chats.turn_provenance("alpha",other,0,first,2,1)
    chats.append_chat("alpha",project,2,first,2,"New","Answer",requested_model="other",
                      model_alias="default",replayed_turns=(1,2))
    with pytest.raises(HistoryError,match="changed"):
        session.provenance(ref)
    session.refresh()
    assert session.provenance(session.references(first)[-1])["replayed_turns"] == [1,2]
    chats.rename("alpha",project,2,"Changed")
    with pytest.raises(HistoryError,match="changed"):
        session.provenance(session.references(first)[0])


def test_saved_provenance_allowlist_and_invalid_data(data):
    accounts,chats,project,first,_ = data
    import json
    with chats.history._db() as db:
        db.execute("UPDATE project_chat_turns SET provenance=? WHERE account=? AND project=? AND chat=? AND seq=1",
                   (json.dumps({"unexpected":"not displayed"}),"alpha",project,first))
    assert chats.turn_provenance("alpha",project,2,first,2,1)=={}
    with chats.history._db() as db:
        db.execute("UPDATE project_chat_turns SET provenance=? WHERE account=? AND project=? AND chat=? AND seq=1",
                   (json.dumps({"source_refs":[{"id":"x","sha256":"not a digest"}]}),"alpha",project,first))
    with pytest.raises(HistoryError,match="invalid"):
        chats.turn_provenance("alpha",project,2,first,2,1)


def test_widget_saved_provenance_read_only(data):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,_ = data
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(first)
        root.update()
        view.turns.selection_set(view.turns.get_children()[0])
        assert view.provenance_button.instate(["disabled"])
        view.review_button.invoke()
        root.update()
        view.provenance_button.invoke()
        dialog,body = view.provenance_dialog
        assert body.cget("state")=="disabled"
        text=body.get("1.0","end-1c")
        assert 'requested model: "fixture"' in text and "source refs: Not recorded" in text
        assert "Straße" not in text and "Answer" not in text
        next(w for w in dialog.children.values() if w.winfo_class()=="TButton").invoke()
        assert view.provenance_dialog is None and not view.busy
        assert view.user.get("1.0","end-1c")=="Straße 😀"
    finally:
        root.destroy()


def test_project_connection_session_scoped_review_and_changes(data):
    from goreecloud_ai.project_connections import ProjectConnections
    accounts,chats,project,first,_ = data
    store = ProjectConnections(accounts)
    other = chats.create("alpha","Other")
    foreign = store.add("alpha",other,0,label="Other",provider="Fixture",account_label="Other account")
    session = ConversationSession(accounts,"alpha",project)
    initial = session.connection_inventory()
    assert initial == {"revision":2,"connections":[]}
    with pytest.raises(HistoryError):
        session.change_connection(initial,values=("Docs","Fixture","Read only"))
    with pytest.raises(HistoryError):
        session.change_connection(initial,identifier=foreign,confirmed=True)
    with pytest.raises(HistoryError):
        session.change_connection(initial,values=("Docs","https://example.invalid","Read only"),confirmed=True)
    identifier = session.change_connection(initial,values=("Docs","Fixture","Read only"),confirmed=True)
    assert session.snapshot is None
    session.refresh()
    reviewed = session.connection_inventory()
    assert reviewed["connections"] == [{"id":identifier,"label":"Docs","provider":"Fixture",
                "account_label":"Read only","status":"unconnected","execution_available":False}]
    with pytest.raises(HistoryError,match="changed"):
        session.change_connection(initial,identifier=identifier,confirmed=True)
    with pytest.raises(HistoryError):
        session.change_connection(reviewed,values=("Docs","Fixture","Different"),confirmed=True)
    assert session.connection_inventory() == reviewed
    session.change_connection(reviewed,identifier=identifier,confirmed=True)
    session.refresh()
    assert session.connection_inventory()=={"revision":4,"connections":[]}
    assert store.inventory("alpha",other)["connections"][0]["id"]==foreign
    assert chats.read_chat("alpha",project,first)[0]==2


def test_connection_review_refuses_external_revision_change(data):
    accounts,chats,project,_,_ = data
    session = ConversationSession(accounts,"alpha",project)
    initial = session.connection_inventory()
    chats.rename("alpha",project,2,"Changed")
    with pytest.raises(HistoryError,match="changed"):
        session.change_connection(initial,values=("Docs","Fixture","Read only"),confirmed=True)
    assert session.connections.inventory("alpha",project)=={"revision":3,"connections":[]}


def test_widget_project_connection_definition_management(data,monkeypatch):
    from tkinter import messagebox
    from unittest.mock import patch
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,_ = data
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as transport:
            view.connections_button.invoke()
            dialog = view.connection_dialog
            assert view.busy and not dialog.rows.get_children()
            for entry,value in zip(dialog.entries,("Docs","Fixture","Read only")):
                entry.insert(0,value)
            monkeypatch.setattr(messagebox,"askyesno",lambda *a,**k:False)
            dialog.add_button.invoke()
            assert view.session.connection_inventory()["connections"]==[]
            def change(*a,**k):
                dialog.entries[0].delete(0,"end")
                dialog.entries[0].insert(0,"Changed")
                return True
            monkeypatch.setattr(messagebox,"askyesno",change)
            dialog.add_button.invoke()
            assert "changed" in dialog.status.get().lower()
            assert view.session.connection_inventory()["connections"]==[]
            monkeypatch.setattr(messagebox,"askyesno",lambda *a,**k:True)
            dialog.add_button.invoke()
            assert view.connection_dialog is None and not view.busy
            assert view.session.snapshot["revision"]==3
            view.connections_button.invoke()
            dialog = view.connection_dialog
            row = dialog.rows.get_children()[0]
            assert dialog.rows.item(row,"values")==("Changed","Fixture","Read only","Unconnected")
            dialog.rows.selection_set(row)
            dialog.remove_button.invoke()
            assert view.connection_dialog is None and not view.busy
            assert view.session.connection_inventory()=={"revision":4,"connections":[]}
            transport.assert_not_called()
        assert chats.read_chat("alpha",project,first)[0]==2
    finally:
        root.destroy()


def test_project_appearance_review_scope_and_reset(data):
    from goreecloud_ai.projects import DEFAULT_PROJECT_GLYPH, DEFAULT_PROJECT_COLOR
    accounts,chats,project,first,_ = data
    other = chats.create("alpha","Other")
    session = ConversationSession(accounts,"alpha",project)
    defaults = session.project_appearance()
    assert defaults == {"revision":2,"description":"","glyph":DEFAULT_PROJECT_GLYPH,"color":DEFAULT_PROJECT_COLOR}
    with pytest.raises(HistoryError):
        session.change_appearance(defaults,("Research notes","book","#aabbcc"))
    with pytest.raises(HistoryError):
        session.change_appearance(defaults,("Research notes","unknown","#aabbcc"),confirmed=True)
    assert session.change_appearance(defaults,("Research notes","book","#aabbcc"),confirmed=True)
    assert session.snapshot is None
    session.refresh()
    saved = session.project_appearance()
    assert saved == {"revision":3,"description":"Research notes","glyph":"book","color":"#AABBCC"}
    assert chats.appearance("alpha",other)["color"]==DEFAULT_PROJECT_COLOR
    with pytest.raises(HistoryError,match="changed"):
        session.change_appearance(defaults,("","folder","#64748B"),confirmed=True)
    assert session.change_appearance(saved,("Research notes","book","#aabbcc"),confirmed=True) is False
    assert session.project_appearance()==saved
    assert session.change_appearance(saved,("",DEFAULT_PROJECT_GLYPH,DEFAULT_PROJECT_COLOR),confirmed=True)
    session.refresh()
    assert session.project_appearance()==dict(defaults,revision=4)
    assert chats.read_chat("alpha",project,first)[0]==2


def test_project_appearance_stale_review(data):
    accounts,chats,project,_,_ = data
    session = ConversationSession(accounts,"alpha",project)
    reviewed = session.project_appearance()
    chats.rename("alpha",project,2,"Changed")
    with pytest.raises(HistoryError,match="changed"):
        session.change_appearance(reviewed,("Notes","heart","#FFFFFF"),confirmed=True)
    assert chats.appearance("alpha",project)["description"]==""


def test_widget_project_appearance_preview_save_and_reset(data,monkeypatch):
    from tkinter import messagebox
    from goreecloud_ai.project_appearance import draw_badge, PATHS
    from goreecloud_ai.projects import PROJECT_GLYPHS
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,_ = data
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        assert set(PATHS)==set(PROJECT_GLYPHS)
        for glyph in PROJECT_GLYPHS:
            for color,ink in (("#000000","#FFFFFF"),("#FFFFFF","#000000")):
                draw_badge(view.project_badge,glyph,color)
                assert view.project_badge.itemcget("swatch","fill")==color
                assert view.project_badge.find_withtag("glyph")
                assert all(view.project_badge.itemcget(i,"fill")==ink for i in view.project_badge.find_withtag("glyph"))
        view.appearance_button.invoke()
        dialog = view.appearance_dialog
        dialog.description.set("Notes")
        dialog.glyph.set("book")
        dialog.color.set("#aabbcc")
        dialog.preview()
        assert dialog.preview_text.get()=="book · #AABBCC"
        assert dialog.badge.itemcget("swatch","fill")=="#AABBCC"
        assert view.session.project_appearance()["revision"]==2
        monkeypatch.setattr(messagebox,"askyesno",lambda *a,**k:False)
        dialog.save_button.invoke()
        assert view.session.project_appearance()["revision"]==2
        def drift(*a,**k):
            dialog.glyph.set("heart")
            return True
        monkeypatch.setattr(messagebox,"askyesno",drift)
        dialog.save_button.invoke()
        assert "changed" in dialog.status.get().lower()
        assert view.session.project_appearance()["revision"]==2
        monkeypatch.setattr(messagebox,"askyesno",lambda *a,**k:True)
        dialog.save_button.invoke()
        assert view.appearance_dialog is None and not view.busy
        assert view.appearance_label.get()=="heart · #AABBCC · Notes"
        assert view.project_badge.itemcget("swatch","fill")=="#AABBCC"
        view.appearance_button.invoke()
        dialog = view.appearance_dialog
        dialog.reset_button.invoke()
        assert view.session.project_appearance()["glyph"]=="heart"
        dialog.save_button.invoke()
        assert view.appearance_label.get()=="folder · #64748B"
        assert view.session.snapshot["revision"]==4
        assert chats.read_chat("alpha",project,first)[0]==2
    finally:
        root.destroy()


def test_project_browser_theme_independence_and_revision(data):
    from goreecloud_ai.settings import SettingsRegistry
    accounts,chats,project,first,_ = data
    other = chats.create("alpha","Other")
    settings = SettingsRegistry(accounts)
    settings.set_theme("alpha",None,0,"dark")
    settings.set_theme("alpha",project,2,"light")
    session = ConversationSession(accounts,"alpha",project)
    reviewed = session.project_theme()
    assert reviewed == (3,"system")
    with pytest.raises(HistoryError):
        session.change_theme(reviewed,"dark")
    with pytest.raises(HistoryError):
        session.change_theme(reviewed,"invalid",confirmed=True)
    assert session.change_theme(reviewed,"dark",confirmed=True)
    session.refresh()
    assert session.project_theme()==(4,"dark")
    assert settings.theme("alpha",project)=="light"
    assert settings.theme("alpha")=="dark"
    assert ConversationSession(accounts,"alpha",other).project_theme()==(0,"system")
    with pytest.raises(HistoryError):
        session.themes.read_theme("beta",project,4)
    with pytest.raises(HistoryError):
        session.change_theme(reviewed,"light",confirmed=True)
    assert not session.change_theme((4,"dark"),"dark",confirmed=True)
    assert session.change_theme((4,"dark"),"system",confirmed=True)
    session.refresh()
    assert session.project_theme()==(5,"system")
    assert chats.read_chat("alpha",project,first)[0]==2


def test_widget_browser_theme_scoped_preview_save_reset(data,monkeypatch):
    from tkinter import messagebox,ttk
    from goreecloud_ai.project_theme import PALETTES
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,_,_ = data
        other = chats.create("alpha","Other")
        sibling = tk.Toplevel(root)
        second = ConversationBrowser(sibling,ConversationSession(accounts,"alpha",other))
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        original_bg = view.user.cget("background")
        sibling_bg = second.user.cget("background")
        original_style = second.search_button.cget("style")
        global_theme = ttk.Style(root).theme_use()
        view.theme_button.invoke()
        dialog = view.theme_dialog
        dialog.choice.set("dark")
        dialog.preview()
        assert dialog.sample.cget("background")==PALETTES["dark"][0]
        assert view.user.cget("background")==original_bg
        monkeypatch.setattr(messagebox,"askyesno",lambda *a,**k:False)
        dialog.save_button.invoke()
        assert view.session.project_theme()==(2,"system")
        def drift(*a,**k):
            dialog.choice.set("light")
            return True
        monkeypatch.setattr(messagebox,"askyesno",drift)
        dialog.save_button.invoke()
        assert "changed" in dialog.status.get().lower()
        assert view.session.project_theme()==(2,"system")
        dialog.choice.set("dark")
        monkeypatch.setattr(messagebox,"askyesno",lambda *a,**k:True)
        dialog.save_button.invoke()
        assert view.session.project_theme()==(3,"dark")
        assert view.user.cget("background")==PALETTES["dark"][1]
        assert view.user.cget("foreground")==PALETTES["dark"][2]
        assert str(view.search_button.cget("style")).startswith("GCProjectDark.")
        assert second.user.cget("background")==sibling_bg
        assert second.search_button.cget("style")==original_style
        assert ttk.Style(root).theme_use()==global_theme
        view.theme_button.invoke()
        dialog = view.theme_dialog
        dialog.reset_button.invoke()
        assert view.session.project_theme()==(3,"dark")
        dialog.save_button.invoke()
        assert view.session.project_theme()==(4,"system")
        assert view.user.cget("background")==original_bg
    finally:
        root.destroy()


def test_project_child_theme_continuity(data):
    from tkinter import ttk
    from goreecloud_ai.project_theme import PALETTES
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,first,_ = data
        session = ConversationSession(accounts,"alpha",project)
        session.change_theme(session.project_theme(),"dark",confirmed=True)
        session.refresh()
        view = ConversationBrowser(root,session)
        native = ttk.Style(root).theme_use()
        view.appearance_button.invoke()
        dialog = view.appearance_dialog
        assert dialog.root.gc_project_theme=="dark"
        assert dialog.root.cget("background")==PALETTES["dark"][0]
        dialog.close()
        view.connections_button.invoke()
        dialog = view.connection_dialog
        assert dialog.root.gc_project_theme=="dark"
        assert str(dialog.rows.cget("style")).startswith("GCProjectDark.")
        dialog.close()
        view.theme_button.invoke()
        dialog = view.theme_dialog
        assert dialog.root.gc_project_theme=="dark"
        dialog.choice.set("light")
        dialog.preview()
        assert dialog.sample.cget("background")==PALETTES["light"][0]
        assert view.root.gc_project_theme=="dark"
        dialog.close()
        view.chats.selection_set(first)
        root.update()
        view.select_chat()
        turn = view.turns.get_children()[0]
        view.turns.selection_set(turn)
        view.review()
        view.provenance_button.invoke()
        dialog,body = view.provenance_dialog
        assert dialog.gc_project_theme=="dark"
        assert body.cget("background")==PALETTES["dark"][1]
        next(w for w in dialog.winfo_children() if w.winfo_class()=="TButton").invoke()
        assert not view.busy
        assert ttk.Style(root).theme_use()==native
    finally:
        root.destroy()
