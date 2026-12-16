import json
import os
import subprocess
import sys
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.agents import AgentProfiles
from goreecloud_ai.history import HistoryError
from goreecloud_ai.mcp_library import browse_library, library_entry
from goreecloud_ai.mcp_profiles import MCPProfiles
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.settings import SettingsRegistry


def test_initial_catalogs_and_unique_stable_ids():
    third=browse_library("third-party",limit=100)
    first=browse_library("goreecloud",limit=100)
    assert third["catalog_count"]==100 and first["catalog_count"]==15
    entries=third["entries"]+first["entries"]
    assert len({x["id"] for x in entries})==115
    assert len({x["name"] for x in entries})==115
    assert all(x["status"]=="catalog-only" and x["endpoint"] is None and
               x["connection_required"] and not x["execution_available"] for x in entries)
    assert all(x["hosting"]=="user-hosted" for x in first["entries"])
    assert {"Gmail","Google Calendar","Todoist","Slack","ClickUp","Notion"} <= {x["name"] for x in third["entries"]}
    assert {"GoreeCloud Work","GoreeCloud Tasks","GoreeCloud Memos","GoreeCloud Notebook"} <= {x["name"] for x in first["entries"]}


def test_paginate_without_overlap():
    ids=[]
    offset=0
    while offset is not None:
        page=browse_library("third-party",offset=offset,limit=17)
        ids.extend(x["id"] for x in page["entries"])
        offset=page["next_offset"]
    assert len(ids)==len(set(ids))==100
    assert browse_library("third-party",offset=100)["entries"]==[]


def test_search_category_and_separation():
    assert browse_library("third-party",query="sLaCk")["entries"][0]["id"]=="third-party:slack"
    assert browse_library("goreecloud",query="notebook")["entries"][0]["name"]=="GoreeCloud Notebook"
    assert browse_library("third-party",query="GoreeCloud Notebook")["entries"]==[]
    assert browse_library("goreecloud",query="Gmail")["entries"]==[]
    result=browse_library("third-party",category="search-and-research",limit=100)
    assert result["total"]==10
    assert all(x["purpose"]=="search" for x in result["entries"])


@pytest.mark.parametrize("kwargs", [{"library":"other"},{"offset":True},{"offset":-1},{"limit":0},
    {"limit":101},{"query":"x"*129},{"query":"bad\nquery"},{"category":"unknown"}])
def test_invalid_query(kwargs):
    with pytest.raises(HistoryError):
        browse_library(**({"library":"third-party"}|kwargs))


def test_public_cli_no_state_or_network(tmp_path):
    result=subprocess.run([sys.executable,"-m","goreecloud_ai","mcp-library",
                           "--library","goreecloud","--query","Work"],capture_output=True,
                          env={**os.environ,"HOME":str(tmp_path)},timeout=10)
    assert result.returncode==0,result.stderr
    assert any(x["name"]=="GoreeCloud Work" for x in json.loads(result.stdout)["entries"])
    assert not list(tmp_path.iterdir())


def test_catalog_selection_reuses_scoped_definitions(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    a.add(Account("alpha","Alpha","http://127.0.0.1:8080","model"))
    a.add(Account("beta","Beta","http://127.0.0.1:8080","model"))
    p=ProjectStore(a).create("alpha","Project")
    g=AgentProfiles(a).create_agent("alpha",p,0,name="Research",purpose="Review text")
    base=[sys.executable,"-m","goreecloud_ai","accounts","--state-dir",str(a.root)]
    def run(*args):
        r=subprocess.run(base+list(args),capture_output=True,timeout=10)
        assert r.returncode==0,r.stderr
        return r.stdout.decode().strip()
    identifier=run("mcp-add-catalog","--id","alpha","--project",p,"--agent",g,
        "--revision","0","--catalog-id","goreecloud:work","--endpoint","https://example.org/mcp")
    m=MCPProfiles(a)
    row=m.inventory("alpha",p,g)["connections"][0]
    assert row["id"]==identifier and row["label"]=="GoreeCloud Work"
    assert row["catalog_id"]=="goreecloud:work" and not row["execution_available"]
    assert m.inventory("alpha")["connections"]==m.inventory("alpha",p)["connections"]==[]
    assert m.inventory("beta")["connections"]==[]
    with pytest.raises(HistoryError):
        m.add("alpha",p,g,1,label="Test",endpoint="https://example.org/mcp",purpose="search",catalog_id="goreecloud:work")
    assert m.inventory("alpha",p,g)["revision"]==1
    m.remove("alpha",p,g,1,identifier)
    assert m.inventory("alpha",p,g)["connections"]==[]
    with m.history._db() as db:
        assert db.execute("SELECT COUNT(*) FROM ai_mcp_catalog_origins").fetchone()[0]==0
    settings=SettingsRegistry(a).snapshot("alpha")
    assert [(x["label"],x["catalog_count"]) for x in settings["integration_libraries"]]==[("MCP Library",100),("GoreeCloud MCP",15)]


def test_catalog_returns_independent_data_and_unknown_rejected():
    x=library_entry("third-party:gmail")
    x["name"]="changed"
    assert library_entry("third-party:gmail")["name"]=="Gmail"
    with pytest.raises(HistoryError):
        library_entry("missing")
