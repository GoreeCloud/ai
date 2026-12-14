import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.gateway import ModelGateway, GatewayError, MAX_PROMPT_BYTES, MAX_CONTEXT_TURNS
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryStore
from goreecloud_ai.account_cli import main

def captured_request(turns, prompt="next"):
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        response = conn.return_value.getresponse.return_value
        response.status = 200
        response.read.return_value = b'{"choices":[{"message":{"content":"reply"}}]}'
        assert ModelGateway("http://127.0.0.1:8080","fixture").chat_with_history("fixture",prompt,turns) == "reply"
        return json.loads(conn.return_value.request.call_args.kwargs["body"])["messages"]

def test_order_and_roles():
    assert captured_request([("first","answer"),("second","reply")]) == [
        {"role":"user","content":"first"},{"role":"assistant","content":"answer"},
        {"role":"user","content":"second"},{"role":"assistant","content":"reply"},
        {"role":"user","content":"next"}]

def test_byte_budget_preserves_contiguous_suffix():
    messages=captured_request([("old","old answer"),("too big","é"*MAX_PROMPT_BYTES),("recent","answer")])
    assert [m["content"] for m in messages] == ["recent","answer","next"]
    assert captured_request([("old","answer")], "x"*MAX_PROMPT_BYTES) == [{"role":"user","content":"x"*MAX_PROMPT_BYTES}]

@pytest.mark.parametrize("turns",[[(1,"x")],[("x",3)],[("x",)], [("x","y")]*(MAX_CONTEXT_TURNS+1)])
def test_invalid_context(turns):
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        with pytest.raises(GatewayError):
            ModelGateway("http://127.0.0.1:8080","fixture").chat_with_history("fixture","next",turns)
        conn.assert_not_called()

def test_cli_context_scoped_and_explicit(tmp_path,monkeypatch):
    accounts=AccountStore(tmp_path/"profiles")
    for name in ("personal","goreecloud"):
        accounts.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    history=HistoryStore(accounts)
    p=history.create("personal")
    w=history.create("goreecloud")
    for i in range(10):
        history.append("personal",p,i,f"personal {i}",f"reply {i}")
    history.append("goreecloud",w,0,"work","work answer")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    args=["--state-dir",str(accounts.root),"chat","--id","personal"]
    def run(extra):
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"new"))):
            return main(args+extra)
    with patch("goreecloud_ai.gateway.ModelGateway.chat_with_history",return_value="reply") as send:
        assert run(["--resume"])==1
        assert run(["--resume","--conversation",w])==1
        send.assert_not_called()
        assert run(["--resume","--conversation",p])==0
        send.assert_called_once_with("fixture","new",[(f"personal {i}",f"reply {i}") for i in range(2,10)])
    assert history.read("personal",p)[0]==11
    assert history.read("goreecloud",w)==(1,[("work","work answer")])
    with patch("goreecloud_ai.gateway.ModelGateway.chat",return_value="single") as send:
        assert run(["--conversation",p])==0
        send.assert_called_once_with("fixture","new")
