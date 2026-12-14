import json
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.account_cli import main
from goreecloud_ai.history import HistoryStore, HistoryError
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.prompts import PromptLibrary


@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a


def test_project_create_rename_scope(profiles):
    p=ProjectStore(profiles)
    i=p.create("personal","Research")
    assert ProjectStore(profiles).read("personal",i)=={"id":i,"name":"Research","revision":0,"items":[]}
    assert p.list("goreecloud")==[]
    with pytest.raises(HistoryError): p.read("goreecloud",i)
    with pytest.raises(HistoryError): p.rename("goreecloud",i,0,"Wrong")
    p.rename("personal",i,0,"Planning")
    with pytest.raises(HistoryError): p.rename("personal",i,0,"Stale")
    assert p.list("personal")==[{"id":i,"name":"Planning","revision":1}]


def test_prompt_copy_independent_and_scoped(profiles):
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Research"); source=l.add("personal","Prompt","Original")
    other=p.create("personal","Other")
    item=p.copy_prompt("personal",i,0,source,0)
    assert p.read("personal",i)["items"]==[{"id":item,"kind":"prompt","name":"Prompt"}]
    l.edit("personal",source,0,"New","Changed")
    l.remove("personal",source,1)
    assert p.read_item("personal",i,item)["copy"]=={"format":"goreecloud-ai-prompt-copy","version":1,"title":"Prompt","body":"Original"}
    for account,project in (("goreecloud",i),("personal",other)):
        with pytest.raises(HistoryError): p.read_item(account,project,item)
        with pytest.raises(HistoryError): p.remove_item(account,project,0,item)
    assert p.read("personal",other)["revision"]==0
    with pytest.raises(HistoryError): p.remove_item("personal",i,0,item)
    p.remove_item("personal",i,1,item)
    assert p.read("personal",i)["items"]==[]
    assert p.read("personal",i)["revision"]==2


def test_chat_copy_only_selected_content(profiles):
    p=ProjectStore(profiles); h=HistoryStore(profiles)
    i=p.create("personal","Research"); source=h.create("personal")
    h.append("personal",source,0,"Selected","Answer",requested_model="fixture",model_alias="default")
    h.append("personal",source,1,"Unrelated","Secret")
    item=p.copy_chat("personal",i,0,source,2,[1],"Reviewed")
    assert p.read_item("personal",i,item)["copy"]=={"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":"Selected","assistant":"Answer"}]}
    p.remove_item("personal",i,1,item)
    assert h.read("personal",source)==(2,[("Selected","Answer"),("Unrelated","Secret")])


def test_cross_profile_and_stale_sources_fail(profiles):
    p=ProjectStore(profiles); l=PromptLibrary(profiles); h=HistoryStore(profiles)
    i=p.create("personal","Project")
    wrong=l.add("goreecloud","Wrong","Body")
    mine=l.add("personal","Mine","Body")
    l.edit("personal",mine,0,"Mine","New")
    c=h.create("goreecloud"); h.append("goreecloud",c,0,"q","a")
    for call in (lambda:p.copy_prompt("personal",i,0,wrong,0),
                 lambda:p.copy_prompt("personal",i,0,mine,0),
                 lambda:p.copy_prompt("personal",i,1,mine,1),
                 lambda:p.copy_chat("personal",i,0,c,1,[1],"Wrong")):
        with pytest.raises(HistoryError): call()
    assert p.read("personal",i)["revision"]==0
    assert p.read("personal",i)["items"]==[]


@pytest.mark.parametrize("name",[""," a","x\n","x"*129,None])
def test_invalid_names(profiles,name):
    with pytest.raises(HistoryError): ProjectStore(profiles).create("personal",name)


def test_capacity_rolls_back_revision(profiles,monkeypatch):
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    monkeypatch.setattr("goreecloud_ai.projects.MAX_PROJECTS",1)
    monkeypatch.setattr("goreecloud_ai.projects.MAX_ITEMS",1)
    i=p.create("personal","Project")
    with pytest.raises(HistoryError): p.create("personal","Other")
    source=l.add("personal","Prompt","Body")
    p.copy_prompt("personal",i,0,source,0)
    with pytest.raises(HistoryError): p.copy_prompt("personal",i,1,source,0)
    assert p.read("personal",i)["revision"]==1
    j=p.create("goreecloud","Other")
    assert p.read("goreecloud",j)["revision"]==0


def test_byte_limit_rolls_back(profiles,monkeypatch):
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Project"); source=l.add("personal","Prompt","Body")
    monkeypatch.setattr("goreecloud_ai.projects.MAX_PROJECT_BYTES",1)
    with pytest.raises(HistoryError): p.copy_prompt("personal",i,0,source,0)
    assert p.read("personal",i)["revision"]==0


def test_cli_copy_and_read_no_transport(profiles,capsys):
    args=["--state-dir",str(profiles.root)]
    source=PromptLibrary(profiles).add("personal","Prompt","Body")
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(args+["project-create","--id","personal","--name","Research"])==0
        i=capsys.readouterr().out.strip()
        assert main(args+["project-copy-prompt","--id","personal","--project",i,"--revision","0","--prompt-id",source,"--source-revision","0"])==0
        item=capsys.readouterr().out.strip()
        assert main(args+["project-item-show","--id","personal","--project",i,"--item",item])==0
        assert json.loads(capsys.readouterr().out)["copy"]["body"]=="Body"
        conn.assert_not_called()


def test_stale_chat_source_and_wrong_project_copy(profiles):
    p=ProjectStore(profiles); h=HistoryStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Project")
    j=p.create("goreecloud","Other")
    c=h.create("personal"); h.append("personal",c,0,"q","a")
    h.append("personal",c,1,"new","answer")
    prompt=l.add("personal","Prompt","Body")
    with pytest.raises(HistoryError): p.copy_chat("personal",i,0,c,1,[1],"Stale")
    with pytest.raises(HistoryError): p.copy_prompt("personal",j,0,prompt,0)
    assert p.read("personal",i)["items"]==[]
    assert p.read("goreecloud",j)["items"]==[]


def test_project_copy_capacity_aggregate(profiles,monkeypatch):
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Project"); source=l.add("personal","Prompt","Body")
    size=len(l.export("personal",source,0).encode())
    monkeypatch.setattr("goreecloud_ai.projects.MAX_PROJECT_BYTES",size*2-1)
    p.copy_prompt("personal",i,0,source,0)
    with pytest.raises(HistoryError): p.copy_prompt("personal",i,1,source,0)
    assert p.read("personal",i)["revision"]==1
    assert len(p.read("personal",i)["items"])==1
