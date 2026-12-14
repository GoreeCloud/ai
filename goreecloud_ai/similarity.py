"""Deterministic numeric similarity workload using the admitted vector codec."""
import hashlib
import math
import struct
from .cache import CacheError
from .knowledge import encode_embedding

_CODEC_REVISION = "cosine-f32-v1"
_TTL_SECONDS = 60

def _values(encoded):
    return tuple(v[0] for v in struct.iter_unpack(">f", encoded[4:]))

def _cosine(left, right):
    numerator = math.fsum(a*b for a,b in zip(left,right))
    denominator = math.sqrt(math.fsum(a*a for a in left))*math.sqrt(math.fsum(b*b for b in right))
    return max(-1.0,min(1.0,numerator/denominator))

class VectorSimilarity:
    """Owner-local numeric comparison; optional volatile cache, never disk."""
    def __init__(self, router):
        self.router = router

    def score(self, account, left, right, *, source_revision, use_cache=False):
        if type(use_cache) is not bool or not isinstance(source_revision,str) or not 1<=len(source_revision)<=128 or not source_revision.isprintable() or not source_revision.strip():
            raise ValueError("Invalid similarity workload options")
        left_bytes, right_bytes = encode_embedding(left), encode_embedding(right)
        if len(left_bytes)!=len(right_bytes):
            raise ValueError("Embedding dimensions must match")
        a,b = _values(left_bytes),_values(right_bytes)
        if not any(a) or not any(b):
            raise ValueError("Cosine similarity requires nonzero vectors")
        revision = _CODEC_REVISION + ":" + source_revision
        key = "cosine:" + hashlib.sha256(left_bytes + right_bytes).hexdigest()
        mode = "volatile" if use_cache else "off"
        cached = self.router.get(account,"retrieval",revision,key,mode=mode)
        if cached is not None:
            if type(cached) is not bytes or len(cached)!=8:
                raise CacheError("Invalid cached similarity")
            result = struct.unpack(">d",cached)[0]
            if not math.isfinite(result) or not -1.0<=result<=1.0:
                raise CacheError("Invalid cached similarity")
            return result
        result = _cosine(a,b)
        self.router.put(account,"retrieval",revision,key,struct.pack(">d",result),_TTL_SECONDS,mode=mode)
        return result
