import math
import pytest
from unittest.mock import patch
from goreecloud_ai.accounts import Account,AccountStore
from goreecloud_ai.cache import CacheError
from goreecloud_ai.cache_router import CacheRouter
from goreecloud_ai.similarity import VectorSimilarity

@pytest.fixture
def profiles(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for name in ("personal","goreecloud"):
        a.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    return a

@pytest.mark.parametrize("a,b,expected",[
    ([1,0],[1,0],1.0),([1,0],[0,1],0.0),([1,0],[-1,0],-1.0),
    ([1,1],[1,0],1/math.sqrt(2)),([3e38,0],[3e38,0],1.0)])
def test_numerical_workload(profiles,a,b,expected):
    r=CacheRouter(profiles,allow_disk=True)
    s=VectorSimilarity(r)
    assert s.score("personal",a,b,source_revision="fixture-v1")==pytest.approx(expected)
    assert r._memory.usage("personal")["retrieval"]["entries"]==0
    # Explicit off mode never opens disk.
    assert not (profiles.root/"derived-cache.sqlite3").exists()

@pytest.mark.parametrize("a,b",[
    ([0,0],[1,1]),([1],[1,2]),([float("nan")],[1]),([True],[1]),([1e100],[1]),([],[])])
def test_invalid_vectors(profiles,a,b):
    with pytest.raises(ValueError):
        VectorSimilarity(CacheRouter(profiles)).score("personal",a,b,source_revision="fixture",use_cache=True)

def test_cache_actual_compute_and_scope(profiles):
    r=CacheRouter(profiles,allow_disk=True)
    s=VectorSimilarity(r)
    import goreecloud_ai.similarity as module
    with patch.object(module,"_cosine",wraps=module._cosine) as compute:
        for _ in range(2):
            assert s.score("personal",[1,1],[1,0],source_revision="fixture",use_cache=True)==pytest.approx(1/math.sqrt(2))
        assert compute.call_count==1
        s.score("goreecloud",[1,1],[1,0],source_revision="fixture",use_cache=True)
        s.score("personal",[1,1],[1,0],source_revision="changed",use_cache=True)
        s.score("personal",[1,1],[0,1],source_revision="fixture",use_cache=True)
        s.score("personal",[1,1],[1,0],source_revision="fixture")
        assert compute.call_count==5
    assert not (profiles.root/"derived-cache.sqlite3").exists()
    assert r._memory.metrics("personal")["retrieval"]=={"hits":1,"misses":3}
    r.invalidate("personal","retrieval","cosine-f32-v1:fixture")
    assert r._memory.usage("personal")["retrieval"]["entries"]==1

def test_invalid_cache_result_fails(profiles):
    s=VectorSimilarity(CacheRouter(profiles))
    with patch.object(s.router,"get",return_value=b"invalid"):
        with pytest.raises(CacheError):
            s.score("personal",[1],[1],source_revision="fixture",use_cache=True)

def test_options_validation(profiles):
    s=VectorSimilarity(CacheRouter(profiles))
    for rev,mode in (("",False),("a"*129,False),("fixture","persistent")):
        with pytest.raises(ValueError):
            s.score("personal",[1],[1],source_revision=rev,use_cache=mode)
