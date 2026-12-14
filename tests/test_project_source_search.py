import io
import json
from unittest.mock import patch
import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.account_cli import main
from goreecloud_ai.history import HistoryError
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.project_sources import ProjectSources


@pytest.fixture
def state(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for name in ("personal","engineering"):
        a.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    p=ProjectStore(a)
    return a,p.create("personal","First"),p.create("personal","Second"),p.create("engineering","Third")


def test_search_scope_literal_and_metadata(state):
    a,p,q,r=state
    s=ProjectSources(a)
    i=s.add("personal",p,0,title="Alpha",provenance="Manual",body="Straße and 100%")
    j=s.add("personal",p,1,title="STRASSE",provenance="Copy",body="Other")
    s.add("personal",q,0,title="Straße",provenance="Manual",body="Excluded")
    s.add("engineering",r,0,title="Straße",provenance="Manual",body="Excluded")
    result=s.search("personal",p,2,"strasse")
    assert [v["id"] for v in result["sources"]]==[i,j]
    assert not result["truncated"]
    assert all("body" not in v for v in result["sources"])
    assert s.search("personal",p,2,"%")["sources"][0]["id"]==i
    assert s.search("personal",p,2,"_")["sources"]==[]
    assert s.search("personal",p,2,"manual")["sources"][0]["id"]==i
    with pytest.raises(HistoryError): s.search("engineering",p,2,"strasse")
    with pytest.raises(HistoryError): s.search("personal",p,1,"strasse")


def test_search_limit_remove_and_revision(state):
    a,p,_,_=state
    s=ProjectSources(a)
    i=s.add("personal",p,0,title="A",provenance="Manual",body="Match")
    j=s.add("personal",p,1,title="B",provenance="Manual",body="Match")
    result=s.search("personal",p,2,"match",limit=1)
    assert result["truncated"] and result["sources"][0]["id"]==i
    s.remove("personal",p,2,i)
    with pytest.raises(HistoryError): s.search("personal",p,2,"match")
    result=s.search("personal",p,3,"match")
    assert [v["id"] for v in result["sources"]]==[j] and not result["truncated"]


@pytest.mark.parametrize("query",[""," ","x"*257,"é"*129,"x\n","\ud800",None])
def test_bad_query(state,query):
    a,p,_,_=state
    with pytest.raises(HistoryError): ProjectSources(a).search("personal",p,0,query)


@pytest.mark.parametrize("limit",[0,17,True,None])
def test_bad_limit(state,limit):
    a,p,_,_=state
    with pytest.raises(HistoryError): ProjectSources(a).search("personal",p,0,"test",limit=limit)


def test_search_fails_on_corrupt_source_even_when_not_matching(state):
    a,p,_,_=state
    s=ProjectSources(a)
    i=s.add("personal",p,0,title="A",provenance="Manual",body="Original")
    with s.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body=? WHERE id=?",("Changed",i))
    with pytest.raises(HistoryError,match="digest"): s.search("personal",p,1,"unrelated")


def test_cli_search_no_network(state,capsys,monkeypatch):
    a,p,_,_=state
    s=ProjectSources(a)
    i=s.add("personal",p,0,title="Reference",provenance="Manual",body="Example")
    monkeypatch.setattr("sys.stdin",io.TextIOWrapper(io.BytesIO(b"example"),encoding="utf-8"))
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(["--state-dir",str(a.root),"project-source-search","--id","personal","--project",p,"--revision","1"])==0
        assert json.loads(capsys.readouterr().out)["sources"][0]["id"]==i
        conn.assert_not_called()
