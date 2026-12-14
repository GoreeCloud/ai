"""Owner-local project collections; not an authenticated collaboration service."""
import json
import uuid

from .history import HistoryStore, HistoryError
from .prompts import PromptLibrary

MAX_PROJECTS = 32
MAX_ITEMS = 64
MAX_PROJECT_BYTES = 8 * 1024 * 1024


class ProjectStore:
    def __init__(self, accounts):
        self.history = HistoryStore(accounts)
        self.prompts = PromptLibrary(accounts)

    @staticmethod
    def _table(db):
        db.execute("CREATE TABLE IF NOT EXISTS ai_projects (account TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(account,id))")
        db.execute("CREATE TABLE IF NOT EXISTS ai_project_items (account TEXT NOT NULL, project TEXT NOT NULL, id TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('prompt','chat')), name TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(account,project,id), FOREIGN KEY(account,project) REFERENCES ai_projects(account,id) ON DELETE CASCADE)")

    @staticmethod
    def _name(name):
        if not isinstance(name,str) or not 1 <= len(name) <= 128 or not name.isprintable() or name != name.strip():
            raise HistoryError("Invalid project or item name")
        try:
            name.encode("utf-8")
        except UnicodeError:
            raise HistoryError("Invalid project name encoding") from None
        return name

    @staticmethod
    def _revision(revision):
        if type(revision) is not int or not 0 <= revision < 2**63-1:
            raise HistoryError("Invalid project revision")

    def _scope(self, account, project):
        return self.history._account(account), self.history._id(project)

    @staticmethod
    def _require(db, account, project):
        row = db.execute("SELECT name,revision FROM ai_projects WHERE account=? AND id=?", (account,project)).fetchone()
        if row is None:
            raise HistoryError("Project unavailable for selected profile")
        return row

    @staticmethod
    def _advance(db, account, project, revision):
        if db.execute("UPDATE ai_projects SET revision=revision+1 WHERE account=? AND id=? AND revision=?", (account,project,revision)).rowcount != 1:
            raise HistoryError("Project unavailable or changed; review current revision")

    def create(self, account, name):
        account = self.history._account(account)
        self._name(name)
        project = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("SELECT COUNT(*) FROM ai_projects WHERE account=?", (account,)).fetchone()[0] >= MAX_PROJECTS:
                raise HistoryError("Project capacity reached")
            db.execute("INSERT INTO ai_projects VALUES(?,?,?,0)", (account,project,name))
        return project

    def list(self, account):
        account = self.history._account(account)
        with self.history._db() as db:
            self._table(db)
            rows = db.execute("SELECT id,name,revision FROM ai_projects WHERE account=? ORDER BY name,id", (account,)).fetchall()
        return [{"id":i,"name":n,"revision":r} for i,n,r in rows]

    def read(self, account, project):
        account,project = self._scope(account,project)
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            name,revision = self._require(db,account,project)
            rows = db.execute("SELECT id,kind,name FROM ai_project_items WHERE account=? AND project=? ORDER BY name,id", (account,project)).fetchall()
        return {"id":project,"name":name,"revision":revision,"items":[{"id":i,"kind":k,"name":n} for i,k,n in rows]}

    def rename(self, account, project, revision, name):
        account,project = self._scope(account,project)
        self._revision(revision)
        self._name(name)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._advance(db,account,project,revision)
            db.execute("UPDATE ai_projects SET name=? WHERE account=? AND id=?", (name,account,project))

    def _add_copy(self, account, project, revision, kind, name, payload):
        account,project = self._scope(account,project)
        self._revision(revision)
        self._name(name)
        size = len(payload.encode("utf-8"))
        if size > MAX_PROJECT_BYTES:
            raise HistoryError("Project copy exceeds byte limit")
        item = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._advance(db,account,project,revision)
            count,total = db.execute("SELECT COUNT(*),COALESCE(SUM(length(CAST(payload AS BLOB))),0) FROM ai_project_items WHERE account=? AND project=?", (account,project)).fetchone()
            if count >= MAX_ITEMS or total+size > MAX_PROJECT_BYTES:
                raise HistoryError("Project item or byte capacity reached")
            db.execute("INSERT INTO ai_project_items VALUES(?,?,?,?,?,?)", (account,project,item,kind,name,payload))
        return item

    def copy_prompt(self, account, project, revision, prompt, source_revision):
        # The source export is revision-checked and independent of later edits.
        payload = self.prompts.export(account,prompt,source_revision)
        return self._add_copy(account,project,revision,"prompt",json.loads(payload)["title"],payload)

    def copy_chat(self, account, project, revision, conversation, source_revision, sequences, name):
        payload = self.history.share_copy(account,conversation,source_revision,sequences)
        return self._add_copy(account,project,revision,"chat",name,payload)

    def read_item(self, account, project, item):
        account,project = self._scope(account,project)
        item = self.history._id(item)
        with self.history._db() as db:
            self._table(db)
            row = db.execute("SELECT kind,name,payload FROM ai_project_items WHERE account=? AND project=? AND id=?", (account,project,item)).fetchone()
        if row is None:
            raise HistoryError("Project item unavailable for selected profile")
        kind,name,payload = row
        return {"id":item,"kind":kind,"name":name,"copy":json.loads(payload)}

    def remove_item(self, account, project, revision, item):
        account,project = self._scope(account,project)
        item = self.history._id(item)
        self._revision(revision)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._advance(db,account,project,revision)
            if db.execute("DELETE FROM ai_project_items WHERE account=? AND project=? AND id=?", (account,project,item)).rowcount != 1:
                raise HistoryError("Project item unavailable for selected profile")
