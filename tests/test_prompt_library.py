import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account,AccountStore
from goreecloud_ai.history import HistoryError
from goreecloud_ai.prompts import PromptLibrary
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_library_scope_reopen_and_revision(profiles):
    p=PromptLibrary(profiles)
    i=p.add("personal","Writing","Draft a note.")
    assert PromptLibrary(profiles).get("personal",i)["body"]=="Draft a note."
    assert p.list("goreecloud")==[]
    for fn in (lambda:p.get("goreecloud",i),lambda:p.edit("goreecloud",i,0,"A","B"),lambda:p.remove("goreecloud",i,0),lambda:p.export("goreecloud",i,0)):
        with pytest.raises(HistoryError): fn()
    p.edit("personal",i,0,"Writing","Draft a letter.")
    for fn in (lambda:p.edit("personal",i,0,"A","B"),lambda:p.remove("personal",i,0),lambda:p.export("personal",i,0)):
        with pytest.raises(HistoryError): fn()
    assert p.list("personal")==[{"id":i,"title":"Writing","revision":1}]
    p.remove("personal",i,1)
    assert p.list("personal")==[]

def test_portable_copy_independent_and_minimized(profiles):
    p=PromptLibrary(profiles)
    i=p.add("personal","Review","Review this text.")
    raw=p.export("personal",i,0)
    assert json.loads(raw)=={"format":"goreecloud-ai-prompt-copy","version":1,"title":"Review","body":"Review this text."}
    j=p.import_copy("goreecloud",raw.encode())
    assert i!=j
    p.remove("personal",i,0)
    assert p.get("goreecloud",j)["body"]=="Review this text."

@pytest.mark.parametrize("title,body",[("","x"),("a\n","x"),("a",""),("a","x"*32769),("a"*129,"x")])
def test_invalid_prompt(profiles,title,body):
    with pytest.raises(HistoryError): PromptLibrary(profiles).add("personal",title,body)

@pytest.mark.parametrize("raw",[b"{}",b'{"version":1,"version":1}',b'{"format":"goreecloud-ai-prompt-copy","version":true,"title":"a","body":"b"}',b'{"format":"goreecloud-ai-prompt-copy","version":1,"title":"a","body":"b","account":"personal"}'])
def test_invalid_copy(profiles,raw):
    with pytest.raises(HistoryError): PromptLibrary(profiles).import_copy("personal",raw)
    assert PromptLibrary(profiles).list("personal")==[]

def test_cli_explicit_copy_no_model_request(profiles,capsys):
    args=["--state-dir",str(profiles.root)]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"Reusable text"))),patch("goreecloud_ai.gateway.http.client.HTTPConnection") as transport:
        assert main(args+["prompt-add","--id","personal","--title","Draft"])==0
        i=capsys.readouterr().out.strip()
        assert main(args+["prompt-export","--id","personal","--prompt-id",i,"--revision","0"])==0
        raw=capsys.readouterr().out.encode()
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(raw))):
            assert main(args+["prompt-import","--id","goreecloud"])==0
        j=capsys.readouterr().out.strip()
        assert PromptLibrary(profiles).get("goreecloud",j)["body"]=="Reusable text"
        transport.assert_not_called()

def test_selected_chat_copy_minimized_and_revision_checked(profiles):
    from goreecloud_ai.history import HistoryStore
    h=HistoryStore(profiles)
    i=h.create("personal")
    h.append("personal",i,0,"shared","answer",requested_model="fixture",model_alias="default")
    h.append("personal",i,1,"private unrelated","private answer")
    h.append("personal",i,2,"other selected","response")
    expected={"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":"shared","assistant":"answer"},{"user":"other selected","assistant":"response"}]}
    assert json.loads(h.share_copy("personal",i,3,[3,1]))==expected
    for account,revision,turns in (("goreecloud",3,[1]),("personal",2,[1]),("personal",3,[1,1]),("personal",3,[4]),("personal",3,[]),("personal",3,[True])):
        with pytest.raises(HistoryError): h.share_copy(account,i,revision,turns)
    assert h.read("personal",i)[0]==3

def test_chat_copy_cli(profiles,capsys):
    from goreecloud_ai.history import HistoryStore
    h=HistoryStore(profiles); i=h.create("personal")
    h.append("personal",i,0,"question","answer")
    assert main(["--state-dir",str(profiles.root),"history-share-copy","--id","personal","--conversation",i,"--revision","1","--turn","1"])==0
    assert json.loads(capsys.readouterr().out)["turns"]==[{"user":"question","assistant":"answer"}]
