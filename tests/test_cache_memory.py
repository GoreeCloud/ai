import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.cache import LocalCache, CacheError
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.history import HistoryError

@pytest.fixture
def accounts(tmp_path):
    s=AccountStore(tmp_path/"profiles")
    for a in ("personal","goreecloud","goreeworks"):
        s.add(Account(a,a,"http://127.0.0.1:8080","fixture"))
    return s

def test_cache_scopes_and_expiry(accounts):
    now=[0]
    c=LocalCache(accounts,clock=lambda:now[0])
    c.put("personal","embedding","v1","key",b"fixture",2)
    assert c.get("personal","embedding","v1","key")==b"fixture"
    for a,k,v in [("goreecloud","embedding","v1"),("personal","document","v1"),("personal","embedding","v2")]:
        assert c.get(a,k,v,"key") is None
    now[0]=2
    assert c.get("personal","embedding","v1","key") is None

def test_cache_lru_and_clear(accounts):
    c=LocalCache(accounts,max_entries=2,max_bytes=4)
    c.put("personal","document","v1","a",b"a",10)
    c.put("goreecloud","document","v1","b",b"b",10)
    c.get("personal","document","v1","a")
    c.put("personal","document","v1","c",b"c",10)
    assert c.get("goreecloud","document","v1","b") is None
    c.put("goreecloud","document","v1","b",b"bb",10)
    c.clear("personal")
    assert c.get("goreecloud","document","v1","b")==b"bb"
    assert c.get("personal","document","v1","c") is None

@pytest.mark.parametrize("ttl",[0,-1,float("nan"),float("inf"),86401,True])
def test_cache_invalid_ttl(accounts,ttl):
    with pytest.raises(CacheError):
        LocalCache(accounts).put("personal","document","v1","a",b"x",ttl)

def test_cache_byte_limit(accounts):
    c=LocalCache(accounts,max_bytes=2)
    with pytest.raises(CacheError):
        c.put("personal","document","v1","a",b"abc",1)
    with pytest.raises(CacheError):
        c.put("personal","response","v1","a",b"a",1)

def test_memory_explicit_persistent_and_scoped(accounts):
    m=MemoryStore(accounts)
    i=m.add("personal","preference","synthetic preference")
    m.add("goreecloud","instruction","synthetic instruction")
    reopened=MemoryStore(accounts)
    assert reopened.list("personal")[0]["id"]==i
    assert reopened.list("personal")[0]["source"]=="explicit-user-entry"
    assert reopened.list("goreeworks")==[]
    with pytest.raises(HistoryError):
        reopened.remove("goreecloud",i)
    reopened.remove("personal",i)
    assert reopened.list("personal")==[]
    assert len(reopened.list("goreecloud"))==1

@pytest.mark.parametrize("kind,content",[("unknown","x"),("semantic",""),("semantic","é"*2049)])
def test_memory_bounds(accounts,kind,content):
    with pytest.raises(HistoryError):
        MemoryStore(accounts).add("personal",kind,content)

def test_memory_capacity(accounts):
    m=MemoryStore(accounts)
    for i in range(100):
        m.add("personal","semantic",str(i))
    with pytest.raises(HistoryError):
        m.add("personal","semantic","overflow")
    assert len(m.list("personal"))==100
    m.add("goreecloud","semantic","independent")

def test_memory_cli(accounts,monkeypatch,capsys):
    import io
    import json
    from unittest.mock import patch
    from goreecloud_ai.account_cli import main
    args=["--state-dir",str(accounts.root)]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"synthetic"))):
        assert main(args+["memory-add","--id","personal","--kind","preference"])==0
    identifier=capsys.readouterr().out.strip()
    assert main(args+["memory-list","--id","personal"])==0
    assert json.loads(capsys.readouterr().out)[0]["id"]==identifier
    assert main(args+["memory-remove","--id","goreecloud","--memory",identifier])==1
    assert main(args+["memory-remove","--id","personal","--memory",identifier])==0
    assert MemoryStore(accounts).list("personal")==[]
