import os
from pathlib import Path
import pytest
from goreecloud_ai.accounts import Account, AccountStore, AccountError
from goreecloud_ai.history import HistoryStore, HistoryError

@pytest.fixture
def registry(tmp_path):
    root = tmp_path / "profiles"
    accounts = AccountStore(root)
    for key in ("personal","goreecloud","goreeworks"):
        accounts.add(Account(key,key,"http://127.0.0.1:8080","fixture"))
    return accounts

def test_persistent_separate_histories(registry):
    store = HistoryStore(registry)
    p = store.create("personal")
    w = store.create("goreeworks")
    store.append("personal",p,0,"personal question","personal answer")
    store.append("goreeworks",w,0,"work question","work answer")
    reopened = HistoryStore(AccountStore(registry.root))
    assert reopened.read("personal",p)==(1,[("personal question","personal answer")])
    assert reopened.read("goreeworks",w)==(1,[("work question","work answer")])
    assert reopened.list("goreecloud")==[]
    assert reopened.list("personal")==[(p,1)]
    for account,identifier in (("personal",w),("goreeworks",p),("goreecloud",p)):
        with pytest.raises(HistoryError):
            reopened.read(account,identifier)
        with pytest.raises(HistoryError):
            reopened.append(account,identifier,0,"bad","bad")
    assert (registry.root/"conversations.sqlite3").stat().st_mode & 0o777 == 0o600

def test_stale_revision(registry):
    s=HistoryStore(registry)
    c=s.create("personal")
    s.append("personal",c,0,"one","first")
    with pytest.raises(HistoryError):
        s.append("personal",c,0,"stale","stale")
    s.append("personal",c,1,"two","second")
    assert s.read("personal",c)==(2,[("one","first"),("two","second")])

def test_unknown_and_invalid(registry):
    s=HistoryStore(registry)
    with pytest.raises(AccountError):
        s.create("unknown")
    c=s.create("personal")
    with pytest.raises(HistoryError):
        s.read("personal","../other")
    with pytest.raises(HistoryError):
        s.append("personal",c,0,"","x")
    assert s.read("personal",c)==(0,[])

def test_private_database_file(registry):
    target=registry.root/"conversations.sqlite3"
    target.write_text("fixture")
    target.chmod(0o644)
    with pytest.raises(HistoryError):
        HistoryStore(registry).list("personal")
    assert target.read_text()=="fixture"

def test_refuse_symlink(registry,tmp_path):
    other=tmp_path/"other"
    other.write_text("fixture")
    (registry.root/"conversations.sqlite3").symlink_to(other)
    with pytest.raises(HistoryError):
        HistoryStore(registry).list("personal")
    assert other.read_text()=="fixture"

def test_cli_history_lifecycle(registry, capsys):
    from goreecloud_ai.account_cli import main
    root = str(registry.root)
    args = ["--state-dir",root]
    assert main(args+["history-create","--id","personal"]) == 0
    identifier = capsys.readouterr().out.strip()
    assert main(args+["history-show","--id","personal","--conversation",identifier]) == 0
    assert '"revision": 0' in capsys.readouterr().out
    assert main(args+["history-show","--id","goreecloud","--conversation",identifier]) == 1

def test_cli_opt_in_and_failed_turn(registry, monkeypatch, capsys):
    import io
    from unittest.mock import patch
    from goreecloud_ai.account_cli import main
    from goreecloud_ai.gateway import GatewayError
    s = HistoryStore(registry)
    c = s.create("personal")
    args=["--state-dir",str(registry.root),"chat","--id","personal"]
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"unsaved"))), patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="answer"):
        assert main(args)==0
    assert s.read("personal",c)==(0,[])
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"saved"))), patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="answer"):
        assert main(args+["--conversation",c])==0
    assert s.read("personal",c)==(1,[("saved","answer")])
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"failed"))), patch("goreecloud_ai.gateway.ModelGateway.chat",side_effect=GatewayError("fixture failed")):
        assert main(args+["--conversation",c])==1
    assert s.read("personal",c)==(1,[("saved","answer")])
