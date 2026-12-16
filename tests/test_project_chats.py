import io
import json
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.account_cli import main
from goreecloud_ai.history import HistoryStore, HistoryError
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.prompts import PromptLibrary
from goreecloud_ai.gateway import GatewayError


@pytest.fixture
def workspace(tmp_path,monkeypatch):
    a=AccountStore(tmp_path/"profiles")
    for name in ("personal","goreecloud"):
        a.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    p=ProjectChats(a)
    project=p.create("personal","Research")
    chat=p.create_chat("personal",project,0)
    return a,p,project,chat


def append(p,project,chat,rev=0,project_rev=1,**kw):
    p.append_chat("personal",project,project_rev,chat,rev,"Question","Answer",requested_model="fixture",model_alias="default",**kw)


def test_separate_history_scope(workspace):
    a,p,project,chat=workspace
    append(p,project,chat)
    assert p.list_chats("personal",project)==[{"id":chat,"revision":1}]
    assert HistoryStore(a).list("personal")==[]
    with pytest.raises(HistoryError): HistoryStore(a).read("personal",chat)
    other=p.create("personal","Other")
    for account,identifier in (("goreecloud",project),("personal",other)):
        with pytest.raises(HistoryError): p.read_chat(account,identifier,chat)
    assert p.read_chat("personal",project,chat)[1][0]["provenance"]["requested_model"]=="fixture"


def test_stale_revisions_and_capacity(workspace,monkeypatch):
    a,p,project,chat=workspace
    append(p,project,chat)
    with pytest.raises(HistoryError): append(p,project,chat)
    p.rename("personal",project,1,"Renamed")
    with pytest.raises(HistoryError): append(p,project,chat,1,1)
    monkeypatch.setattr("goreecloud_ai.project_chats.MAX_CHAT_BYTES",1)
    with pytest.raises(HistoryError): append(p,project,chat,1,2)
    assert p.read_chat("personal",project,chat)[0]==1


def test_creation_capacity(workspace,monkeypatch):
    _,p,project,chat=workspace
    monkeypatch.setattr("goreecloud_ai.project_chats.MAX_CHATS",1)
    with pytest.raises(HistoryError): p.create_chat("personal",project,1)
    assert p.read("personal",project)["revision"]==1


@pytest.mark.parametrize("streaming",[False,True])
def test_cli_persistent_project_context(workspace,streaming):
    a,p,project,chat=workspace
    library=PromptLibrary(a)
    source=library.add("personal","Reference","Selected project reference")
    item=p.copy_prompt("personal",project,1,source,0)
    p.set_instructions("personal",project,2,"Be concise.")
    args=["--state-dir",str(a.root),"chat","--id","personal","--project-context",project,"3","--project-conversation",chat,"--project-item",item,"--project-instructions"]
    method="stream_chat" if streaming else "chat"
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway."+method) as provider:
        provider.return_value=(x for x in ["Answer"]) if streaming else "Answer"
        assert main(args+(["--stream"] if streaming else []))==0
        assert "Selected project reference" in provider.call_args.args[1]
    rev,records=p.read_chat("personal",project,chat)
    assert rev==1
    assert records==[{"sequence":1,"user":"Question","assistant":"Answer","provenance":{"project_revision":3,"item_ids":[item],"instructions_included":True,"requested_model":"fixture","model_alias":"default"}}]
    assert HistoryStore(a).list("personal")==[]


def test_resume_only_project_history(workspace):
    a,p,project,chat=workspace
    append(p,project,chat)
    h=HistoryStore(a); personal=h.create("personal")
    h.append("personal",personal,0,"Private","Private answer")
    args=["--state-dir",str(a.root),"chat","--id","personal","--project-context",project,"1","--project-conversation",chat,"--resume"]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Follow up"))),patch("goreecloud_ai.gateway.ModelGateway.chat_with_history",return_value="New answer") as provider:
        assert main(args)==0
        assert provider.call_args.args==("fixture","Follow up",[("Question","Answer")])
    assert p.read_chat("personal",project,chat)[0]==2
    assert h.read("personal",personal)[0]==1


def test_interrupted_and_stale_project_streams(workspace):
    a,p,project,chat=workspace
    args=["--state-dir",str(a.root),"chat","--id","personal","--project-context",project,"1","--project-conversation",chat,"--stream"]
    def interrupted():
        yield "Partial"
        raise GatewayError("Incomplete")
    def changed():
        yield "Answer"
        p.rename("personal",project,1,"Changed")
    for stream in (interrupted,changed):
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway.stream_chat",return_value=stream()):
            assert main(args)==1
        assert p.read_chat("personal",project,chat)==(0,[])


def test_project_chat_commands(workspace,capsys):
    a,p,project,chat=workspace
    base=["--state-dir",str(a.root)]
    assert main(base+["project-chat-create","--id","personal","--project",project,"--revision","1"])==0
    new=capsys.readouterr().out.strip()
    assert main(base+["project-chat-list","--id","personal","--project",project])==0
    assert {x["id"] for x in json.loads(capsys.readouterr().out)}=={chat,new}
    assert main(base+["project-chat-show","--id","personal","--project",project,"--project-conversation",new])==0
    assert json.loads(capsys.readouterr().out)=={"revision":0,"turns":[]}


def test_chat_revision_conflict_after_stream(workspace):
    a,p,project,chat=workspace
    args=["--state-dir",str(a.root),"chat","--id","personal","--project-context",project,"1","--project-conversation",chat,"--stream"]
    def concurrent():
        yield "Answer"
        append(p,project,chat)
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Question"))),patch("goreecloud_ai.gateway.ModelGateway.stream_chat",return_value=concurrent()):
        assert main(args)==1
    assert p.read_chat("personal",project,chat)[0]==1


def test_project_turn_capacity(workspace,monkeypatch):
    _,p,project,chat=workspace
    monkeypatch.setattr("goreecloud_ai.project_chats.MAX_TURNS",1)
    append(p,project,chat)
    with pytest.raises(HistoryError): append(p,project,chat,1)
    assert p.read_chat("personal",project,chat)[0]==1


def test_cli_project_chat_selected_copy_roundtrip(workspace, capsys, monkeypatch):
    a, p, project, chat = workspace
    for i in range(3):
        p.append_chat("personal", project, 1, chat, i, f"Question {i}", f"Answer {i}",
                      requested_model="fixture", model_alias="default")
    base = ["--state-dir", str(a.root)]
    export = ["project-chat-share-copy", "--id", "personal", "--project", project,
              "--project-conversation", chat, "--revision", "1", "--conversation-revision", "3",
              "--turn", "3", "--turn", "1"]
    with patch("goreecloud_ai.gateway.ModelGateway.chat") as inference:
        assert main(base + export) == 0
        raw = capsys.readouterr().out
        assert json.loads(raw) == {"format": "goreecloud-ai-chat-copy", "version": 1,
                                   "turns": [{"user": "Question 0", "assistant": "Answer 0"},
                                             {"user": "Question 2", "assistant": "Answer 2"}]}
        assert HistoryStore(a).list("goreecloud") == []
        monkeypatch.setattr("goreecloud_ai.account_cli.sys.stdin", io.TextIOWrapper(io.BytesIO(raw.encode())))
        assert main(base + ["history-import-copy", "--id", "goreecloud"]) == 0
        received = capsys.readouterr().out.strip()
        inference.assert_not_called()
    assert HistoryStore(a).read("goreecloud", received) == (
        2, [("Question 0", "Answer 0"), ("Question 2", "Answer 2")])
    assert p.read_chat("personal", project, chat)[0] == 3


def test_project_copy_rejects_wrong_scope_and_stale_revisions(workspace):
    _, p, project, chat = workspace
    append(p, project, chat)
    other_project = p.create("personal", "Other")
    for profile, workspace_id, project_rev, chat_rev in (
        ("goreecloud", project, 1, 1),
        ("personal", other_project, 0, 1),
        ("personal", project, 0, 1),
        ("personal", project, 1, 2),
    ):
        with pytest.raises(HistoryError):
            p.share_project_copy(profile, workspace_id, project_rev, chat, chat_rev, [1])
    assert p.read_chat("personal", project, chat)[0] == 1


@pytest.mark.parametrize("selection", [[], [1, 1], [True], [0], [2], list(range(1, 22))])
def test_project_copy_rejects_invalid_selection(workspace, selection):
    _, p, project, chat = workspace
    append(p, project, chat)
    with pytest.raises(HistoryError, match="distinct complete turns"):
        p.share_project_copy("personal", project, 1, chat, 1, selection)


@pytest.mark.parametrize("bound", ["MAX_PORTABLE_TEXT_BYTES", "MAX_EXPORT_BYTES"])
def test_project_copy_uses_shared_byte_limits(workspace, monkeypatch, bound):
    _, p, project, chat = workspace
    append(p, project, chat)
    monkeypatch.setattr("goreecloud_ai.history." + bound, 1)
    with pytest.raises(HistoryError, match="copy exceeds"):
        p.share_project_copy("personal", project, 1, chat, 1, [1])
