"""Explicit project-native text sources, no external fetching or implicit retrieval."""
import hashlib
import uuid

from .history import HistoryError
from .projects import ProjectStore

MAX_SOURCES=32
MAX_SOURCE_BYTES=16384
MAX_SOURCE_TOTAL=256*1024


class ProjectSources(ProjectStore):
    @staticmethod
    def _source_table(db):
        ProjectStore._table(db)
        db.execute("""
            CREATE TABLE IF NOT EXISTS ai_project_sources (
                account TEXT NOT NULL, project TEXT NOT NULL, id TEXT NOT NULL,
                title TEXT NOT NULL, provenance TEXT NOT NULL, body TEXT NOT NULL,
                digest TEXT NOT NULL,
                PRIMARY KEY(account,project,id),
                FOREIGN KEY(account,project) REFERENCES ai_projects(account,id)
            )
        """)

    @staticmethod
    def _body(body):
        if not isinstance(body,str) or not body.strip() or "\x00" in body:
            raise HistoryError("Invalid source text")
        try:
            raw=body.encode("utf-8")
        except UnicodeError:
            raise HistoryError("Invalid source text encoding") from None
        if len(raw)>MAX_SOURCE_BYTES:
            raise HistoryError("Source text exceeds size limit")
        return raw

    def add(self,account,project,revision,*,title,provenance,body):
        account,project=self._scope(account,project)
        self._revision(revision)
        self._name(title)
        self._name(provenance)
        raw=self._body(body)
        source=uuid.uuid4().hex
        digest=hashlib.sha256(raw).hexdigest()
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._source_table(db)
            self._advance(db,account,project,revision)
            count,total=db.execute("SELECT COUNT(*),COALESCE(SUM(length(CAST(body AS BLOB))),0) FROM ai_project_sources WHERE account=? AND project=?",(account,project)).fetchone()
            if count>=MAX_SOURCES or total+len(raw)>MAX_SOURCE_TOTAL:
                raise HistoryError("Project source capacity reached")
            db.execute("INSERT INTO ai_project_sources VALUES(?,?,?,?,?,?,?)",(account,project,source,title,provenance,body,digest))
        return source

    def inventory(self,account,project):
        account,project=self._scope(account,project)
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _,revision=self._require(db,account,project)
            rows=db.execute("SELECT id,title,provenance,digest,length(CAST(body AS BLOB)) FROM ai_project_sources WHERE account=? AND project=? ORDER BY title,id",(account,project)).fetchall()
        return {"revision":revision,"sources":[{"id":i,"title":t,"provenance":p,"sha256":h,"bytes":n} for i,t,p,h,n in rows]}

    def read_source(self,account,project,source):
        account,project=self._scope(account,project)
        source=self.history._id(source)
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _,revision=self._require(db,account,project)
            row=db.execute("SELECT title,provenance,body,digest FROM ai_project_sources WHERE account=? AND project=? AND id=?",(account,project,source)).fetchone()
            if row is None:
                raise HistoryError("Source unavailable in selected project")
            title,provenance,body,digest=row
            if hashlib.sha256(self._body(body)).hexdigest()!=digest:
                raise HistoryError("Source content digest mismatch")
        return {"revision":revision,"id":source,"title":title,"provenance":provenance,"body":body,"sha256":digest}

    def remove(self,account,project,revision,source):
        account,project=self._scope(account,project)
        source=self.history._id(source)
        self._revision(revision)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._source_table(db)
            self._advance(db,account,project,revision)
            if db.execute("DELETE FROM ai_project_sources WHERE account=? AND project=? AND id=?",(account,project,source)).rowcount!=1:
                raise HistoryError("Source unavailable in selected project")
