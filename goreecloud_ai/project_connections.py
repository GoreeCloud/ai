"""Project-local connection inventory; definitions are never executable grants."""
import re
import uuid

from .history import HistoryError
from .projects import ProjectStore

MAX_CONNECTIONS = 32


class ProjectConnections(ProjectStore):
    @staticmethod
    def _connection_table(db):
        ProjectStore._table(db)
        db.execute("""
            CREATE TABLE IF NOT EXISTS ai_project_connections (
                account TEXT NOT NULL, project TEXT NOT NULL, id TEXT NOT NULL,
                label TEXT NOT NULL, provider TEXT NOT NULL, account_label TEXT NOT NULL,
                PRIMARY KEY(account,project,id), UNIQUE(account,project,label),
                FOREIGN KEY(account,project) REFERENCES ai_projects(account,id)
            )
        """)

    @staticmethod
    def _label(value):
        # Identifier-like labels only; no URLs, paths, headers or command strings.
        if not isinstance(value,str) or re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9 ._-]{0,63}",value) is None or value != value.strip():
            raise HistoryError("Invalid connection label")
        return value

    @classmethod
    def _values(cls,label,provider,account_label):
        return tuple(cls._label(v) for v in (label,provider,account_label))

    @staticmethod
    def _record(row):
        i,label,provider,account_label = row
        return {"id":i,"label":label,"provider":provider,"account_label":account_label,
                "status":"unconnected","execution_available":False}

    def add(self,account,project,revision,*,label,provider,account_label):
        account,project=self._scope(account,project)
        self._revision(revision)
        values=self._values(label,provider,account_label)
        connection=uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._connection_table(db)
            self._advance(db,account,project,revision)
            if db.execute("SELECT COUNT(*) FROM ai_project_connections WHERE account=? AND project=?",(account,project)).fetchone()[0]>=MAX_CONNECTIONS:
                raise HistoryError("Project connection capacity reached")
            if db.execute("SELECT 1 FROM ai_project_connections WHERE account=? AND project=? AND label=?",(account,project,label)).fetchone():
                raise HistoryError("Connection label already exists")
            db.execute("INSERT INTO ai_project_connections VALUES(?,?,?,?,?,?)",(account,project,connection,*values))
        return connection

    def inventory(self,account,project):
        account,project=self._scope(account,project)
        with self.history._db() as db:
            self._connection_table(db)
            db.execute("BEGIN")
            _,revision=self._require(db,account,project)
            rows=db.execute("SELECT id,label,provider,account_label FROM ai_project_connections WHERE account=? AND project=? ORDER BY label,id",(account,project)).fetchall()
        return {"revision":revision,"connections":[self._record(row) for row in rows]}

    def remove(self,account,project,revision,connection):
        account,project=self._scope(account,project)
        connection=self.history._id(connection)
        self._revision(revision)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._connection_table(db)
            self._advance(db,account,project,revision)
            if db.execute("DELETE FROM ai_project_connections WHERE account=? AND project=? AND id=?",(account,project,connection)).rowcount!=1:
                raise HistoryError("Connection unavailable in selected project")
