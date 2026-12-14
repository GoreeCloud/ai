import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_policy_defaults_scoped_persistent(profiles):
    m=MemoryStore(profiles)
    assert not any(m.context_policy("personal").values())
    i=m.add("personal","preference","fixture")
    with pytest.raises(HistoryError):
        m.select_context("personal",[(i,0)])
    m.set_context_policy("personal","preference",True)
    assert MemoryStore(profiles).context_policy("personal")["preference"]
    assert not MemoryStore(profiles).context_policy("goreecloud")["preference"]
    assert m.select_context("personal",[(i,0)])==[{"kind":"preference","content":"fixture"}]
    m.set_context_policy("personal","preference",False)
    with pytest.raises(HistoryError):
        m.select_context("personal",[(i,0)])
    assert m.list("personal")[0]["id"]==i

def test_selection_boundaries(profiles):
    now=[1000000]
    m=MemoryStore(profiles,clock=lambda:now[0])
    i=m.add("personal","semantic","first",expires_in_days=1)
    j=m.add("goreecloud","semantic","other")
    m.set_context_policy("personal","semantic",True)
    m.set_context_policy("goreecloud","semantic",True)
    for selections in ([(j,0)],[(i,1)],[(i,0),(i,0)],[],[(i,0)]*5):
        with pytest.raises(HistoryError):
            m.select_context("personal",selections)
    m.edit("personal",i,0,"semantic","changed")
    with pytest.raises(HistoryError):
        m.select_context("personal",[(i,0)])
    now[0]+=86400
    with pytest.raises(HistoryError):
        m.select_context("personal",[(i,1)])

def test_cli_policy_and_selected_request(profiles,capsys,monkeypatch):
    m=MemoryStore(profiles)
    i=m.add("personal","instruction","synthetic reference")
    m.add("personal","instruction","unselected")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    args=["--state-dir",str(profiles.root)]
    assert main(args+["memory-policy-set","--id","personal","--kind","instruction","--context","allow"])==0
    assert main(args+["memory-policy","--id","personal"])==0
    assert json.loads(capsys.readouterr().out)["instruction"] is True
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"current question"))),patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="answer") as chat:
        assert main(args+["chat","--id","personal","--use-memory",i,"0"])==0
        payload=chat.call_args.args[1]
        assert json.loads(payload.split("\n",1)[1])=={"saved_memory_references":[{"kind":"instruction","content":"synthetic reference"}],"current_request":"current question"}
        assert "unselected" not in payload

@pytest.mark.parametrize("flags",[["--private","--conversation","x"],["--private","--use-memory","a"*32,"0"],["--conversation","x","--use-memory","a"*32,"0"]])
def test_disallowed_mode_combinations(profiles,flags,monkeypatch):
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    with patch("goreecloud_ai.gateway.ModelGateway.chat") as chat:
        assert main(["--state-dir",str(profiles.root),"chat","--id","personal"]+flags)==1
        chat.assert_not_called()

def test_private_does_not_read_memory(profiles,monkeypatch):
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"question"))),patch("goreecloud_ai.account_cli.MemoryStore.select_context") as select,patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="answer") as chat:
        assert main(["--state-dir",str(profiles.root),"chat","--id","personal","--private"])==0
        select.assert_not_called()
        assert chat.call_args.args==("fixture","question")

def test_memory_context_uses_only_user_role_and_size_limit(profiles,monkeypatch):
    m=MemoryStore(profiles)
    i=m.add("personal","semantic","synthetic reference")
    m.set_context_policy("personal","semantic",True)
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    args=["--state-dir",str(profiles.root),"chat","--id","personal","--use-memory",i,"0"]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"question"))),patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        r=conn.return_value.getresponse.return_value
        r.status=200
        r.read.return_value=b'{"choices":[{"message":{"content":"fixture answer"}}]}'
        assert main(args)==0
        body=json.loads(conn.return_value.request.call_args.kwargs["body"])
        assert len(body["messages"])==1 and body["messages"][0]["role"]=="user"
        assert "synthetic reference" in body["messages"][0]["content"]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"x"*32768))),patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(args)==1
        conn.assert_not_called()

def test_unavailable_selection_never_reaches_gateway(profiles,monkeypatch):
    m=MemoryStore(profiles)
    i=m.add("personal","semantic","fixture")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"question"))),patch("goreecloud_ai.gateway.ModelGateway.chat") as chat:
        assert main(["--state-dir",str(profiles.root),"chat","--id","personal","--use-memory",i,"0"])==1
        chat.assert_not_called()
