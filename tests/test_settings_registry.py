import json
import os
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.project_models import ProjectModels
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.settings import SettingsRegistry
from goreecloud_ai.share_view import render_chat_copy


@pytest.fixture
def state(tmp_path):
    store = AccountStore(tmp_path / "profiles")
    for name in ("alpha", "beta"):
        store.add(Account(name,name,"http://127.0.0.1:8080","default-"+name))
    p = ProjectStore(store)
    first = p.create("alpha","First")
    second = p.create("alpha","Second")
    return store, SettingsRegistry(store), first, second


def by_key(result):
    return {f["key"]:f for f in result["fields"]}


def test_catalog_reads_existing_owners_without_duplicate_settings(state):
    store, registry, first, _ = state
    p = ProjectStore(store)
    p.set_appearance("alpha", first, 0, description="Example", glyph="book", color="#aabbcc")
    ProjectModels(store).set_model("alpha", first, 1, "project-only", streaming=True)
    MemoryStore(store).set_context_policy("alpha","preference",True)
    account = registry.snapshot("alpha")
    project = registry.snapshot("alpha",first)
    assert account["revision_domain"] == "presentation"
    assert project["revision_domain"] == "workspace" and project["revision"] == 2
    fields = by_key(project)
    assert fields["projects.color"]["value"] == "#AABBCC"
    assert fields["projects.glyph"]["choices"]
    assert fields["models.default"]["effective"] == "project-only"
    assert fields["models.streaming"]["value"] is True
    assert not any(f["key"].startswith("memory.") for f in project["fields"])
    assert by_key(account)["models.default"]["value"] == "default-alpha"
    assert by_key(account)["memory.context.preference"]["value"] is True
    assert len(account["categories"]) == 13
    assert next(c for c in account["categories"] if c["id"]=="agents")["available"]
    assert by_key(account)["agents.active_profiles"]["value"] == 0
    assert "127.0.0.1" not in json.dumps(account)
    assert registry.search("alpha",first,"INFERENCE")["fields"] == [fields["models.default"],fields["models.streaming"]]


def test_defaults_and_fallback_are_explicit(state):
    _,registry,first,_ = state
    fields=by_key(registry.snapshot("alpha",first))
    assert fields["models.default"]["value"] is None
    assert fields["models.default"]["source"] == "profile-fallback"
    assert fields["models.default"]["effective"] == "default-alpha"
    assert fields["sharing.html_theme"]["default"] == "system"
    assert fields["projects.glyph"]["value"] == "folder"


def test_scoped_theme_persistence_and_reset(state):
    store,registry,first,second=state
    registry.set_theme("alpha",None,0,"dark")
    registry.set_theme("alpha",first,0,"light")
    reopened=SettingsRegistry(store)
    assert reopened.theme("alpha")=="dark"
    assert reopened.theme("alpha",first)=="light"
    assert reopened.theme("alpha",second)=="system"
    assert reopened.theme("beta")=="system"
    assert ProjectStore(store).read("alpha",first)["revision"]==1
    reopened.set_theme("alpha",None,1,"system")
    reopened.set_theme("alpha",first,1,"system")
    assert reopened.theme("alpha")==reopened.theme("alpha",first)=="system"
    assert reopened.snapshot("alpha")["revision"]==2
    assert reopened.snapshot("alpha",first)["revision"]==2


@pytest.mark.parametrize("value", ["", "Dark", "auto", True, None, "dark; background:red"])
def test_invalid_theme_never_mutates(state,value):
    _,registry,first,_=state
    with pytest.raises(HistoryError):
        registry.set_theme("alpha",first,0,value)
    assert registry.snapshot("alpha",first)["revision"]==0


def test_stale_and_cross_scope_rejected(state):
    store,registry,first,_=state
    ProjectStore(store).rename("alpha",first,0,"Renamed")
    for args in [("alpha",first,0,"dark"),("beta",first,1,"light"),("alpha",first,True,"dark")]:
        with pytest.raises(HistoryError):
            registry.set_theme(*args)
    with pytest.raises(HistoryError):
        registry.theme("alpha",first,0)
    with pytest.raises(HistoryError):
        registry.snapshot("beta",first)
    assert registry.theme("alpha",first)=="system"


def test_concurrent_revision_writes(state):
    _,registry,first,_=state
    barrier=Barrier(2)
    def change(theme):
        barrier.wait(timeout=5)
        try:
            registry.set_theme("alpha",first,0,theme)
            return theme
        except HistoryError:
            return None
    with ThreadPoolExecutor(max_workers=2) as pool:
        results=list(pool.map(change,["light","dark"]))
    assert sum(x is not None for x in results)==1
    assert registry.theme("alpha",first)==next(x for x in results if x)
    assert registry.snapshot("alpha",first)["revision"]==1


@pytest.mark.parametrize("project_mode", [False,True])
def test_real_cli_consumes_theme_without_changing_json(state,project_mode):
    store,registry,first,_=state
    env={k:v for k,v in os.environ.items() if not k.startswith("GCAI_")}
    base=[sys.executable,"-m","goreecloud_ai","accounts","--state-dir",str(store.root)]
    def run(*args,success=True):
        result=subprocess.run(base+list(args)+["--id","alpha"],capture_output=True,env=env,timeout=10)
        assert result.returncode==(0 if success else 1),result.stderr
        return result.stdout.decode()
    if project_mode:
        p=ProjectChats(store)
        chat=p.create_chat("alpha",first,0)
        p.append_chat("alpha",first,1,chat,0,"Prompt","Answer",requested_model="fixture",model_alias="default")
        scope=["--project",first]
        run("settings-theme-set",*scope,"--revision","1","--theme","dark")
        args=["project-chat-share-copy",*scope,"--project-conversation",chat,"--revision","2","--conversation-revision","1","--turn","1"]
    else:
        h=HistoryStore(store)
        chat=h.create("alpha")
        h.append("alpha",chat,0,"Prompt","Answer")
        scope=[]
        run("settings-theme-set","--revision","0","--theme","dark")
        args=["history-share-copy","--conversation",chat,"--revision","1","--turn","1"]
    assert by_key(json.loads(run("settings-search",*scope,"--query","theme")))["sharing.html_theme"]["value"]=="dark"
    assert "color-scheme: dark;" in run(*args,"--format","html")
    assert json.loads(run(*args))["turns"]==[{"user":"Prompt","assistant":"Answer"}]
    revision="2" if project_mode else "1"
    run("settings-theme-reset",*scope,"--revision",revision)
    if project_mode:
        args[args.index("--revision")+1]="3"
    assert "color-scheme: light dark;" in run(*args,"--format","html")
    assert not run("settings-theme-set",*scope,"--revision",revision,"--theme","light",success=False)


def test_renderer_rejects_non_catalog_theme():
    with pytest.raises(HistoryError):
        render_chat_copy("",theme="dark; background:red")
