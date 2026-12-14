"""Explicitly routed derived-data cache. No implicit persistent fallback."""
from .cache import CacheError, LocalCache, KINDS
from .disk_cache import DiskCache

class CacheRouter:
    def __init__(self, accounts, *, allow_disk=False):
        if type(allow_disk) is not bool:
            raise CacheError("Invalid persistent cache option")
        self.accounts = accounts
        self._memory = LocalCache(accounts)
        self._disk = DiskCache(accounts) if allow_disk else None

    def _tier(self, account, kind, mode):
        self.accounts.get(account)
        if not isinstance(kind,str) or kind not in KINDS:
            raise CacheError("Invalid cache namespace")
        if mode == "off":
            return None
        if mode == "volatile":
            return self._memory
        if mode == "persistent" and self._disk is not None:
            return self._disk
        raise CacheError("Requested cache tier unavailable")

    def get(self, account, kind, revision, key, *, mode="off"):
        tier = self._tier(account,kind,mode)
        return None if tier is None else tier.get(account,kind,revision,key)

    def put(self, account, kind, revision, key, value, ttl, *, mode="off"):
        tier = self._tier(account,kind,mode)
        if tier is None:
            return False
        tier.put(account,kind,revision,key,value,ttl)
        return True

    def invalidate(self, account, kind, revision=None):
        """Invalidate both configured tiers; persistent failure is explicit."""
        volatile = self._memory.invalidate(account,kind,revision)
        persistent = None if self._disk is None else self._disk.invalidate(account,kind,revision)
        return {"volatile":volatile,"persistent":persistent}

    def clear(self, account):
        self._memory.clear(account)
        if self._disk is not None:
            self._disk.clear(account)

    def usage(self, account):
        return {"volatile":self._memory.usage(account),
                "persistent":None if self._disk is None else self._disk.usage(account)}
