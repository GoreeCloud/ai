import io
import json
from unittest.mock import patch
import pytest
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.memory import MemoryStore
from goreecloud_ai.history import HistoryError
from goreecloud_ai.cache import LocalCache
from goreecloud_ai.account_cli import main

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for k in ("personal","goreecloud","goreeworks"):
        a.add(Account(k,k,"http://127.0.0.1:8080","fixture"))
    return a

def test_recommendation_scope_consent_expiry_and_rank(profiles):
    now=[1000000]
    m=MemoryStore(profiles,clock=lambda:now[0])
    best=m.add("personal","semantic","Straße garden")
    low=m.add("personal","semantic","garden")
    expired=m.add("personal","semantic","Straße garden",expires_in_days=1)
    m.add("personal","preference","Straße garden")
    m.add("goreecloud","semantic","Straße garden")
    assert m.recommend("personal","STRASSE garden")==[]
    m.set_context_policy("personal","semantic",True)
    m.set_context_policy("goreecloud","semantic",True)
    now[0]+=86400
    results=m.recommend("personal","STRASSE garden")
    assert [r["id"] for r in results]==[best,low]
    assert results[0]["matched_terms"]==2 and results[0]["query_terms"]==2
    assert m.recommend("personal","gardening")==[]
    assert m.recommend("personal","STRASSE garden",limit=1)[0]["id"]==best
    m.set_context_policy("personal","semantic",False)
    assert m.recommend("personal","garden")==[]
    with pytest.raises(HistoryError):
        m.select_context("personal",[(best,results[0]["revision"])])

def test_recommendation_requires_review_after_edit(profiles):
    m=MemoryStore(profiles)
    i=m.add("personal","semantic","garden")
    m.set_context_policy("personal","semantic",True)
    selected=m.recommend("personal","garden")[0]
    m.edit("personal",i,0,"semantic","new garden")
    with pytest.raises(HistoryError):
        m.select_context("personal",[(i,selected["revision"])])
    assert m.recommend("personal","garden")[0]["revision"]==1

@pytest.mark.parametrize("query,limit",[("",4),("x"*257,4),("garden",0),("garden",5),("garden",True)])
def test_recommendation_input_bounds(profiles,query,limit):
    with pytest.raises(HistoryError):
        MemoryStore(profiles).recommend("personal",query,limit=limit)

def test_cli_recommendation_no_transport(profiles,capsys):
    m=MemoryStore(profiles)
    i=m.add("personal","semantic","fixture garden")
    m.set_context_policy("personal","semantic",True)
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"garden"))),patch("goreecloud_ai.gateway.ModelGateway.chat") as chat:
        assert main(["--state-dir",str(profiles.root),"memory-recommend","--id","personal"])==0
        chat.assert_not_called()
    assert json.loads(capsys.readouterr().out)[0]["id"]==i

def test_cache_metrics_scope_expiry_reset(profiles):
    now=[0]
    c=LocalCache(profiles,clock=lambda:now[0])
    assert c.metrics("personal")["embedding"]=={"hits":0,"misses":0}
    c.put("personal","embedding","v1","k",b"",2)
    assert c.get("personal","embedding","v1","k")==b""
    assert c.get("personal","embedding","v2","k") is None
    assert c.get("goreecloud","embedding","v1","k") is None
    now[0]=2
    assert c.get("personal","embedding","v1","k") is None
    assert c.metrics("personal")["embedding"]=={"hits":1,"misses":2}
    assert c.metrics("goreecloud")["embedding"]=={"hits":0,"misses":1}
    snapshot=c.metrics("personal")
    snapshot["embedding"]["hits"]=99
    assert c.metrics("personal")["embedding"]["hits"]==1
    c.reset_metrics("personal")
    assert c.metrics("personal")["embedding"]=={"hits":0,"misses":0}
    assert c.metrics("goreecloud")["embedding"]["misses"]==1

def test_cache_metrics_are_bounded(profiles,monkeypatch):
    monkeypatch.setattr("goreecloud_ai.cache.MAX_METRIC_PROFILES",2)
    monkeypatch.setattr("goreecloud_ai.cache.MAX_METRIC_COUNT",2)
    c=LocalCache(profiles)
    for _ in range(4):
        c.get("personal","document","v1","k")
    assert c.metrics("personal")["document"]["misses"]==2
    c.get("goreecloud","document","v1","k")
    c.get("goreeworks","document","v1","k")
    assert c.metrics("personal")["document"]["misses"]==0
    assert c.metrics("goreecloud")["document"]["misses"]==1
