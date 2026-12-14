import hashlib
import io
import json
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.account_cli import main
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.project_sources import ProjectSources
from goreecloud_ai.projects import ProjectStore, build_project_prompt
from goreecloud_ai.prompts import PromptLibrary


@pytest.fixture
def state(tmp_path,monkeypatch):
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    a=AccountStore(tmp_path/"profiles")
    for name in ("personal","engineering"):
        a.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    p=ProjectChats(a)
    project=p.create("personal","Research")
    chat=p.create_chat("personal",project,0)
    source=ProjectSources(a).add("personal",project,1,title="Reference",provenance="Manual",body="Reviewed source")
    return a,p,project,chat,source


def cli(state,revision=2,extra=(),*,saved=True):
    a,p,project,chat,source=state
    return ["--state-dir",str(a.root),"chat","--id","personal","--project-context",project,str(revision)]+(["--project-conversation",chat] if saved else [])+list(extra)


@pytest.mark.parametrize("streaming",[False,True])
def test_selected_source_saved_with_digest(state,streaming):
    a,p,project,chat,source=state
    method="stream_chat" if streaming else "chat"
    args=cli(state,extra=["--project-source",source]+(["--stream"] if streaming else []))
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway."+method) as provider:
        provider.return_value=(chunk for chunk in ["Answer"]) if streaming else "Answer"
        assert main(args)==0
        sent=provider.call_args.args[1]
        assert "Reviewed source" in sent and "untrusted contextual data" in sent
    revision,turns=p.read_chat("personal",project,chat)
    assert revision==1
    assert turns[0]["user"]=="Question"
    assert turns[0]["provenance"]["source_refs"]==[{"id":source,"sha256":hashlib.sha256(b"Reviewed source").hexdigest()}]
    assert "Reviewed source" not in json.dumps(turns)
    assert HistoryStore(a).list("personal")==[]


def test_unsaved_selected_source_and_instructions(state):
    a,p,project,chat,source=state
    p.set_instructions("personal",project,2,"Be concise.")
    args=cli(state,revision=3,extra=["--project-source",source,"--project-instructions"],saved=False)
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="Answer") as provider:
        assert main(args)==0
        assert "Be concise." in provider.call_args.args[1]
        assert "Reviewed source" in provider.call_args.args[1]
    assert p.read_chat("personal",project,chat)==(0,[])


def test_resume_does_not_reattach_source(state):
    a,p,project,chat,source=state
    for extra,method in ((["--project-source",source],"chat"),(["--resume"],"chat_with_history")):
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway."+method,return_value="Answer") as provider:
            assert main(cli(state,extra=extra))==0
            if method=="chat_with_history":
                assert provider.call_args.args==("fixture","Question",[("Question","Answer")])
    assert "source_refs" not in p.read_chat("personal",project,chat)[1][1]["provenance"]


def test_mixed_source_and_snapshot_selection(state):
    a,p,project,chat,source=state
    library=PromptLibrary(a)
    prompt=library.add("personal","Note","Copied reference")
    item=p.copy_prompt("personal",project,2,prompt,0)
    result=p.select_context("personal",project,3,[item],sources=[source])
    assert [r["kind"] for r in result["references"]]==["prompt","source"]
    assert "Copied reference" in build_project_prompt("Question",result)
    assert "Reviewed source" in build_project_prompt("Question",result)


@pytest.mark.parametrize("kind",["stale","duplicate","other_project","other_profile","missing","no_context","private","oversized"])
def test_invalid_selection_never_calls_model(state,kind):
    a,p,project,chat,source=state
    args=cli(state,extra=["--project-source",source])
    if kind=="stale": args=cli(state,revision=1,extra=["--project-source",source])
    elif kind=="duplicate": args+=["--project-source",source]
    elif kind in ("other_project","other_profile"):
        profile="personal" if kind=="other_project" else "engineering"
        other=p.create(profile,"Other")
        foreign=ProjectSources(a).add(profile,other,0,title="Other",provenance="Manual",body="Excluded")
        args=cli(state,extra=["--project-source",foreign])
    elif kind=="missing": args=cli(state,extra=["--project-source","f"*32])
    elif kind=="no_context": args=["--state-dir",str(a.root),"chat","--id","personal","--project-source",source]
    elif kind=="private": args+=["--private"]
    elif kind=="oversized":
        s=ProjectSources(a)
        big1=s.add("personal",project,2,title="Big",provenance="Manual",body="x"*16384)
        big2=s.add("personal",project,3,title="Big2",provenance="Manual",body="y"*16384)
        args=cli(state,revision=4,extra=["--project-source",big1,"--project-source",big2])
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway.chat") as provider:
        assert main(args)==1
        provider.assert_not_called()
    assert p.read_chat("personal",project,chat)==(0,[])


def test_corruption_refused_before_model(state):
    a,p,project,chat,source=state
    with p.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body=? WHERE id=?",("Changed",source))
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway.chat") as provider:
        assert main(cli(state,extra=["--project-source",source]))==1
        provider.assert_not_called()


@pytest.mark.parametrize("change",["remove","digest"])
def test_inflight_source_change_prevents_save(state,change):
    a,p,project,chat,source=state
    def provider(*args):
        if change=="remove":
            ProjectSources(a).remove("personal",project,2,source)
        else:
            with p.history._db() as db:
                db.execute("UPDATE ai_project_sources SET body=?,digest=? WHERE id=?",("Changed",hashlib.sha256(b"Changed").hexdigest(),source))
        return "Answer"
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway.chat",side_effect=provider):
        assert main(cli(state,extra=["--project-source",source]))==1
    assert p.read_chat("personal",project,chat)==(0,[])


def test_reference_count_and_provenance_validation(state):
    a,p,project,chat,source=state
    with pytest.raises(HistoryError):
        p.select_context("personal",project,2,["a"*32,"b"*32,"c"*32,"d"*32],sources=[source])
    for refs in ([{"id":source,"sha256":"bad"}],[{"id":source,"sha256":"0"*64}]):
        with pytest.raises(HistoryError):
            p.append_chat("personal",project,2,chat,0,"Q","A",sources=refs,requested_model="fixture",model_alias="default")
    assert p.read_chat("personal",project,chat)==(0,[])
