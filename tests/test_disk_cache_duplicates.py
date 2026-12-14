import json
from pathlib import Path
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.cache import CacheError
from goreecloud_ai.disk_cache import DiskCache
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_reopen_scope_and_expiry(profiles):
    now=[100]
    c=DiskCache(profiles,clock=lambda:now[0])
    c.put("personal","embedding","v1","k",b"fixture",5)
    assert DiskCache(profiles,clock=lambda:now[0]).get("personal","embedding","v1","k")==b"fixture"
    assert c.get("goreecloud","embedding","v1","k") is None
    assert c.get("personal","embedding","v2","k") is None
    assert c.get("personal","document","v1","k") is None
    now[0]=105
    assert c.get("personal","embedding","v1","k") is None
    assert c.usage("personal")["embedding"]=={"entries":0,"payload_bytes":0}

def test_clock_rollback_invalidates(profiles):
    now=[100]
    c=DiskCache(profiles,clock=lambda:now[0])
    c.put("personal","document","v1","k",b"a",20)
    now[0]=110
    assert c.get("personal","document","v1","k")==b"a"
    now[0]=109
    assert c.get("personal","document","v1","k") is None

def test_lru_and_payload_bounds(profiles):
    c=DiskCache(profiles)
    c.max_entries=2
    c.max_bytes=4
    c.put("personal","document","v1","a",b"aa",60)
    c.put("personal","document","v1","b",b"b",60)
    assert c.get("personal","document","v1","a")==b"aa"
    c.put("personal","document","v1","c",b"cc",60)
    assert c.get("personal","document","v1","b") is None
    assert c.usage("personal")["document"]=={"entries":2,"payload_bytes":4}
    with pytest.raises(CacheError):
        c.put("personal","document","v1","d",b"12345",60)

def test_targeted_clear_and_separate_authority(profiles):
    m=MemoryStore(profiles)
    i=m.add("personal","semantic","fixture")
    c=DiskCache(profiles)
    c.put("personal","document","v1","a",b"a",10)
    c.put("personal","document","v2","a",b"b",10)
    c.put("goreecloud","document","v1","a",b"c",10)
    assert c.invalidate("personal","document","v1")==1
    assert c.clear("personal")==1
    assert c.get("goreecloud","document","v1","a")==b"c"
    assert m.list("personal")[0]["id"]==i
    assert (profiles.root/"derived-cache.sqlite3").stat().st_mode & 0o777==0o600

@pytest.mark.parametrize("ttl",[0,-1,86401,True,float("nan")])
def test_bad_ttl(profiles,ttl):
    with pytest.raises(CacheError):
        DiskCache(profiles).put("personal","document","v1","k",b"x",ttl)

def test_symlink_denial(profiles,tmp_path):
    target=tmp_path/"fixture"
    target.write_bytes(b"unchanged")
    (profiles.root/"derived-cache.sqlite3").symlink_to(target)
    with pytest.raises(CacheError):
        DiskCache(profiles).usage("personal")
    assert target.read_bytes()==b"unchanged"

def test_duplicate_review_is_scoped_and_nonmutating(profiles,capsys):
    now=[1000000]
    m=MemoryStore(profiles,clock=lambda:now[0])
    a=m.add("personal","semantic","Straße  garden")
    b=m.add("personal","semantic","STRASSE garden")
    m.add("personal","preference","STRASSE garden")
    m.add("goreecloud","semantic","STRASSE garden")
    m.add("personal","semantic","STRASSE garden",expires_in_days=1)
    now[0]+=86400
    before=m.list("personal",include_expired=True)
    result=m.duplicates("personal")
    assert len(result)==1 and {x["id"] for x in result[0]["entries"]}=={a,b}
    assert m.list("personal",include_expired=True)==before
    assert m.duplicates("goreecloud")==[]
    with patch("goreecloud_ai.account_cli.MemoryStore",return_value=m):
        assert main(["--state-dir",str(profiles.root),"memory-duplicates","--id","personal"])==0
    assert len(json.loads(capsys.readouterr().out))==1
