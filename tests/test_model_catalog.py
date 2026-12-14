import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account,AccountStore,AccountError
from goreecloud_ai.models import ModelCatalog
from goreecloud_ai.history import HistoryStore
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    s=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        s.add(Account(k,k,"http://127.0.0.1:8080","original"))
    return s

def test_catalog_reopen_scope_and_removal(profiles):
    c=ModelCatalog(profiles)
    c.add("personal","small","model-a",streaming=True)
    c.add("goreecloud","small","model-b")
    assert ModelCatalog(profiles).resolve("personal","small",streaming=True)=="model-a"
    assert c.resolve("goreecloud","small")=="model-b"
    assert c.resolve("personal","default")=="original"
    assert c.list("personal")==[{"alias":"default","model":"original","streaming_declared":None},{"alias":"small","model":"model-a","streaming_declared":True}]
    with pytest.raises(AccountError): c.resolve("goreecloud","small",streaming=True)
    c.remove("personal","small")
    with pytest.raises(AccountError): c.resolve("personal","small")
    assert c.resolve("goreecloud","small")=="model-b"

@pytest.mark.parametrize("alias,model", [("default","a"),("../x","a"),("A","a"),("a",""),("a","x\n"),("a","x"*257)])
def test_invalid_catalog_metadata(profiles,alias,model):
    with pytest.raises(AccountError): ModelCatalog(profiles).add("personal",alias,model)

def test_capacity_duplicate_and_missing(profiles):
    c=ModelCatalog(profiles)
    for i in range(16): c.add("personal","m"+str(i),"model")
    with pytest.raises(AccountError): c.add("personal","m0","different")
    with pytest.raises(AccountError): c.add("personal","overflow","model")
    with pytest.raises(AccountError): c.remove("personal","default")
    with pytest.raises(AccountError): c.resolve("goreecloud","m0")
    assert len(c.list("personal"))==17

def test_cli_selection_and_profile_token(profiles,monkeypatch,capsys):
    base=["--state-dir",str(profiles.root)]
    assert main(base+["model-add","--id","personal","--alias","small","--model","selected","--streaming"])==0
    assert main(base+["model-list","--id","personal"])==0
    assert json.loads(capsys.readouterr().out)[1]["model"]=="selected"
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_GOREECLOUD","other-fixture")
    args=base+["chat","--id","personal","--model-alias","small"]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"question"))),patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        r=conn.return_value.getresponse.return_value
        r.status=200
        r.read.return_value=b'{"choices":[{"message":{"content":"answer"}}]}'
        assert main(args)==0
        req=conn.return_value.request.call_args.kwargs
        assert req["headers"]["Authorization"]=="Bearer fixture"
        assert json.loads(req["body"])["model"]=="selected"
    assert main(base+["model-remove","--id","personal","--alias","small"])==0

def test_alternate_stream_and_fail_closed(profiles,monkeypatch):
    c=ModelCatalog(profiles)
    c.add("personal","small","selected",streaming=True)
    c.add("personal","plain","other")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    args=["--state-dir",str(profiles.root),"chat","--id","personal","--stream"]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"question"))),patch("goreecloud_ai.gateway.ModelGateway.stream_chat",return_value=iter(["answer"])) as stream:
        # Use a generator: closing() requires close().
        stream.return_value=(x for x in ["answer"])
        assert main(args+["--model-alias","small","--private"])==0
        stream.assert_called_once_with("selected","question")
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(args+["--model-alias","plain"])==1
        assert main(args+["--model-alias","missing"])==1
        assert main(args+["--model-alias","small","--conversation","a"*32])==1
        conn.assert_not_called()
    assert HistoryStore(profiles).list("personal")==[]
