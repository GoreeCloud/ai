import json
import pytest
from goreecloud_ai.accounts import Account,AccountStore
from goreecloud_ai.cache import CacheError
from goreecloud_ai.cache_router import CacheRouter
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.history import HistoryError
from goreecloud_ai.account_cli import main

@pytest.fixture
def accounts(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_default_off_and_explicit_disk_enable(accounts):
    c=CacheRouter(accounts)
    assert c.get("personal","embedding","v1","k") is None
    assert not c.put("personal","embedding","v1","k",b"x",60)
    with pytest.raises(CacheError):
        c.get("personal","embedding","v1","k",mode="persistent")
    assert not (accounts.root/"derived-cache.sqlite3").exists()

def test_independent_routes_and_no_fallback(accounts):
    c=CacheRouter(accounts,allow_disk=True)
    assert c.put("personal","document","v1","k",b"disk",60,mode="persistent")
    assert c.get("personal","document","v1","k",mode="volatile") is None
    c.put("personal","document","v1","k",b"ram",60,mode="volatile")
    assert c.get("personal","document","v1","k",mode="volatile")==b"ram"
    assert c.get("personal","document","v1","k",mode="persistent")==b"disk"
    assert c.get("goreecloud","document","v1","k",mode="persistent") is None
    assert c.get("personal","document","v2","k",mode="persistent") is None
    assert c.get("personal","document","v1","k") is None

def test_invalidation_and_clear_both_configured_tiers(accounts):
    c=CacheRouter(accounts,allow_disk=True)
    for mode in ("volatile","persistent"):
        for profile in ("personal","goreecloud"):
            for rev in ("v1","v2"):
                c.put(profile,"document",rev,"k",b"x",60,mode=mode)
    assert c.invalidate("personal","document","v1")=={"volatile":1,"persistent":1}
    for mode in ("volatile","persistent"):
        assert c.get("personal","document","v1","k",mode=mode) is None
        assert c.get("personal","document","v2","k",mode=mode)==b"x"
    c.clear("personal")
    for mode in ("volatile","persistent"):
        assert c.get("personal","document","v2","k",mode=mode) is None
        assert c.get("goreecloud","document","v2","k",mode=mode)==b"x"

def test_disk_failure_does_not_fall_back(accounts,tmp_path):
    c=CacheRouter(accounts,allow_disk=True)
    c.put("personal","document","v1","k",b"ram",60,mode="volatile")
    target=tmp_path/"fixture"
    target.write_bytes(b"unchanged")
    (accounts.root/"derived-cache.sqlite3").symlink_to(target)
    with pytest.raises(CacheError):
        c.get("personal","document","v1","k",mode="persistent")
    with pytest.raises(CacheError):
        c.invalidate("personal","document","v1")
    assert c.get("personal","document","v1","k",mode="volatile") is None
    assert target.read_bytes()==b"unchanged"

def test_review_retention_and_content_difference(accounts):
    m=MemoryStore(accounts,clock=lambda:1000000)
    a=m.add("personal","semantic","Straße garden",expires_in_days=2)
    b=m.add("personal","semantic","STRASSE  garden")
    before=m.list("personal")
    r=m.consolidation_review("personal",[(a,0),(b,0)])
    assert not r["exact_content_match"] and not r["same_retention"]
    assert r["earliest_expiry"]==next(x["expires"] for x in before if x["id"]==a)
    assert r["mutations_performed"] is False
    assert m.list("personal")==before

def test_review_scope_staleness_expiry_and_conflict(accounts):
    now=[1000000]
    m=MemoryStore(accounts,clock=lambda:now[0])
    a=m.add("personal","semantic","fixture")
    b=m.add("personal","semantic","fixture",expires_in_days=1)
    c=m.add("goreecloud","semantic","fixture")
    d=m.add("personal","preference","fixture")
    for pairs in ([(a,0),(c,0)],[(a,0),(d,0)],[(a,0),(a,0)],[(a,0),(b,1)]):
        with pytest.raises(HistoryError):
            m.consolidation_review("personal",pairs)
    m.edit("personal",a,0,"semantic","fixture")
    with pytest.raises(HistoryError):
        m.consolidation_review("personal",[(a,0),(b,0)])
    now[0]+=86400
    with pytest.raises(HistoryError):
        m.consolidation_review("personal",[(a,1),(b,0)])

def test_cli_consolidation_review(accounts,capsys):
    m=MemoryStore(accounts)
    a=m.add("personal","preference","fixture")
    b=m.add("personal","preference","fixture")
    assert main(["--state-dir",str(accounts.root),"memory-consolidation-review","--id","personal","--select",a,"0","--select",b,"0"])==0
    result=json.loads(capsys.readouterr().out)
    assert result["exact_content_match"] and result["same_retention"]
    assert len(m.list("personal"))==2
