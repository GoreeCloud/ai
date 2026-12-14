"""Opt-in disposable cache, separate from authoritative conversation storage."""
from contextlib import contextmanager
import math
import os
import sqlite3
import stat
import time
from .cache import CacheError, KINDS

class DiskCache:
    def __init__(self, accounts, *, clock=time.time):
        self.accounts, self.clock = accounts, clock
        self.max_entries = 128
        self.max_bytes = 2 * 1024 * 1024

    def _key(self, account, kind, revision, key):
        account = self.accounts.get(account).id
        if not isinstance(kind,str) or kind not in KINDS or any(not isinstance(x,str) or not x.strip() or len(x)>256 for x in (revision,key)):
            raise CacheError("Invalid cache namespace")
        return account,kind,revision,key

    @contextmanager
    def _db(self):
        root=self.accounts._open()
        db=None
        try:
            fd=os.open("derived-cache.sqlite3",os.O_RDWR|os.O_CREAT|os.O_NOFOLLOW|os.O_NONBLOCK,0o600,dir_fd=root)
            try:
                st=os.fstat(fd)
                if not stat.S_ISREG(st.st_mode) or st.st_uid!=os.getuid() or stat.S_IMODE(st.st_mode)!=0o600 or st.st_nlink!=1:
                    raise CacheError("Cache database must be private and regular")
            finally:
                os.close(fd)
            db=sqlite3.connect(self.accounts.root/"derived-cache.sqlite3",timeout=5)
            db.execute("BEGIN IMMEDIATE")
            db.execute("CREATE TABLE IF NOT EXISTS entries(account TEXT NOT NULL,kind TEXT NOT NULL,revision TEXT NOT NULL,key TEXT NOT NULL,value BLOB NOT NULL,expires REAL NOT NULL,touched INTEGER NOT NULL,PRIMARY KEY(account,kind,revision,key))")
            db.execute("CREATE TABLE IF NOT EXISTS cache_clock(id INTEGER PRIMARY KEY CHECK(id=1),last REAL NOT NULL)")
            now=self.clock()
            if type(now) not in (int,float) or not math.isfinite(now) or now<0:
                raise CacheError("Cache clock unavailable")
            prior=db.execute("SELECT last FROM cache_clock WHERE id=1").fetchone()
            if prior is not None and now<prior[0]:
                # A backwards clock must not extend a previously observed lifetime.
                db.execute("DELETE FROM entries")
            db.execute("INSERT INTO cache_clock VALUES(1,?) ON CONFLICT(id) DO UPDATE SET last=excluded.last",(now,))
            db.execute("DELETE FROM entries WHERE expires<=?",(now,))
            with db:
                yield db,now
        except (OSError,sqlite3.Error):
            raise CacheError("Disposable cache unavailable") from None
        finally:
            if db is not None:
                db.close()
            os.close(root)

    @staticmethod
    def _next(db):
        return db.execute("SELECT COALESCE(MAX(touched),0)+1 FROM entries").fetchone()[0]

    def put(self, account, kind, revision, key, value, ttl):
        k=self._key(account,kind,revision,key)
        if type(value) is not bytes or len(value)>self.max_bytes:
            raise CacheError("Invalid or oversized cache value")
        if type(ttl) not in (int,float) or not 0<ttl<=86400 or not math.isfinite(ttl):
            raise CacheError("Invalid cache TTL")
        with self._db() as (db,now):
            db.execute("DELETE FROM entries WHERE account=? AND kind=? AND revision=? AND key=?",k)
            count,size=db.execute("SELECT COUNT(*),COALESCE(SUM(length(value)),0) FROM entries").fetchone()
            while count>=self.max_entries or size+len(value)>self.max_bytes:
                row=db.execute("SELECT account,kind,revision,key,length(value) FROM entries ORDER BY touched,account,kind,revision,key LIMIT 1").fetchone()
                if row is None:
                    raise CacheError("Invalid cache capacity")
                db.execute("DELETE FROM entries WHERE account=? AND kind=? AND revision=? AND key=?",row[:4])
                count-=1
                size-=row[4]
            db.execute("INSERT INTO entries VALUES(?,?,?,?,?,?,?)",(*k,value,now+ttl,self._next(db)))

    def get(self, account, kind, revision, key):
        k=self._key(account,kind,revision,key)
        with self._db() as (db,_):
            row=db.execute("SELECT value FROM entries WHERE account=? AND kind=? AND revision=? AND key=?",k).fetchone()
            if row is None:
                return None
            db.execute("UPDATE entries SET touched=? WHERE account=? AND kind=? AND revision=? AND key=?",(self._next(db),*k))
            return row[0]

    def invalidate(self, account, kind, revision=None):
        account=self.accounts.get(account).id
        if not isinstance(kind,str) or kind not in KINDS or (revision is not None and (not isinstance(revision,str) or not revision.strip() or len(revision)>256)):
            raise CacheError("Invalid cache namespace")
        with self._db() as (db,_):
            return db.execute("DELETE FROM entries WHERE account=? AND kind=? AND (? IS NULL OR revision=?)",(account,kind,revision,revision)).rowcount

    def clear(self, account):
        account=self.accounts.get(account).id
        with self._db() as (db,_):
            return db.execute("DELETE FROM entries WHERE account=?",(account,)).rowcount

    def usage(self, account):
        account=self.accounts.get(account).id
        with self._db() as (db,_):
            rows={k:{"entries":n,"payload_bytes":b} for k,n,b in db.execute("SELECT kind,COUNT(*),SUM(length(value)) FROM entries WHERE account=? GROUP BY kind",(account,))}
            return {kind:rows.get(kind,{"entries":0,"payload_bytes":0}) for kind in sorted(KINDS)}
