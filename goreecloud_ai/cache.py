"""Development-only bounded process cache for explicitly selected derived data."""
from collections import OrderedDict
from threading import RLock
import math
import time

KINDS = frozenset(("embedding", "retrieval", "document", "research", "ui", "tool-read"))

class CacheError(ValueError):
    pass

class LocalCache:
    def __init__(self, accounts, *, max_entries=128, max_bytes=2*1024*1024, clock=time.monotonic):
        if type(max_entries) is not int or not 1 <= max_entries <= 4096 or type(max_bytes) is not int or not 1 <= max_bytes <= 64*1024*1024:
            raise CacheError("Invalid cache capacity")
        self.accounts, self.max_entries, self.max_bytes = accounts, max_entries, max_bytes
        self._clock, self._items, self._size, self._lock = clock, OrderedDict(), 0, RLock()

    def _key(self, account, kind, revision, key):
        account = self.accounts.get(account).id
        if not isinstance(kind,str) or kind not in KINDS or any(not isinstance(x,str) or not x.strip() or len(x)>256 for x in (revision,key)):
            raise CacheError("Invalid cache namespace")
        return account,kind,revision,key

    def _remove(self, key):
        entry = self._items.pop(key, None)
        if entry is not None:
            self._size -= len(entry[1])

    def _expire(self, now):
        for key,(deadline,_) in list(self._items.items()):
            if deadline <= now:
                self._remove(key)

    def put(self, account, kind, revision, key, value, ttl):
        k = self._key(account,kind,revision,key)
        if type(value) is not bytes or len(value)>self.max_bytes:
            raise CacheError("Invalid or oversized cache value")
        if type(ttl) not in (int,float) or not 0 < ttl <= 86400 or not math.isfinite(ttl):
            raise CacheError("Invalid cache TTL")
        with self._lock:
            now = self._clock()
            self._expire(now)
            self._remove(k)
            while self._items and (len(self._items)>=self.max_entries or self._size+len(value)>self.max_bytes):
                self._remove(next(iter(self._items)))
            self._items[k] = (now+ttl,value)
            self._size += len(value)

    def get(self, account, kind, revision, key):
        k = self._key(account,kind,revision,key)
        with self._lock:
            self._expire(self._clock())
            if k not in self._items:
                return None
            self._items.move_to_end(k)
            return self._items[k][1]

    def clear(self, account):
        account = self.accounts.get(account).id
        with self._lock:
            for k in list(self._items):
                if k[0] == account:
                    self._remove(k)

    def usage(self, account):
        """Current scoped occupancy; no keys, values or other-account metrics."""
        account = self.accounts.get(account).id
        with self._lock:
            self._expire(self._clock())
            return {kind: {"entries":sum(1 for k in self._items if k[0]==account and k[1]==kind),
                           "payload_bytes":sum(len(v[1]) for k,v in self._items.items() if k[0]==account and k[1]==kind)}
                    for kind in sorted(KINDS)}

    def invalidate(self, account, kind, revision=None):
        """Discard selected kind or exact revision under one profile."""
        account = self.accounts.get(account).id
        if not isinstance(kind,str) or kind not in KINDS or (revision is not None and (not isinstance(revision,str) or not revision.strip() or len(revision)>256)):
            raise CacheError("Invalid cache namespace")
        with self._lock:
            self._expire(self._clock())
            keys=[k for k in self._items if k[0]==account and k[1]==kind and (revision is None or k[2]==revision)]
            for k in keys:
                self._remove(k)
            return len(keys)
