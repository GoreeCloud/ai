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
