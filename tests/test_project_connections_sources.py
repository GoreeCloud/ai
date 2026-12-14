import hashlib
import json
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.account_cli import main
from goreecloud_ai.history import HistoryError
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.project_connections import ProjectConnections
from goreecloud_ai.project_sources import ProjectSources


@pytest.fixture
def state(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for name in ("personal","engineering"):
        a.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    p=ProjectStore(a)
    return a,p.create("personal","First"),p.create("personal","Second"),p.create("engineering","Third")


def add_connection(c, project, revision, **kw):
    return c.add("personal",project,revision,**({"label":"Research","provider":"Example","account_label":"Read only"} | kw))


def add_source(s,project,revision,**kw):
    return s.add("personal",project,revision,**({"title":"Reference","provenance":"Reviewed manual copy","body":"Sample text"} | kw))


def test_connections_scoped_and_persistent(state):
    a,p,q,r=state
    c=ProjectConnections(a)
    assert c.inventory("personal",p)=={"revision":0,"connections":[]}
    i=add_connection(c,p,0)
    j=add_connection(c,q,0,account_label="Other account")
    assert i!=j
    assert ProjectConnections(a).inventory("personal",p)=={"revision":1,"connections":[{"id":i,"label":"Research","provider":"Example","account_label":"Read only","status":"unconnected","execution_available":False}]}
    assert c.inventory("personal",q)["connections"][0]["account_label"]=="Other account"
    assert c.inventory("engineering",r)=={"revision":0,"connections":[]}
    with pytest.raises(HistoryError): c.inventory("engineering",p)
    with pytest.raises(HistoryError): c.remove("personal",q,1,i)
    with pytest.raises(HistoryError): c.remove("engineering",p,1,i)
    with pytest.raises(HistoryError): c.remove("personal",p,0,i)
    c.remove("personal",p,1,i)
    assert c.inventory("personal",p)=={"revision":2,"connections":[]}
    assert c.inventory("personal",q)["revision"]==1


@pytest.mark.parametrize("field,value",[
    ("provider","https://example.invalid"),("account_label","/tmp/file"),("label","x"*65),
    ("label"," leading"),("provider","cmd;arg"),("label",""),("account_label",None)])
def test_invalid_connection(state,field,value):
    a,p,_,_=state
    c=ProjectConnections(a)
    with pytest.raises(HistoryError): add_connection(c,p,0,**{field:value})
    assert c.inventory("personal",p)=={"revision":0,"connections":[]}


def test_duplicate_and_capacity_rollback(state,monkeypatch):
    a,p,q,_=state
    c=ProjectConnections(a)
    add_connection(c,p,0)
    with pytest.raises(HistoryError): add_connection(c,p,1)
    monkeypatch.setattr("goreecloud_ai.project_connections.MAX_CONNECTIONS",1)
    with pytest.raises(HistoryError): add_connection(c,p,1,label="Other")
    assert c.inventory("personal",p)["revision"]==1
    add_connection(c,q,0)


def test_sources_scope_integrity_and_removal(state):
    a,p,q,r=state
    s=ProjectSources(a)
    i=add_source(s,p,0,body="Café\nReference")
    h=hashlib.sha256("Café\nReference".encode()).hexdigest()
    assert s.inventory("personal",p)=={"revision":1,"sources":[{"id":i,"title":"Reference","provenance":"Reviewed manual copy","sha256":h,"bytes":len("Café\nReference".encode())}]}
    assert ProjectSources(a).read_source("personal",p,i)["body"]=="Café\nReference"
    for account,project in (("personal",q),("engineering",r),("engineering",p)):
        with pytest.raises(HistoryError): s.read_source(account,project,i)
        with pytest.raises(HistoryError): s.remove(account,project,0,i)
    with pytest.raises(HistoryError): s.remove("personal",p,0,i)
    s.remove("personal",p,1,i)
    assert s.inventory("personal",p)=={"revision":2,"sources":[]}
    with pytest.raises(HistoryError): s.read_source("personal",p,i)


@pytest.mark.parametrize("body",["","  ","x"*16385,"é"*8193,"\x00","\ud800",None])
def test_source_input_rejected(state,body):
    a,p,_,_=state
    s=ProjectSources(a)
    with pytest.raises(HistoryError): add_source(s,p,0,body=body)
    assert s.inventory("personal",p)=={"revision":0,"sources":[]}


def test_source_capacity_and_corruption(state,monkeypatch):
    a,p,q,_=state
    s=ProjectSources(a)
    i=add_source(s,p,0,body="abc")
    monkeypatch.setattr("goreecloud_ai.project_sources.MAX_SOURCE_TOTAL",4)
    with pytest.raises(HistoryError): add_source(s,p,1,body="ab")
    assert s.inventory("personal",p)["revision"]==1
    add_source(s,q,0,body="ab")
    with s.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body=? WHERE id=?",("altered",i))
    with pytest.raises(HistoryError,match="digest"): s.read_source("personal",p,i)


def test_shared_revision_conflicts_and_no_implicit_context(state):
    a,p,_,_=state
    c=ProjectConnections(a); s=ProjectSources(a); projects=ProjectStore(a)
    add_connection(c,p,0)
    with pytest.raises(HistoryError): add_source(s,p,0)
    i=add_source(s,p,1)
    projects.set_instructions("personal",p,2,"Reviewed")
    assert projects.select_context("personal",p,3,include_instructions=True)=={"instructions":"Reviewed","references":[]}
    with pytest.raises(HistoryError): projects.select_context("personal",p,3,[i])


def test_cli_connection_and_source_no_network(state,capsys,monkeypatch):
    import io
    a,p,_,_=state
    base=["--state-dir",str(a.root)]
    scope=["--id","personal","--project",p]
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(base+["project-connection-add"]+scope+["--revision","0","--label","Docs","--provider","Example","--account-label","Fixture"])==0
        i=capsys.readouterr().out.strip()
        assert main(base+["project-connection-list"]+scope)==0
        assert json.loads(capsys.readouterr().out)["connections"][0]["execution_available"] is False
        monkeypatch.setattr("sys.stdin",io.TextIOWrapper(io.BytesIO(b"reviewed source"),encoding="utf-8"))
        assert main(base+["project-source-add"]+scope+["--revision","1","--title","Notes","--provenance","Manual"])==0
        j=capsys.readouterr().out.strip()
        assert main(base+["project-source-list"]+scope)==0
        assert "body" not in json.loads(capsys.readouterr().out)["sources"][0]
        assert main(base+["project-source-show"]+scope+["--source",j])==0
        assert json.loads(capsys.readouterr().out)["body"]=="reviewed source"
        assert main(base+["project-source-remove"]+scope+["--revision","2","--source",j])==0
        assert main(base+["project-connection-remove"]+scope+["--revision","3","--connection",i])==0
        conn.assert_not_called()
