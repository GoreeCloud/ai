"""Explicit project-native text sources, no external fetching or implicit retrieval."""
import hashlib
import uuid

from .history import HistoryError
from .projects import ProjectStore

MAX_SOURCES=32
MAX_SOURCE_BYTES=16384
MAX_SOURCE_TOTAL=256*1024
MAX_SOURCE_QUERY_BYTES=256
MAX_SOURCE_RESULTS=16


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
            self._insert_source(db, account, project, source, title, provenance, body, raw, digest)
        return source

    @staticmethod
    def _insert_source(db, account, project, source, title, provenance, body, raw, digest):
        count,total=db.execute("SELECT COUNT(*),COALESCE(SUM(length(CAST(body AS BLOB))),0) FROM ai_project_sources WHERE account=? AND project=?",(account,project)).fetchone()
        if count>=MAX_SOURCES or total+len(raw)>MAX_SOURCE_TOTAL:
            raise HistoryError("Project source capacity reached")
        db.execute("INSERT INTO ai_project_sources VALUES(?,?,?,?,?,?,?)",(account,project,source,title,provenance,body,digest))

    def inventory(self,account,project):
        account,project=self._scope(account,project)
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _,revision=self._require(db,account,project)
            rows=db.execute("SELECT id,title,provenance,digest,length(CAST(body AS BLOB)) FROM ai_project_sources WHERE account=? AND project=? ORDER BY title,id",(account,project)).fetchall()
        return {"revision":revision,"sources":[{"id":i,"title":t,"provenance":p,"sha256":h,"bytes":n} for i,t,p,h,n in rows]}

    def search(self,account,project,revision,query,*,limit=MAX_SOURCE_RESULTS,provenance=None):
        """Return metadata for literal matches in one reviewed project snapshot."""
        account,project=self._scope(account,project)
        self._revision(revision)
        if not isinstance(query,str) or not query.strip() or not query.isprintable():
            raise HistoryError("Invalid source search query")
        try:
            if len(query.encode("utf-8"))>MAX_SOURCE_QUERY_BYTES:
                raise HistoryError("Source search query exceeds size limit")
        except UnicodeError:
            raise HistoryError("Invalid source search query encoding") from None
        if type(limit) is not int or not 1<=limit<=MAX_SOURCE_RESULTS:
            raise HistoryError("Invalid source search result limit")
        if provenance is not None:
            self._name(provenance)
        needle=query.casefold()
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _,current=self._require(db,account,project)
            if current!=revision:
                raise HistoryError("Project changed; review current revision")
            rows=db.execute("SELECT id,title,provenance,body,digest FROM ai_project_sources WHERE account=? AND project=? ORDER BY title,id LIMIT ?",(account,project,MAX_SOURCES+1)).fetchall()
            if len(rows)>MAX_SOURCES:
                raise HistoryError("Project source capacity exceeded")
            matches=[]
            total=0
            for identifier,title,source_type,body,digest in rows:
                raw=self._body(body)
                total+=len(raw)
                if total>MAX_SOURCE_TOTAL:
                    raise HistoryError("Project source capacity exceeded")
                if hashlib.sha256(raw).hexdigest()!=digest:
                    raise HistoryError("Source content digest mismatch")
                if ((provenance is None or source_type==provenance)
                        and (needle in title.casefold() or needle in source_type.casefold() or needle in body.casefold())):
                    matches.append({"id":identifier,"title":title,"provenance":source_type,"sha256":digest,"bytes":len(raw)})
            return {"revision":current,"sources":matches[:limit],"truncated":len(matches)>limit}

    @classmethod
    def _selected_reference(cls,db,account,project,source):
        row=db.execute("SELECT title,provenance,body,digest FROM ai_project_sources WHERE account=? AND project=? AND id=?",(account,project,source)).fetchone()
        if row is None:
            raise HistoryError("Source unavailable in selected project")
        title,provenance,body,digest=row
        cls._name(title)
        cls._name(provenance)
        if hashlib.sha256(cls._body(body)).hexdigest()!=digest:
            raise HistoryError("Source content digest mismatch")
        return {"id":source,"title":title,"provenance":provenance,"body":body,"sha256":digest}

    def read_source(self,account,project,source):
        account,project=self._scope(account,project)
        source=self.history._id(source)
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _,revision=self._require(db,account,project)
            reference=self._selected_reference(db,account,project,source)
        return {"revision":revision,**reference}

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
