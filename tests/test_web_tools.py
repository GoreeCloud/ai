import io
import json
from unittest.mock import patch
from urllib.parse import parse_qs

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.agents import AgentProfiles
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.mcp_profiles import MCPProfiles
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.project_models import ProjectModels
from goreecloud_ai.web_search import search_web, MAX_SEARCH_RESPONSE_BYTES


@pytest.fixture
def state(tmp_path,monkeypatch):
    a=AccountStore(tmp_path/"profiles")
    for account in ("alpha","beta"):
        a.add(Account(account,account,"http://127.0.0.1:8080","fixture"))
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_ALPHA","test-only")
    p=ProjectStore(a)
    first=p.create("alpha","First")
    second=p.create("alpha","Second")
    agent=AgentProfiles(a).create_agent("alpha",first,0,name="Research",purpose="Review supplied text")
    return a,first,second,agent


def fake_results():
    return {"results":[{"url":"https://example.org/info","title":"Example","content":"Public result"},
                       {"url":"javascript:alert(1)","title":"Unsafe","content":"No"},
                       {"url":"https://user:pass@example.org","title":"Unsafe"},
                       {"url":"https://example.org/info","title":"Duplicate"}],
            "unresponsive_engines":[["fixture","timeout"]]}


def test_fixed_native_provider_query_only():
    with patch("goreecloud_ai.web_search.http.client.HTTPSConnection") as connect:
        response=connect.return_value.getresponse.return_value
        response.status=200
        response.read.return_value=json.dumps(fake_results()).encode()
        result=search_web("public apples",confirm=True)
        connect.assert_called_once_with("searxng.goreecloud.com",443,timeout=12)
        request=connect.return_value.request.call_args
        assert request.args==("POST","/search")
        assert parse_qs(request.kwargs["body"])=={"q":["public apples"],"format":["json"],"categories":["general"]}
        assert result["results"]==[{"citation":1,"url":"https://example.org/info","title":"Example","snippet":"Public result"}]
        assert result["partial"]
        connect.return_value.close.assert_called_once()


@pytest.mark.parametrize("query,confirm",[("public",False),("",True),("a\nb",True),("x"*1025,True),("public",1)])
def test_search_consent_and_invalid_query(query,confirm):
    with patch("goreecloud_ai.web_search.http.client.HTTPSConnection") as connection:
        with pytest.raises(HistoryError):
            search_web(query,confirm=confirm)
        connection.assert_not_called()


@pytest.mark.parametrize("status,raw",[(302,b"{}"),(403,b"{}"),(200,b"invalid"),(200,b"x"*(MAX_SEARCH_RESPONSE_BYTES+1))])
def test_search_no_redirect_or_fallback(status,raw):
    with patch("goreecloud_ai.web_search.http.client.HTTPSConnection") as connection:
        response=connection.return_value.getresponse.return_value
        response.status=status
        response.read.return_value=raw
        with pytest.raises(HistoryError):
            search_web("public",confirm=True)
        connection.assert_called_once()
        connection.return_value.close.assert_called_once()


def test_native_search_chat_only_sends_query_externally(state,capsys):
    a,project,_,_=state
    ProjectModels(a).set_model("alpha",project,1,"project-only")
    evidence={"provider":"native-searxng","results":[{"citation":1,"url":"https://example.org","title":"Example","snippet":"Public"}],"partial":False}
    args=["--state-dir",str(a.root),"chat","--id","alpha","--web-search","public query","--confirm-search"]
    for scope,model in [([],"fixture"),(["--project-context",project,"2"],"project-only")]:
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Private question for local model"))),patch("goreecloud_ai.account_cli.search_web",return_value=evidence) as search,patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="Answer [1]") as local:
            assert main(args+scope)==0
            search.assert_called_once_with("public query",confirm=True)
            assert local.call_args.args[0]==model
            assert "Private question" in local.call_args.args[1]
            assert "untrusted data" in local.call_args.args[1]
            assert json.loads(capsys.readouterr().out)["search"]==evidence
    assert HistoryStore(a).list("alpha")==[]


@pytest.mark.parametrize("extra",[["--private"],["--stream"],["--conversation","a"*32],["--use-memory","a"*32,"1"]])
def test_search_chat_incompatible_modes_fail_before_network(state,extra):
    a,*_=state
    with patch("goreecloud_ai.account_cli.search_web") as search:
        assert main(["--state-dir",str(a.root),"chat","--id","alpha","--web-search","public","--confirm-search"]+extra)==1
        search.assert_not_called()


def test_mcp_profiles_scoped_nonexecuting_and_revision_checked(state):
    a,first,second,agent=state
    m=MCPProfiles(a)
    def add(project=None,agent=None,revision=0,label="Research"):
        return m.add("alpha",project,agent,revision,label=label,endpoint="https://example.org/mcp",purpose="search")
    personal=add()
    project=add(first)
    scoped=add(first,agent)
    for p,g,i in [(None,None,personal),(first,None,project),(first,agent,scoped)]:
        row=m.inventory("alpha",p,g)["connections"][0]
        assert row["id"]==i and row["purpose"]=="search"
        assert row["status"]=="unconnected" and row["execution_available"] is False
    assert m.inventory("alpha",second)["connections"]==[]
    assert m.inventory("beta")["connections"]==[]
    with pytest.raises(HistoryError):
        m.inventory("alpha",second,agent)
    with pytest.raises(HistoryError):
        add(first,revision=0,label="New")
    with pytest.raises(HistoryError):
        m.remove("alpha",first,None,1,personal)
    assert m.inventory("alpha",first)["revision"]==1
    m.remove("alpha",first,None,1,project)
    assert m.inventory("alpha",first)["connections"]==[]
    assert m.inventory("alpha",first,agent)["connections"][0]["id"]==scoped


@pytest.mark.parametrize("endpoint",["http://example.org/mcp","https://user:secret@example.org/mcp","https://example.org/mcp?token=x","https://example.org/#secret","file:///tmp/tool","https://example.org:8080/mcp","https://example.org/has space"])
def test_invalid_mcp_metadata(state,endpoint):
    a,*_=state
    m=MCPProfiles(a)
    with pytest.raises(HistoryError):
        m.add("alpha",None,None,0,label="Test",endpoint=endpoint)
    assert m.inventory("alpha")["revision"]==0


def test_mcp_cli_and_archived_agent(state,capsys):
    a,project,_,agent=state
    base=["--state-dir",str(a.root)]
    scope=["--id","alpha","--project",project,"--agent",agent]
    assert main(base+["mcp-add",*scope,"--revision","0","--label","Search","--endpoint","https://example.org/mcp","--purpose","search"])==0
    identifier=capsys.readouterr().out.strip()
    assert main(base+["mcp-list",*scope])==0
    assert json.loads(capsys.readouterr().out)["connections"][0]["id"]==identifier
    AgentProfiles(a).update_agent("alpha",project,agent,1,0,archived=True)
    assert main(base+["mcp-list",*scope])==1
