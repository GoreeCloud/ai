import json
import sqlite3
import pytest
from goreecloud_ai.accounts import Account,AccountStore
from goreecloud_ai.history import HistoryStore,HistoryError
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","original"))
    return a

def test_legacy_schema_and_mixed_provenance(profiles):
    p=profiles.root/"conversations.sqlite3"
    i="a"*32
    with sqlite3.connect(p) as db:
        db.execute("CREATE TABLE conversations(account TEXT NOT NULL,id TEXT NOT NULL,revision INTEGER NOT NULL,PRIMARY KEY(account,id))")
        db.execute("CREATE TABLE turns(account TEXT NOT NULL,id TEXT NOT NULL,seq INTEGER NOT NULL,prompt TEXT NOT NULL,answer TEXT NOT NULL,PRIMARY KEY(account,id,seq),FOREIGN KEY(account,id) REFERENCES conversations(account,id))")
        db.execute("INSERT INTO conversations VALUES(?,?,?)",("personal",i,1))
        db.execute("INSERT INTO turns VALUES(?,?,?,?,?)",("personal",i,1,"old","answer"))
    p.chmod(0o600)
    h=HistoryStore(profiles)
    assert h.read_records("personal",i)==(1,[{"sequence":1,"user":"old","assistant":"answer","model_provenance":None}])
    h.append("personal",i,1,"new","response",requested_model="alternate",model_alias="reasoning")
    assert h.read("personal",i)==(2,[("old","answer"),("new","response")])
    assert HistoryStore(profiles).read_records("personal",i)[1][1]["model_provenance"]=={"requested_model":"alternate","model_alias":"reasoning"}

def test_fork_and_export_preserve_request_provenance(profiles):
    h=HistoryStore(profiles)
    i=h.create("personal")
    h.append("personal",i,0,"old","answer")
    h.append("personal",i,1,"question","response",requested_model="selected",model_alias="small")
    child=h.fork("personal",i,2)
    assert h.read_records("personal",child)==h.read_records("personal",i)
    v1=json.loads(h.export("personal",child))
    v2=json.loads(h.export("personal",child,include_models=True))
    assert v1["version"]==1 and v1["turns"][-1]=={"user":"question","assistant":"response"}
    assert v2["version"]==2 and v2["turns"]==h.read_records("personal",i)[1]
    assert v2["branch"]=={"parent_id":i,"through_turn":2}
    for call in (lambda:h.read_records("goreecloud",child),lambda:h.export("goreecloud",child,include_models=True)):
        with pytest.raises(HistoryError): call()

@pytest.mark.parametrize("model,alias",[(None,"default"),("x",None),("","default"),("x\n","default"),("x","../a"),("x"*257,"default")])
def test_invalid_metadata_no_append(profiles,model,alias):
    h=HistoryStore(profiles); i=h.create("personal")
    with pytest.raises(HistoryError):
        h.append("personal",i,0,"q","a",requested_model=model,model_alias=alias)
    assert h.read_records("personal",i)==(0,[])

def test_stale_metadata_not_written(profiles):
    h=HistoryStore(profiles); i=h.create("personal")
    h.append("personal",i,0,"q","a",requested_model="first",model_alias="default")
    with pytest.raises(HistoryError):
        h.append("personal",i,0,"q","a",requested_model="stale",model_alias="small")
    assert h.read_records("personal",i)[1][0]["model_provenance"]["requested_model"]=="first"

def test_cli_provenance_display_and_export(profiles,capsys):
    h=HistoryStore(profiles); i=h.create("personal")
    h.append("personal",i,0,"q","a",requested_model="selected",model_alias="small")
    args=["--state-dir",str(profiles.root)]
    for command in ("history-show","history-export"):
        assert main(args+[command,"--id","personal","--conversation",i,"--include-models"])==0
        assert json.loads(capsys.readouterr().out)["turns"][0]["model_provenance"]["requested_model"]=="selected"
