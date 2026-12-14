import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.cache import LocalCache
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_round_trip_preserves_metadata(profiles):
    m=MemoryStore(profiles,clock=lambda:1000000)
    i=m.add("personal","semantic","synthetic é",expires_in_days=7)
    m.edit("personal",i,0,"semantic","corrected")
    before=m.list("personal")
    raw=m.export("personal").encode()
    with pytest.raises(HistoryError):
        m.restore("personal",raw)
    with pytest.raises(HistoryError):
        m.restore("goreecloud",raw)
    m.remove("personal",i)
    assert m.restore("personal",raw)==1
    assert m.list("personal")==before
    assert m.list("goreecloud")==[]

def test_reject_expired_and_no_partial_restore(profiles):
    now=[1000000]
    m=MemoryStore(profiles,clock=lambda:now[0])
    i=m.add("personal","semantic","expired",expires_in_days=1)
    j=m.add("personal","preference","active")
    raw=m.export("personal").encode()
    m.remove("personal",i)
    m.remove("personal",j)
    now[0]+=86400
    with pytest.raises(HistoryError):
        m.restore("personal",raw)
    assert m.list("personal",include_expired=True)==[]

@pytest.mark.parametrize("change",["duplicate","unknown","revision","source","future","wrong-account"])
def test_strict_validation(profiles,change):
    m=MemoryStore(profiles,clock=lambda:1000000)
    i=m.add("personal","semantic","fixture")
    data=json.loads(m.export("personal"))
    m.remove("personal",i)
    e=data["entries"][0]
    if change=="duplicate": data["entries"].append(e)
    elif change=="unknown": e["extra"]=1
    elif change=="revision": e["revision"]=True
    elif change=="source": e["source"]="verified-fact"
    elif change=="future": e["updated"]="2099-01-01T00:00:00+00:00"
    else: data["account"]="goreecloud"
    with pytest.raises(HistoryError):
        m.restore("personal",json.dumps(data).encode())
    assert m.list("personal")==[]

def test_duplicate_json_keys(profiles):
    with pytest.raises(HistoryError):
        MemoryStore(profiles).restore("personal",b'{"version":1,"version":1}')

def test_cache_usage_and_targeted_invalidation(profiles):
    now=[0]
    c=LocalCache(profiles,clock=lambda:now[0])
    c.put("personal","document","v1","a",b"abc",1)
    c.put("personal","document","v2","b",b"de",5)
    c.put("goreecloud","document","v1","a",b"other",5)
    assert c.usage("personal")["document"]=={"entries":2,"payload_bytes":5}
    now[0]=1
    assert c.usage("personal")["document"]=={"entries":1,"payload_bytes":2}
    assert c.invalidate("personal","document","v1")==0
    assert c.invalidate("personal","document","v2")==1
    assert c.usage("goreecloud")["document"]=={"entries":1,"payload_bytes":5}

def test_cli_portability(profiles,capsys):
    m=MemoryStore(profiles)
    i=m.add("personal","preference","fixture")
    args=["--state-dir",str(profiles.root)]
    assert main(args+["memory-export","--id","personal"])==0
    raw=capsys.readouterr().out.encode()
    m.remove("personal",i)
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(raw))):
        assert main(args+["memory-restore","--id","personal"])==0
    assert m.list("personal")[0]["id"]==i
