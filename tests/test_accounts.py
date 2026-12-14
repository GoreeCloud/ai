import json
from pathlib import Path
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account, AccountStore, AccountError
from goreecloud_ai.gateway import GatewayError
from goreecloud_ai.account_cli import main

def profile(id="personal", name="Personal", port=8080):
    return Account(id,name,f"http://127.0.0.1:{port}","local-"+id)

def test_separate_profiles(tmp_path):
    store=AccountStore(tmp_path/"accounts")
    for p in [profile(),profile("goreecloud","GoreeCloud",8081),profile("goreeworks","GoreeWorks",8082),profile("custom","Custom",8083)]:
        store.add(p)
    assert {a.id for a in store.list()} == {"personal","goreecloud","goreeworks","custom"}
    assert store.get("goreecloud").model == "local-goreecloud"
    assert store.get("goreeworks").endpoint.endswith("8082")
    assert store.get("personal").token_variable == "GCAI_ACCOUNT_TOKEN_PERSONAL"
    assert (tmp_path/"accounts").stat().st_mode & 0o777 == 0o700
    assert (tmp_path/"accounts/personal.json").stat().st_mode & 0o777 == 0o600
    assert "token" not in json.loads((tmp_path/"accounts/personal.json").read_text())

def test_no_overwrite(tmp_path):
    store=AccountStore(tmp_path/"accounts")
    store.add(profile())
    with pytest.raises(AccountError):
        store.add(profile(name="Different"))
    assert store.get("personal").name == "Personal"

@pytest.mark.parametrize("id",["../personal","a/b","a_b","Personal","", "x"*49])
def test_bad_id(id):
    with pytest.raises(AccountError):
        profile(id)

def test_credential_no_fallback():
    p=profile("goreecloud","GoreeCloud")
    with pytest.raises(GatewayError):
        p.gateway({"GCAI_LOCAL_TOKEN":"global","GCAI_ACCOUNT_TOKEN_PERSONAL":"personal"})
    with patch("goreecloud_ai.accounts.ModelGateway") as gateway:
        p.gateway({"GCAI_ACCOUNT_TOKEN_GOREECLOUD":"fixture-cloud","GCAI_ACCOUNT_TOKEN_PERSONAL":"fixture-personal"})
        gateway.assert_called_once_with(p.endpoint,"fixture-cloud")

def test_reject_remote():
    with pytest.raises(AccountError):
        Account("x","X","https://example.com","x")

def test_missing_and_mismatch(tmp_path):
    store=AccountStore(tmp_path/"accounts")
    store.add(profile())
    with pytest.raises(AccountError):
        store.get("goreecloud")
    f=tmp_path/"accounts/personal.json"
    d=json.loads(f.read_text()); d["id"]="goreecloud"; f.write_text(json.dumps(d))
    with pytest.raises(AccountError):
        store.get("personal")

def test_reject_insecure_directory(tmp_path):
    root=tmp_path/"accounts"; root.mkdir(mode=0o700); root.chmod(0o755)
    with pytest.raises(AccountError):
        AccountStore(root).add(profile())

def test_reject_symlinks(tmp_path):
    root=tmp_path/"accounts"; store=AccountStore(root); store.add(profile())
    (root/"goreecloud.json").symlink_to(root/"personal.json")
    with pytest.raises(AccountError):
        store.get("goreecloud")
    link=tmp_path/"link"; link.symlink_to(root, target_is_directory=True)
    with pytest.raises(AccountError):
        AccountStore(link).list()

def test_cli_create_list(tmp_path,capsys):
    root=str(tmp_path/"accounts")
    assert main(["--state-dir",root,"create","--id","personal","--name","Personal","--endpoint","http://127.0.0.1:8080","--model","local"])==0
    assert main(["--state-dir",root,"list"])==0
    assert "personal\tPersonal" in capsys.readouterr().out
    assert main(["--state-dir",root,"chat","--id","missing"])==1
