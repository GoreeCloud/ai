import json
import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryStore, HistoryError, MAX_PORTABLE_TURNS
from goreecloud_ai.account_cli import main

@pytest.fixture
def store(tmp_path):
    accounts = AccountStore(tmp_path / "profiles")
    for key in ("personal", "goreecloud"):
        accounts.add(Account(key, key, "http://127.0.0.1:8080", "fixture"))
    return HistoryStore(accounts)

def test_fork_preserves_original_and_lineage(store):
    parent = store.create("personal")
    store.append("personal", parent, 0, "one", "first")
    store.append("personal", parent, 1, "two", "second")
    child = store.fork("personal", parent, 1)
    assert child != parent
    store.append("personal", child, 1, "alternative", "different")
    assert store.read("personal", parent) == (2, [("one","first"),("two","second")])
    assert store.read("personal", child) == (2, [("one","first"),("alternative","different")])
    data = json.loads(store.export("personal", child))
    assert data["branch"] == {"parent_id":parent,"through_turn":1}
    assert data["turns"][-1] == {"user":"alternative","assistant":"different"}

def test_zero_turn_branch(store):
    parent = store.create("personal")
    store.append("personal", parent, 0, "one", "first")
    child = store.fork("personal", parent, 0)
    assert store.read("personal", child) == (0, [])
    assert json.loads(store.export("personal", child))["branch"]["through_turn"] == 0

def test_scope_and_no_partial_creation(store):
    parent = store.create("personal")
    store.append("personal", parent, 0, "private", "reply")
    with pytest.raises(HistoryError):
        store.fork("goreecloud", parent, 1)
    with pytest.raises(HistoryError):
        store.export("goreecloud", parent)
    assert store.list("goreecloud") == []
    for invalid in (-1, True, 2, MAX_PORTABLE_TURNS+1):
        with pytest.raises(HistoryError):
            store.fork("personal", parent, invalid)
    assert store.list("personal") == [(parent,1)]

def test_export_complete_versioned_and_data_only(store):
    parent = store.create("personal")
    store.append("personal", parent, 0, "unicode é", "answer")
    data = json.loads(store.export("personal", parent))
    assert data == {"format":"goreecloud-ai-conversation","version":1,"conversation_id":parent,
                    "revision":1,"branch":None,"turns":[{"user":"unicode é","assistant":"answer"}]}

def test_large_prefix_fails_without_truncation(store):
    parent = store.create("personal")
    for i in range(MAX_PORTABLE_TURNS+1):
        store.append("personal",parent,i,"question","answer")
    with pytest.raises(HistoryError):
        store.export("personal",parent)
    child=store.fork("personal",parent,MAX_PORTABLE_TURNS)
    assert json.loads(store.export("personal",child))["revision"] == MAX_PORTABLE_TURNS

def test_byte_limit(store,monkeypatch):
    parent = store.create("personal")
    store.append("personal",parent,0,"éé","answer")
    monkeypatch.setattr("goreecloud_ai.history.MAX_PORTABLE_TEXT_BYTES",5)
    with pytest.raises(HistoryError):
        store.fork("personal",parent,1)
    with pytest.raises(HistoryError):
        store.export("personal",parent)
    assert store.list("personal")==[(parent,1)]

def test_cli_fork_export(store,capsys):
    parent=store.create("personal")
    store.append("personal",parent,0,"question","answer")
    args=["--state-dir",str(store.accounts.root)]
    assert main(args+["history-fork","--id","personal","--conversation",parent,"--through","1"])==0
    child=capsys.readouterr().out.strip()
    assert main(args+["history-export","--id","personal","--conversation",child])==0
    assert json.loads(capsys.readouterr().out)["branch"]["parent_id"]==parent
    assert main(args+["history-export","--id","goreecloud","--conversation",child])==1
