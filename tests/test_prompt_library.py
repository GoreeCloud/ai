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

def test_organization_scoped_revision_and_search(profiles):
    p=PromptLibrary(profiles)
    i=p.add("personal","Research","Find Straße information")
    j=p.add("personal","Other","Another prompt")
    k=p.add("goreecloud","Research","Find Straße information")
    p.organize("personal",i,0,collection="Learning",tags=["German","Research"],favorite=True)
    expected=[{"id":i,"title":"Research","revision":1,"collection":"Learning","tags":["German","Research"],"favorite":True}]
    assert PromptLibrary(profiles).browse("personal",query="STRASSE",collection="learning",tag="GERMAN",favorites_only=True)==expected
    assert p.browse("goreecloud",favorites_only=True)==[]
    assert p.browse("personal",query="No match")==[]
    assert p.browse("personal",query="another")[0]["id"]==j
    assert p.browse("goreecloud")[0]["id"]==k
    with pytest.raises(HistoryError): p.organize("goreecloud",i,1,favorite=True)
    with pytest.raises(HistoryError): p.organize("personal",i,0)
    with pytest.raises(HistoryError): p.export("personal",i,0)
    p.edit("personal",i,1,"New","Updated")
    assert p.browse("personal",favorites_only=True)[0]["revision"]==2
    assert set(json.loads(p.export("personal",i,2)))=={"format","version","title","body"}
    p.remove("personal",i,2)
    with p.history._db() as db:
        assert db.execute("SELECT COUNT(*) FROM prompt_organization").fetchone()[0]==0

@pytest.mark.parametrize("kwargs",[{"collection":"x"*81},{"tags":["a","A"]},{"tags":["a\n"]},{"tags":["a"]*13},{"favorite":1},{"collection":None}])
def test_invalid_organization_no_revision_change(profiles,kwargs):
    p=PromptLibrary(profiles); i=p.add("personal","Prompt","Body")
    with pytest.raises(HistoryError): p.organize("personal",i,0,**kwargs)
    assert p.get("personal",i)["revision"]==0

def test_organization_cli(profiles,capsys):
    p=PromptLibrary(profiles); i=p.add("personal","Prompt","Reusable body")
    args=["--state-dir",str(profiles.root)]
    assert main(args+["prompt-organize","--id","personal","--prompt-id",i,"--revision","0","--collection","Work","--tag","Draft","--favorite"])==0
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"reusable\n"))):
        assert main(args+["prompt-browse","--id","personal","--search","--favorites"])==0
    assert json.loads(capsys.readouterr().out)[0]["collection"]=="Work"

def test_chat_copy_import_new_independent_conversation(profiles,capsys):
    from goreecloud_ai.history import HistoryStore
    h=HistoryStore(profiles); i=h.create("personal")
    h.append("personal",i,0,"Question","Answer",requested_model="fixture",model_alias="default")
    h.append("personal",i,1,"Other","Other answer")
    raw=h.share_copy("personal",i,2,[1]).encode()
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(raw))),patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(["--state-dir",str(profiles.root),"history-import-copy","--id","goreecloud"])==0
        conn.assert_not_called()
    j=capsys.readouterr().out.strip()
    assert i!=j
    assert h.read_records("goreecloud",j)==(1,[{"sequence":1,"user":"Question","assistant":"Answer","model_provenance":None}])
    h.append("goreecloud",j,1,"New","New answer")
    assert h.read("personal",i)==(2,[("Question","Answer"),("Other","Other answer")])
    with pytest.raises(HistoryError): h.read("personal",j)

@pytest.mark.parametrize("raw",[b"{}",b'{"format":"goreecloud-ai-chat-copy","version":1,"turns":[]}',b'{"format":"goreecloud-ai-chat-copy","version":true,"turns":[{"user":"q","assistant":"a"}]}',b'{"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":"q","assistant":"a"},{"user":"","assistant":"invalid"}]}',b'{"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":"q","assistant":"a","model":"x"}]}',b'{"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":"q","user":"other","assistant":"a"}]}'])
def test_invalid_chat_copy_no_partial_import(profiles,raw):
    from goreecloud_ai.history import HistoryStore
    h=HistoryStore(profiles)
    with pytest.raises(HistoryError): h.import_chat_copy("personal",raw)
    assert h.list("personal")==[]

def test_legacy_prompt_table_defaults(profiles):
    p=PromptLibrary(profiles)
    i="a"*32
    with p.history._db() as db:
        db.execute("CREATE TABLE saved_prompts (account TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(account,id))")
        db.execute("INSERT INTO saved_prompts VALUES(?,?,?,?,?)",("personal",i,"Legacy","Body",3))
    assert p.browse("personal")==[{"id":i,"title":"Legacy","revision":3,"collection":"","tags":[],"favorite":False}]
    p.organize("personal",i,3,collection="Archive")
    assert p.get("personal",i)["body"]=="Body"
    assert p.get("personal",i)["revision"]==4

@pytest.mark.parametrize("turns",[[{"user":"x"*32769,"assistant":"a"}],[{"user":"q","assistant":"x"*(1024*1024+1)}],[{"user":"q","assistant":"a"}]*21,[{"user":"q","assistant":"x"*(1024*1024)}]*4])
def test_chat_copy_import_bounds(profiles,turns):
    from goreecloud_ai.history import HistoryStore
    h=HistoryStore(profiles)
    raw=json.dumps({"format":"goreecloud-ai-chat-copy","version":1,"turns":turns}).encode()
    with pytest.raises(HistoryError): h.import_chat_copy("personal",raw)
    assert h.list("personal")==[]
