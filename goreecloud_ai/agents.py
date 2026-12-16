"""Owner-local agent profiles. Definitions never grant tools or execute tasks."""
import uuid

from .history import HistoryError
from .projects import ProjectStore
from .project_models import ProjectModels

MAX_AGENTS = 32
MAX_PURPOSE_BYTES = 1024
MAX_AGENT_INSTRUCTIONS_BYTES = 4096
OUTPUT_STYLES = ("concise", "balanced", "detailed")


class AgentProfiles(ProjectStore):
    @staticmethod
    def _agent_tables(db):
        ProjectStore._table(db)
        ProjectModels._model_table(db)
        db.execute("CREATE TABLE IF NOT EXISTS ai_personal_agent_revisions (account TEXT PRIMARY KEY, revision INTEGER NOT NULL)")
        db.execute("""CREATE TABLE IF NOT EXISTS ai_agents (
            account TEXT NOT NULL, project TEXT, id TEXT NOT NULL,
            revision INTEGER NOT NULL, name TEXT NOT NULL, purpose TEXT NOT NULL,
            instructions TEXT NOT NULL, output_style TEXT NOT NULL,
            archived INTEGER NOT NULL CHECK(archived IN (0,1)),
            PRIMARY KEY(account,id),
            FOREIGN KEY(account,project) REFERENCES ai_projects(account,id) ON DELETE CASCADE)""")

    def _agent_scope(self, account, project):
        return self.history._account(account), None if project is None else self.history._id(project)

    def _scope_revision(self, db, account, project):
        if project is not None:
            revision = self._require(db, account, project)[1]
        else:
            row = db.execute("SELECT revision FROM ai_personal_agent_revisions WHERE account=?", (account,)).fetchone()
            revision = row[0] if row else 0
        self._revision(revision)
        return revision

    def _advance_scope(self, db, account, project, revision):
        self._revision(revision)
        if revision >= 2**63-2:
            raise HistoryError("Agent scope revision capacity reached")
        if self._scope_revision(db, account, project) != revision:
            raise HistoryError("Agent scope changed; review current revision")
        if project is not None:
            self._advance(db, account, project, revision)
        else:
            db.execute("INSERT INTO ai_personal_agent_revisions VALUES(?,?) ON CONFLICT(account) DO UPDATE SET revision=excluded.revision",
                       (account, revision+1))

    @classmethod
    def _validate(cls, name, purpose, instructions, output_style):
        cls._name(name)
        for value, maximum, required in ((purpose, MAX_PURPOSE_BYTES, True),
                                           (instructions, MAX_AGENT_INSTRUCTIONS_BYTES, False)):
            if (not isinstance(value,str) or (required and not value.strip())
                    or any(c not in "\n\t" and not c.isprintable() for c in value)):
                raise HistoryError("Invalid agent text")
            try:
                if len(value.encode("utf-8")) > maximum:
                    raise HistoryError("Agent text exceeds size limit")
            except UnicodeError:
                raise HistoryError("Invalid agent text encoding") from None
        if not isinstance(output_style,str) or output_style not in OUTPUT_STYLES:
            raise HistoryError("Invalid agent output style")
        return name,purpose,instructions,output_style

    @staticmethod
    def _row(db, account, project, agent):
        row = db.execute("SELECT revision,name,purpose,instructions,output_style,archived FROM ai_agents WHERE account=? AND project IS ? AND id=?",
                         (account,project,agent)).fetchone()
        if row is None:
            raise HistoryError("Agent unavailable in selected scope")
        return row

    def inventory(self, account, project=None):
        account,project = self._agent_scope(account,project)
        with self.history._db() as db:
            self._agent_tables(db)
            db.execute("BEGIN")
            revision = self._scope_revision(db,account,project)
            rows = db.execute("SELECT id,revision,name,archived FROM ai_agents WHERE account=? AND project IS ? ORDER BY name,id",
                              (account,project)).fetchall()
        return {"scope":"personal" if project is None else "project","revision":revision,
                "agents":[{"id":i,"revision":r,"name":n,"archived":bool(a)} for i,r,n,a in rows]}

    def read_agent(self, account, project, agent):
        account,project = self._agent_scope(account,project)
        agent = self.history._id(agent)
        profile = self.history.accounts.get(account)
        with self.history._db() as db:
            self._agent_tables(db)
            db.execute("BEGIN")
            scope_revision = self._scope_revision(db,account,project)
            revision,name,purpose,instructions,style,archived = self._row(db,account,project,agent)
            self._revision(revision)
            self._validate(name,purpose,instructions,style)
            model = None if project is None else ProjectModels._settings(db,account,project)["model"]
        return {"id":agent,"scope":"personal" if project is None else "project",
                "scope_revision":scope_revision,"revision":revision,"name":name,"purpose":purpose,
                "instructions":instructions,"output_style":style,"archived":bool(archived),
                "model_preview":model if model is not None else profile.model,
                "model_source":"project" if model is not None else "profile",
                "capabilities":[],"execution_available":False}

    def create_agent(self, account, project, revision, *, name, purpose, instructions="", output_style="balanced"):
        account,project = self._agent_scope(account,project)
        values = self._validate(name,purpose,instructions,output_style)
        agent = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._agent_tables(db)
            self._advance_scope(db,account,project,revision)
            count = db.execute("SELECT COUNT(*) FROM ai_agents WHERE account=? AND project IS ?",(account,project)).fetchone()[0]
            if count >= MAX_AGENTS:
                raise HistoryError("Agent capacity reached (including archived profiles)")
            db.execute("INSERT INTO ai_agents VALUES(?,?,?,?,?,?,?,?,0)",(account,project,agent,0,*values))
        return agent

    def update_agent(self, account, project, agent, revision, agent_revision, *,
                     name=None, purpose=None, instructions=None, output_style=None, archived=None):
        account,project = self._agent_scope(account,project)
        agent = self.history._id(agent)
        self._revision(agent_revision)
        if agent_revision >= 2**63-2:
            raise HistoryError("Agent revision capacity reached")
        if archived is not None and type(archived) is not bool:
            raise HistoryError("Invalid agent lifecycle state")
        if all(x is None for x in (name,purpose,instructions,output_style,archived)):
            raise HistoryError("Select an agent change")
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._agent_tables(db)
            self._advance_scope(db,account,project,revision)
            current,*old = self._row(db,account,project,agent)
            if current != agent_revision:
                raise HistoryError("Agent changed; review current revision")
            values = self._validate(*(previous if new is None else new for previous,new in
                                       zip(old[:4],(name,purpose,instructions,output_style))))
            lifecycle = old[4] if archived is None else int(archived)
            db.execute("UPDATE ai_agents SET revision=revision+1,name=?,purpose=?,instructions=?,output_style=?,archived=? WHERE account=? AND project IS ? AND id=?",
                       (*values,lifecycle,account,project,agent))
