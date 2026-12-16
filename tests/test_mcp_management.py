import json
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.agents import AgentProfiles
from goreecloud_ai.history import HistoryError
from goreecloud_ai.mcp_profiles import MCPProfiles
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.settings import SettingsRegistry


@pytest.fixture
def state(tmp_path):
    accounts=AccountStore(tmp_path/"profiles")
    for key in ("alpha","beta"):
        accounts.add(Account(key,key,"http://127.0.0.1:8080","fixture"))
    projects=ProjectStore(accounts)
    first=projects.create("alpha","First")
    second=projects.create("alpha","Second")
    agent=AgentProfiles(accounts).create_agent("alpha",first,0,name="Research",purpose="Review supplied material")
    return accounts,MCPProfiles(accounts),first,second,agent


def add(m,project=None,agent=None,revision=0,**kw):
    return m.add("alpha",project,agent,revision,**({"label":"Notes","endpoint":"https://example.org/mcp"}|kw))


def test_edit_preserves_catalog_origin_and_disables_on_endpoint_change(state):
    a,m,first,_,_=state
    identifier=add(m,first,catalog_id="third-party:notion")
    m.update("alpha",first,None,1,identifier,label="Research notes")
    row=m.show("alpha",first,None,identifier)
    assert row["label"]=="Research notes" and row["status"]=="unconnected"
    m.update("alpha",first,None,2,identifier,endpoint="https://example.org/new")
    row=MCPProfiles(a).show("alpha",first,None,identifier)
    assert row["status"]=="disabled" and row["qualification"]=="not-assessed"
    assert row["catalog_id"]=="third-party:notion" and not row["execution_available"]
    assert row["revision"]==3
    assert m.inventory("alpha",first,query="notion",status="disabled")["connections"][0]["id"]==identifier
    assert m.inventory("alpha",first,query="example.org")["connections"]==[]
    m.set_disabled("alpha",first,None,3,identifier,disabled=False)
    row=m.show("alpha",first,None,identifier)
    assert row["status"]=="unconnected" and not row["execution_available"]
    assert row["qualification"]=="not-assessed" and row["revision"]==4


def test_disable_and_restore_scoped_cli(state,capsys):
    a,m,first,second,agent=state
    identifier=add(m,first,agent)
    base=["--state-dir",str(a.root)]
    scope=["--id","alpha","--project",first,"--agent",agent]
    def run(*args):
        assert main(base+list(args)+scope)==0
        return capsys.readouterr().out.strip()
    run("mcp-disable","--revision","1","--connection",identifier)
    assert json.loads(run("mcp-list","--status","disabled"))["connections"][0]["id"]==identifier
    assert json.loads(run("mcp-show","--connection",identifier))["status"]=="disabled"
    run("mcp-update","--revision","2","--connection",identifier,"--label","Reviewed")
    run("mcp-restore","--revision","3","--connection",identifier)
    row=json.loads(run("mcp-show","--connection",identifier))
    assert row["label"]=="Reviewed" and row["status"]=="unconnected" and not row["execution_available"]
    for account,project,agent_id in [("beta",first,agent),("alpha",second,agent),("alpha",first,None),("alpha",None,None)]:
        with pytest.raises(HistoryError):
            m.show(account,project,agent_id,identifier)
    assert m.inventory("alpha",first)["connections"]==[]


@pytest.mark.parametrize("change",[{"label":""},{"endpoint":"http://example.org/mcp"},
    {"purpose":"search"},{"label":"Duplicate"},{}])
def test_invalid_changes_rollback(state,change):
    _,m,p,_,_=state
    identifier=add(m,p,catalog_id="third-party:notion")
    add(m,p,revision=1,label="Duplicate")
    before=m.inventory("alpha",p)
    with pytest.raises(HistoryError):
        m.update("alpha",p,None,2,identifier,**change)
    assert m.inventory("alpha",p)==before


def test_independent_revision_and_concurrent_updates(state):
    _,m,p,_,_=state
    identifier=add(m,p)
    barrier=Barrier(2)
    def update(label):
        barrier.wait(timeout=5)
        try:
            m.update("alpha",p,None,1,identifier,label=label)
            return True
        except HistoryError:
            return False
    with ThreadPoolExecutor(max_workers=2) as pool:
        assert sum(pool.map(update,["One","Two"]))==1
    assert m.inventory("alpha",p)["revision"]==2
    with pytest.raises(HistoryError):
        m.set_disabled("alpha",p,None,1,identifier,disabled=True)
    assert m.show("alpha",p,None,identifier)["status"]=="unconnected"


def test_settings_counts_and_cascade_cleanup(state):
    a,m,p,_,agent=state
    first=add(m,p)
    second=add(m,p,revision=1,label="Second")
    add(m,p,agent)
    add(m)
    m.set_disabled("alpha",p,None,2,first,disabled=True)
    fields={x["key"]:x["value"] for x in SettingsRegistry(a).snapshot("alpha",p)["fields"]}
    assert fields["integrations.mcp.unconnected"]==1 and fields["integrations.mcp.disabled"]==1
    m.remove("alpha",p,None,3,first)
    with m.history._db() as db:
        assert db.execute("SELECT COUNT(*) FROM ai_mcp_disabled").fetchone()[0]==0
    assert m.show("alpha",p,None,second)["status"]=="unconnected"


def test_existing_definition_default_and_custom_purpose_change(state):
    _,m,_,_,_=state
    identifier=add(m)
    row=m.show("alpha",None,None,identifier)
    assert row["status"]=="unconnected" and row["qualification"]=="not-assessed"
    m.update("alpha",None,None,1,identifier,purpose="search")
    assert m.show("alpha",None,None,identifier)["status"]=="disabled"
    for kwargs in ({"status":"connected"},{"query":"bad\nquery"}):
        with pytest.raises(HistoryError):
            m.inventory("alpha",**kwargs)


def test_preexisting_definition_table_migration(state):
    a,m,_,_,_=state
    identifier=add(m)
    # Simulate existing pre-lifecycle schema, keeping the original definition.
    with m.history._db() as db:
        db.execute("DROP TABLE ai_mcp_disabled")
    result=MCPProfiles(a).show("alpha",None,None,identifier)
    assert result["status"]=="unconnected" and result["revision"]==1
    assert result["qualification"]=="not-assessed"
    assert SettingsRegistry(a).snapshot("alpha")["mcp_definition_revision"]==1


def test_archived_agent_rejects_mutation(state):
    a,m,p,_,agent=state
    identifier=add(m,p,agent)
    AgentProfiles(a).update_agent("alpha",p,agent,1,0,archived=True)
    with pytest.raises(HistoryError,match="archived"):
        m.set_disabled("alpha",p,agent,1,identifier,disabled=True)
    with pytest.raises(HistoryError,match="archived"):
        m.update("alpha",p,agent,1,identifier,label="Changed")
    AgentProfiles(a).update_agent("alpha",p,agent,2,1,archived=False)
    assert m.show("alpha",p,agent,identifier)["revision"]==1
    assert m.show("alpha",p,agent,identifier)["label"]=="Notes"
