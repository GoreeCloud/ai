import json
import os
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.agents import AgentProfiles
from goreecloud_ai.history import HistoryError
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.project_models import ProjectModels
from goreecloud_ai.settings import SettingsRegistry


@pytest.fixture
def state(tmp_path):
    store=AccountStore(tmp_path/"profiles")
    for name in ("alpha","beta"):
        store.add(Account(name,name,"http://127.0.0.1:8080","model-"+name))
    projects=ProjectStore(store)
    return store,AgentProfiles(store),projects.create("alpha","First"),projects.create("alpha","Second")


def create(agents,project=None,revision=0,**kwargs):
    return agents.create_agent("alpha",project,revision,**({"name":"Research","purpose":"Summarize supplied text"}|kwargs))


def test_basic_defaults_and_persistence(state):
    store,agents,_,_=state
    with patch("goreecloud_ai.gateway.ModelGateway.chat") as provider:
        identifier=create(agents)
        provider.assert_not_called()
    actual=AgentProfiles(store).read_agent("alpha",None,identifier)
    assert actual["revision"]==0 and actual["scope_revision"]==1
    assert actual["output_style"]=="balanced" and actual["instructions"]==""
    assert actual["model_preview"]=="model-alpha"
    assert actual["capabilities"]==[] and not actual["execution_available"]
    assert agents.inventory("alpha")["agents"]==[{"id":identifier,"name":"Research","revision":0,"archived":False}]


def test_independent_scopes_and_model_preview(state):
    store,agents,first,second=state
    ProjectModels(store).set_model("alpha",first,0,"project-model")
    one=create(agents,first,1)
    two=create(agents,second)
    personal=create(agents)
    assert agents.read_agent("alpha",first,one)["model_preview"]=="project-model"
    assert agents.read_agent("alpha",second,two)["model_preview"]=="model-alpha"
    assert agents.read_agent("alpha",None,personal)["model_preview"]=="model-alpha"
    for account,project,identifier in [("alpha",second,one),("alpha",None,one),("alpha",first,personal),("beta",first,one),("beta",None,personal)]:
        with pytest.raises(HistoryError):
            agents.read_agent(account,project,identifier)
    assert agents.inventory("beta")["agents"]==[]
    assert ProjectStore(store).read("alpha",first)["revision"]==2


@pytest.mark.parametrize("kwargs", [
    {"name":""},{"purpose":" "},{"purpose":"x"*1025},{"instructions":"x"*4097},
    {"instructions":"\x00"},{"output_style":"arbitrary"},{"name":"\u202e"},
])
def test_invalid_config_no_change(state,kwargs):
    _,agents,_,_=state
    with pytest.raises(HistoryError):
        create(agents,**kwargs)
    assert agents.inventory("alpha")=={"scope":"personal","revision":0,"agents":[]}


def test_update_archive_restore_and_registry(state):
    store,agents,project,_=state
    identifier=create(agents,project)
    agents.update_agent("alpha",project,identifier,1,0,instructions="Use supplied text only",output_style="detailed")
    actual=agents.read_agent("alpha",project,identifier)
    assert actual["instructions"]=="Use supplied text only" and actual["output_style"]=="detailed"
    assert actual["name"]=="Research" and actual["revision"]==1
    agents.update_agent("alpha",project,identifier,2,1,archived=True)
    assert agents.inventory("alpha",project)["agents"][0]["archived"]
    def count():
        return next(f["value"] for f in SettingsRegistry(store).snapshot("alpha",project)["fields"] if f["key"]=="agents.active_profiles")
    assert count()==0
    agents.update_agent("alpha",project,identifier,3,2,archived=False,instructions="")
    assert count()==1
    assert agents.read_agent("alpha",project,identifier)["instructions"]==""


def test_stale_and_wrong_scope_writes_rollback(state):
    _,agents,first,second=state
    identifier=create(agents,first)
    for args in [("alpha",first,identifier,0,0),("alpha",first,identifier,1,1),
                 ("alpha",second,identifier,0,0),("alpha",None,identifier,0,0)]:
        with pytest.raises(HistoryError):
            agents.update_agent(*args,name="Changed")
    assert agents.inventory("alpha",first)["revision"]==1
    assert agents.inventory("alpha",second)["revision"]==0
    assert agents.inventory("alpha")["revision"]==0
    assert agents.read_agent("alpha",first,identifier)["name"]=="Research"


def test_capacity_and_concurrent_writes(state,monkeypatch):
    _,agents,_,_=state
    monkeypatch.setattr("goreecloud_ai.agents.MAX_AGENTS",1)
    barrier=Barrier(2)
    def attempt(name):
        barrier.wait(timeout=5)
        try:
            return create(agents,name=name)
        except HistoryError:
            return None
    with ThreadPoolExecutor(max_workers=2) as pool:
        results=list(pool.map(attempt,["One","Two"]))
    assert sum(x is not None for x in results)==1
    identifier=next(x for x in results if x)
    agents.update_agent("alpha",None,identifier,1,0,archived=True)
    with pytest.raises(HistoryError,match="capacity"):
        create(agents,revision=2)
    assert agents.inventory("alpha")["revision"]==2


def test_actual_cli_guided_and_advanced(state):
    store,_,first,_=state
    base=[sys.executable,"-m","goreecloud_ai","accounts","--state-dir",str(store.root)]
    env={k:v for k,v in os.environ.items() if not k.startswith("GCAI_")}
    def run(*args,raw=None):
        result=subprocess.run(base+list(args)+["--id","alpha","--project",first],input=raw,capture_output=True,env=env,timeout=10)
        assert result.returncode==0,result.stderr
        return result.stdout.decode()
    identifier=run("agent-create","--revision","0","--name","Writer","--purpose","Draft a note").strip()
    run("agent-update","--agent",identifier,"--revision","1","--agent-revision","0","--output-style","concise","--instructions-stdin",raw=b"Use plain language")
    actual=json.loads(run("agent-show","--agent",identifier))
    assert actual["instructions"]=="Use plain language" and actual["output_style"]=="concise"
    assert "instructions" not in json.loads(run("agent-list"))["agents"][0]
    run("agent-archive","--agent",identifier,"--revision","2","--agent-revision","1")
    run("agent-restore","--agent",identifier,"--revision","3","--agent-revision","2")
    assert not json.loads(run("agent-show","--agent",identifier))["archived"]
