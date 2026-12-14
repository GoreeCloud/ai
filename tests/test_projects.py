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


def test_project_instructions_legacy_revision_and_clear(profiles):
    p=ProjectStore(profiles); i=p.create("personal","Project")
    assert p.instructions("personal",i)=={"revision":0,"instructions":""}
    p.set_instructions("personal",i,0,"Use concise wording.")
    assert ProjectStore(profiles).instructions("personal",i)=={"revision":1,"instructions":"Use concise wording."}
    for account,revision in (("goreecloud",1),("personal",0)):
        with pytest.raises(HistoryError): p.set_instructions(account,i,revision,"Changed")
    with pytest.raises(HistoryError): p.instructions("goreecloud",i)
    p.set_instructions("personal",i,1,"")
    assert p.instructions("personal",i)=={"revision":2,"instructions":""}


@pytest.mark.parametrize("body",["   ","x"*4097,None,"\ud800"])
def test_instruction_bounds(profiles,body):
    p=ProjectStore(profiles); i=p.create("personal","Project")
    with pytest.raises(HistoryError): p.set_instructions("personal",i,0,body)
    assert p.read("personal",i)["revision"]==0


def test_explicit_context_selection(profiles):
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Project"); source=l.add("personal","Selected","Reference")
    other=l.add("personal","Unrelated","Excluded")
    a=p.copy_prompt("personal",i,0,source,0)
    b=p.copy_prompt("personal",i,1,other,0)
    p.set_instructions("personal",i,2,"Use short sentences")
    assert p.select_context("personal",i,3,[a])=={"instructions":"","references":[{"kind":"prompt","copy":{"format":"goreecloud-ai-prompt-copy","version":1,"title":"Selected","body":"Reference"}}]}
    assert p.select_context("personal",i,3,include_instructions=True)=={"instructions":"Use short sentences","references":[]}
    j=p.create("personal","Other")
    for fn in (lambda:p.select_context("goreecloud",i,3,[a]),lambda:p.select_context("personal",j,0,[a]),lambda:p.select_context("personal",i,2,[a]),lambda:p.select_context("personal",i,3,[a,a]),lambda:p.select_context("personal",i,3),lambda:p.select_context("personal",i,3,[a]*5)):
        with pytest.raises(HistoryError): fn()
    p.remove_item("personal",i,3,b)
    with pytest.raises(HistoryError): p.select_context("personal",i,4,[b])


def test_combined_context_limit(profiles):
    from goreecloud_ai.projects import build_project_prompt
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Project"); source=l.add("personal","Large","x"*32768)
    a=p.copy_prompt("personal",i,0,source,0)
    with pytest.raises(HistoryError): p.select_context("personal",i,1,[a])
    with pytest.raises(HistoryError): build_project_prompt("x"*32768,{"instructions":"a","references":[]})


def test_instructions_cli(profiles,capsys):
    import io
    p=ProjectStore(profiles); i=p.create("personal","Project")
    args=["--state-dir",str(profiles.root)]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Be brief."))):
        assert main(args+["project-instructions-set","--id","personal","--project",i,"--revision","0"])==0
    assert main(args+["project-instructions-show","--id","personal","--project",i])==0
    assert json.loads(capsys.readouterr().out)=={"revision":1,"instructions":"Be brief."}
    assert main(args+["project-instructions-clear","--id","personal","--project",i,"--revision","1"])==0
    assert p.instructions("personal",i)["instructions"]==""


@pytest.mark.parametrize("streaming",[False,True])
def test_project_chat_explicit_context_no_persistence(profiles,monkeypatch,streaming):
    import io
    from goreecloud_ai.memory import MemoryStore
    p=ProjectStore(profiles); l=PromptLibrary(profiles)
    i=p.create("personal","Project"); source=l.add("personal","Selected","Selected reference")
    a=p.copy_prompt("personal",i,0,source,0)
    p.set_instructions("personal",i,1,"Be concise.")
    l.add("personal","Private","PRIVATE_NOT_SELECTED")
    MemoryStore(profiles).add("personal","preference","PRIVATE_MEMORY")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    args=["--state-dir",str(profiles.root),"chat","--id","personal","--project-context",i,"2","--project-item",a,"--project-instructions"]
    method="stream_chat" if streaming else "chat"
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway."+method) as call:
        call.return_value=(x for x in ["Answer"]) if streaming else "Answer"
        assert main(args+(["--stream"] if streaming else []))==0
        model,prompt=call.call_args.args
        assert model=="fixture"
        assert "Be concise." in prompt and "Selected reference" in prompt and "Question" in prompt
        assert "PRIVATE_NOT_SELECTED" not in prompt and "PRIVATE_MEMORY" not in prompt
        assert i not in prompt and a not in prompt
    assert HistoryStore(profiles).list("personal")==[]


def test_project_chat_incompatible_modes_fail_closed(profiles,monkeypatch):
    import io
    p=ProjectStore(profiles); i=p.create("personal","Project")
    p.set_instructions("personal",i,0,"Be brief.")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    args=["--state-dir",str(profiles.root),"chat","--id","personal"]
    selection=["--project-context",i,"1","--project-instructions"]
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        for extra in (selection+["--private"],selection+["--conversation","a"*32],selection+["--use-memory","a"*32,"0"],["--project-instructions"]):
            assert main(args+extra)==1
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))):
            assert main(args+["--project-context",i,"0","--project-instructions"])==1
        conn.assert_not_called()
