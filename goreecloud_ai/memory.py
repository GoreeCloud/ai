"""Explicit owner-local saved memory. No implicit collection or model replay."""
import uuid
from datetime import datetime, timezone
from .history import HistoryStore, HistoryError

KINDS = frozenset(("preference", "instruction", "semantic", "episodic", "procedural"))

class MemoryStore:
    def __init__(self, accounts):
        self.history = HistoryStore(accounts)

    def _table(self, db):
        db.execute("CREATE TABLE IF NOT EXISTS saved_memory (account TEXT NOT NULL, id TEXT NOT NULL, kind TEXT NOT NULL, content TEXT NOT NULL, created TEXT NOT NULL, PRIMARY KEY(account,id))")

    def add(self, account, kind, content):
        account = self.history._account(account)
        if not isinstance(kind,str) or kind not in KINDS or not isinstance(content,str) or not content.strip():
            raise HistoryError("Invalid explicit memory")
        try:
            if len(content.encode("utf-8")) > 4096:
                raise HistoryError("Memory exceeds development size limit")
        except UnicodeError:
            raise HistoryError("Invalid memory encoding") from None
        identifier = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("SELECT COUNT(*) FROM saved_memory WHERE account=?", (account,)).fetchone()[0] >= 100:
                raise HistoryError("Memory capacity reached")
            db.execute("INSERT INTO saved_memory VALUES (?,?,?,?,?)", (account,identifier,kind,content,datetime.now(timezone.utc).isoformat()))
        return identifier

    def list(self, account):
        account = self.history._account(account)
        with self.history._db() as db:
            self._table(db)
            return [{"id":i,"kind":k,"content":c,"created":t,"source":"explicit-user-entry"}
                    for i,k,c,t in db.execute("SELECT id,kind,content,created FROM saved_memory WHERE account=? ORDER BY created,id", (account,))]

    def remove(self, account, identifier):
        account, identifier = self.history._account(account), self.history._id(identifier)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("DELETE FROM saved_memory WHERE account=? AND id=?", (account,identifier)).rowcount != 1:
                raise HistoryError("Memory unavailable for selected account")
