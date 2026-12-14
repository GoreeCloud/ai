"""Owner-local model metadata; not discovery, authentication or model admission."""
import re
from .accounts import Account, AccountError
from .history import HistoryStore

_ALIAS = re.compile(r"[a-z][a-z0-9-]{0,31}\Z", re.ASCII)
MAX_ALIASES = 16

class ModelCatalog:
    def __init__(self, accounts):
        self.accounts = accounts
        self.history = HistoryStore(accounts)

    @staticmethod
    def _alias(alias):
        if not isinstance(alias,str) or not _ALIAS.fullmatch(alias) or alias=="default":
            raise AccountError("Invalid or reserved model alias")
        return alias

    @staticmethod
    def _table(db):
        db.execute("CREATE TABLE IF NOT EXISTS model_catalog (account TEXT NOT NULL, alias TEXT NOT NULL, model TEXT NOT NULL, streaming INTEGER NOT NULL CHECK(streaming IN (0,1)), PRIMARY KEY(account,alias))")

    @staticmethod
    def _record(account,alias,model,streaming):
        Account(account.id,account.name,account.endpoint,model)
        if type(streaming) is not int or streaming not in (0,1):
            raise AccountError("Invalid model metadata")
        return {"alias":alias,"model":model,"streaming_declared":bool(streaming)}

    def add(self,account_id,alias,model,*,streaming=False):
        account=self.accounts.get(account_id)
        alias=self._alias(alias)
        if type(streaming) is not bool:
            raise AccountError("Invalid streaming declaration")
        self._record(account,alias,model,int(streaming))
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("SELECT 1 FROM model_catalog WHERE account=? AND alias=?",(account.id,alias)).fetchone():
                raise AccountError("Model alias already exists")
            if db.execute("SELECT COUNT(*) FROM model_catalog WHERE account=?",(account.id,)).fetchone()[0]>=MAX_ALIASES:
                raise AccountError("Model catalog capacity reached")
            db.execute("INSERT INTO model_catalog VALUES(?,?,?,?)",(account.id,alias,model,int(streaming)))

    def list(self,account_id):
        account=self.accounts.get(account_id)
        with self.history._db() as db:
            self._table(db)
            rows=db.execute("SELECT alias,model,streaming FROM model_catalog WHERE account=? ORDER BY alias",(account.id,)).fetchall()
            return [{"alias":"default","model":account.model,"streaming_declared":None}]+[self._record(account,self._alias(alias),model,streaming) for alias,model,streaming in rows]

    def resolve(self,account_id,alias,*,streaming=False):
        account=self.accounts.get(account_id)
        if type(streaming) is not bool:
            raise AccountError("Invalid streaming option")
        if alias=="default":
            return account.model
        alias=self._alias(alias)
        with self.history._db() as db:
            self._table(db)
            row=db.execute("SELECT model,streaming FROM model_catalog WHERE account=? AND alias=?",(account.id,alias)).fetchone()
            if row is None:
                raise AccountError("Model alias unavailable for selected profile")
            record=self._record(account,alias,*row)
            if streaming and not record["streaming_declared"]:
                raise AccountError("Selected model has no streaming declaration")
            return record["model"]

    def remove(self,account_id,alias):
        account=self.accounts.get(account_id)
        alias=self._alias(alias)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("DELETE FROM model_catalog WHERE account=? AND alias=?",(account.id,alias)).rowcount!=1:
                raise AccountError("Model alias unavailable for selected profile")
