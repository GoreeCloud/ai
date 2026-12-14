"""Explicit owner-local saved memory. No implicit collection or model replay."""
import time
import uuid
from datetime import datetime, timezone
from .history import HistoryStore, HistoryError

KINDS = frozenset(("preference", "instruction", "semantic", "episodic", "procedural"))
MAX_MEMORY_BYTES = 4096
MAX_RETENTION_DAYS = 3650

class MemoryStore:
    def __init__(self, accounts, *, clock=time.time):
        self.history = HistoryStore(accounts)
        self.clock = clock

    def _table(self, db):
        # Call inside BEGIN IMMEDIATE: serialize additive migration with writers.
        db.execute("CREATE TABLE IF NOT EXISTS saved_memory (account TEXT NOT NULL, id TEXT NOT NULL, kind TEXT NOT NULL, content TEXT NOT NULL, created TEXT NOT NULL, PRIMARY KEY(account,id))")
        cols = {r[1] for r in db.execute("PRAGMA table_info(saved_memory)")}
        if "revision" not in cols:
            db.execute("ALTER TABLE saved_memory ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
        if "updated" not in cols:
            db.execute("ALTER TABLE saved_memory ADD COLUMN updated TEXT")
            db.execute("UPDATE saved_memory SET updated=created")
        if "expires" not in cols:
            db.execute("ALTER TABLE saved_memory ADD COLUMN expires INTEGER")

    @staticmethod
    def _validate(kind, content):
        if not isinstance(kind,str) or kind not in KINDS or not isinstance(content,str) or not content.strip():
            raise HistoryError("Invalid explicit memory")
        try:
            if len(content.encode("utf-8")) > MAX_MEMORY_BYTES:
                raise HistoryError("Memory exceeds development size limit")
        except UnicodeError:
            raise HistoryError("Invalid memory encoding") from None

    @staticmethod
    def _expiry(now, days):
        if days is None:
            return None
        if type(days) is not int or not 1 <= days <= MAX_RETENTION_DAYS:
            raise HistoryError("Invalid memory retention days")
        return now + days * 86400

    @staticmethod
    def _timestamp(now):
        return datetime.fromtimestamp(now, timezone.utc).isoformat()

    def add(self, account, kind, content, *, expires_in_days=None):
        account = self.history._account(account)
        self._validate(kind, content)
        now = int(self.clock())
        expiry = self._expiry(now, expires_in_days)
        identifier = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("SELECT COUNT(*) FROM saved_memory WHERE account=?", (account,)).fetchone()[0] >= 100:
                raise HistoryError("Memory capacity reached; review retained or expired entries")
            db.execute("INSERT INTO saved_memory (account,id,kind,content,created,revision,updated,expires) VALUES (?,?,?,?,?,0,?,?)",
                       (account,identifier,kind,content,self._timestamp(now),self._timestamp(now),expiry))
        return identifier

    def list(self, account, *, kind=None, include_expired=False):
        account = self.history._account(account)
        if kind is not None and (not isinstance(kind,str) or kind not in KINDS):
            raise HistoryError("Invalid memory category")
        if type(include_expired) is not bool:
            raise HistoryError("Invalid memory review option")
        now = int(self.clock())
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            rows = db.execute("SELECT id,kind,content,created,revision,updated,expires FROM saved_memory WHERE account=? AND (? IS NULL OR kind=?) AND (? OR expires IS NULL OR expires>?) ORDER BY created,id",
                              (account,kind,kind,include_expired,now)).fetchall()
        return [{"id":i,"kind":k,"content":c,"created":t,"source":"explicit-user-entry",
                 "revision":r,"updated":u,"expires":None if e is None else self._timestamp(e),
                 "expired":e is not None and e<=now} for i,k,c,t,r,u,e in rows]

    def search(self, account, query, *, kind=None):
        """Literal case-insensitive search of active, explicitly selected profile memory."""
        if not isinstance(query,str) or not query.strip():
            raise HistoryError("Invalid memory search")
        try:
            if len(query.encode("utf-8")) > 256:
                raise HistoryError("Memory search exceeds development size limit")
        except UnicodeError:
            raise HistoryError("Invalid memory search encoding") from None
        q=query.casefold()
        return [m for m in self.list(account,kind=kind) if q in m["content"].casefold()]

    def edit(self, account, identifier, expected_revision, kind, content, *, expires_in_days=None, keep_indefinitely=False):
        account, identifier = self.history._account(account), self.history._id(identifier)
        self._validate(kind,content)
        if type(expected_revision) is not int or expected_revision < 0 or type(keep_indefinitely) is not bool:
            raise HistoryError("Invalid memory revision or retention option")
        if keep_indefinitely and expires_in_days is not None:
            raise HistoryError("Choose one retention option")
        now=int(self.clock())
        expiry=self._expiry(now,expires_in_days)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            updated=db.execute("UPDATE saved_memory SET kind=?,content=?,revision=revision+1,updated=?,expires=CASE WHEN ? THEN NULL WHEN ? IS NOT NULL THEN ? ELSE expires END WHERE account=? AND id=? AND revision=? AND (expires IS NULL OR expires>?)",
                (kind,content,self._timestamp(now),keep_indefinitely,expiry,expiry,account,identifier,expected_revision,now))
            if updated.rowcount != 1:
                raise HistoryError("Memory unavailable, expired or changed; no edit saved")

    def remove(self, account, identifier):
        account, identifier = self.history._account(account), self.history._id(identifier)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("DELETE FROM saved_memory WHERE account=? AND id=?", (account,identifier)).rowcount != 1:
                raise HistoryError("Memory unavailable for selected account")
