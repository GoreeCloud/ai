import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_additive_migration(profiles):
    with HistoryStore(profiles)._db() as db:
        db.execute("CREATE TABLE saved_memory (account TEXT NOT NULL,id TEXT NOT NULL,kind TEXT NOT NULL,content TEXT NOT NULL,created TEXT NOT NULL,PRIMARY KEY(account,id))")
        db.execute("INSERT INTO saved_memory VALUES (?,?,?,?,?)",("personal","a"*32,"semantic","existing fixture","2026-01-01T00:00:00+00:00"))
    m=MemoryStore(profiles)
    old=m.list("personal")[0]
    assert old["created"]==old["updated"] and old["revision"]==0 and old["expires"] is None
    m.edit("personal",old["id"],0,"semantic","corrected")
    assert m.list("personal")[0]["revision"]==1
    assert MemoryStore(profiles).list("personal")[0]["content"]=="corrected"

def test_expiration_review_and_search(profiles):
    now=[1000000]
    m=MemoryStore(profiles,clock=lambda:now[0])
    i=m.add("personal","semantic","Straße fixture",expires_in_days=1)
    m.add("personal","preference","another fixture")
    m.add("goreecloud","semantic","Straße private")
    assert [x["id"] for x in m.search("personal","STRASSE")]==[i]
    assert m.search("personal","STRASSE",kind="preference")==[]
    now[0]+=86400
    assert m.search("personal","STRASSE")==[]
    assert len(m.list("personal"))==1
    expired=[x for x in m.list("personal",include_expired=True) if x["id"]==i][0]
    assert expired["expired"] is True
    with pytest.raises(HistoryError):
        m.edit("personal",i,0,"semantic","no resurrection")
    m.remove("personal",i)
    assert len(m.list("personal",include_expired=True))==1

def test_revision_and_scope(profiles):
    m=MemoryStore(profiles)
    i=m.add("personal","preference","original")
    with pytest.raises(HistoryError):
        m.edit("goreecloud",i,0,"preference","wrong")
    m.edit("personal",i,0,"instruction","corrected",expires_in_days=1)
    with pytest.raises(HistoryError):
        m.edit("personal",i,0,"preference","stale")
    item=m.list("personal")[0]
    assert item["revision"]==1 and item["kind"]=="instruction" and item["expires"]
    m.edit("personal",i,1,"instruction","preserve expiration")
    assert m.list("personal")[0]["expires"]==item["expires"]
    m.edit("personal",i,2,"instruction","explicit indefinite",keep_indefinitely=True)
    assert m.list("personal")[0]["expires"] is None

@pytest.mark.parametrize("days",[0,-1,3651,True,1.5])
def test_invalid_retention(profiles,days):
    with pytest.raises(HistoryError):
        MemoryStore(profiles).add("personal","semantic","fixture",expires_in_days=days)

def test_cli_review(profiles,capsys):
    args=["--state-dir",str(profiles.root)]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"fixture"))):
        assert main(args+["memory-add","--id","personal","--kind","semantic","--expires-in-days","7"])==0
    i=capsys.readouterr().out.strip()
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"corrected fixture"))):
        assert main(args+["memory-edit","--id","personal","--kind","semantic","--memory",i,"--revision","0"])==0
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"corrected"))):
        assert main(args+["memory-search","--id","personal"])==0
    assert json.loads(capsys.readouterr().out)[0]["revision"]==1
