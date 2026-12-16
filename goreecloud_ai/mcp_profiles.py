"""User-entered MCP connection definitions, never executable permissions."""
import re
import uuid
from urllib.parse import urlsplit

from .agents import AgentProfiles
from .history import HistoryError
from .project_connections import ProjectConnections
from .projects import ProjectStore
from .mcp_library import library_entry

MAX_MCP_PROFILES = 32
PURPOSES = ("general","search")


def _endpoint(value):
    # Metadata only. Network admission, credentials and transport are separate.
    if (not isinstance(value,str) or not 1<=len(value)<=512 or not value.isascii()
            or any(not c.isprintable() or c.isspace() for c in value) or "\\" in value):
        raise HistoryError("Invalid MCP HTTPS endpoint")
    try:
        parsed=urlsplit(value)
        if (parsed.scheme!="https" or not parsed.hostname or parsed.username is not None
                or parsed.password is not None or parsed.query or parsed.fragment
                or not re.fullmatch(r"[A-Za-z0-9.-]+",parsed.hostname)
                or not re.fullmatch(r"/[A-Za-z0-9._~/-]*",parsed.path or "/")
                or parsed.port not in (None,443)):
            raise ValueError
    except ValueError:
        raise HistoryError("Use an HTTPS endpoint without credentials, query or fragment") from None
    return value


class MCPProfiles(ProjectStore):
    @staticmethod
    def _mcp_tables(db):
        AgentProfiles._agent_tables(db)
        db.execute("""CREATE TABLE IF NOT EXISTS ai_mcp_scope_revisions (
            account TEXT NOT NULL, project TEXT NOT NULL, agent TEXT NOT NULL,
            revision INTEGER NOT NULL, PRIMARY KEY(account,project,agent))""")
        db.execute("""CREATE TABLE IF NOT EXISTS ai_mcp_profiles (
            account TEXT NOT NULL, project TEXT NOT NULL, agent TEXT NOT NULL,
            id TEXT NOT NULL, label TEXT NOT NULL, endpoint TEXT NOT NULL, purpose TEXT NOT NULL,
            PRIMARY KEY(account,project,agent,id), UNIQUE(account,project,agent,label))""")

        db.execute("""CREATE TABLE IF NOT EXISTS ai_mcp_catalog_origins (
            account TEXT NOT NULL, project TEXT NOT NULL, agent TEXT NOT NULL,
            id TEXT NOT NULL, catalog_id TEXT NOT NULL,
            PRIMARY KEY(account,project,agent,id),
            FOREIGN KEY(account,project,agent,id) REFERENCES ai_mcp_profiles(account,project,agent,id) ON DELETE CASCADE)""")

    def _scope_keys(self,account,project,agent):
        return (self.history._account(account),
                "" if project is None else self.history._id(project),
                "" if agent is None else self.history._id(agent))

    def _scope_revision(self,db,keys):
        account,project,agent=keys
        if project:
            self._require(db,account,project)
        if agent:
            row=AgentProfiles._row(db,account,project or None,agent)
            if row[-1]:
                raise HistoryError("Agent is archived")
        row=db.execute("SELECT revision FROM ai_mcp_scope_revisions WHERE account=? AND project=? AND agent=?",keys).fetchone()
        revision=row[0] if row else 0
        self._revision(revision)
        return revision

    def _advance_mcp(self,db,keys,revision):
        self._revision(revision)
        if revision>=2**63-2 or self._scope_revision(db,keys)!=revision:
            raise HistoryError("MCP configuration changed; review current revision")
        db.execute("INSERT INTO ai_mcp_scope_revisions VALUES(?,?,?,?) ON CONFLICT(account,project,agent) DO UPDATE SET revision=excluded.revision",(*keys,revision+1))

    def inventory(self,account,project=None,agent=None):
        keys=self._scope_keys(account,project,agent)
        with self.history._db() as db:
            self._mcp_tables(db)
            db.execute("BEGIN")
            revision=self._scope_revision(db,keys)
            rows=db.execute("SELECT p.id,p.label,p.endpoint,p.purpose,o.catalog_id FROM ai_mcp_profiles p LEFT JOIN ai_mcp_catalog_origins o USING(account,project,agent,id) WHERE p.account=? AND p.project=? AND p.agent=? ORDER BY p.label,p.id",keys).fetchall()
        return {"revision":revision,"revision_domain":"mcp-definitions",
                "scope":"agent" if agent else "project" if project else "personal",
                "connections":[{"id":i,"label":n,"endpoint":e,"purpose":p,
                                "status":"unconnected","execution_available":False,
                                "transport":"https-candidate", **({"catalog_id":c} if c else {})} for i,n,e,p,c in rows]}

    def add(self,account,project,agent,revision,*,label,endpoint,purpose="general",catalog_id=None):
        keys=self._scope_keys(account,project,agent)
        if catalog_id is not None:
            entry=library_entry(catalog_id)
            if purpose!=entry["purpose"]:
                raise HistoryError("Catalog purpose does not match selected entry")
        ProjectConnections._label(label)
        _endpoint(endpoint)
        if not isinstance(purpose,str) or purpose not in PURPOSES:
            raise HistoryError("Invalid MCP purpose")
        identifier=uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._mcp_tables(db)
            self._advance_mcp(db,keys,revision)
            if db.execute("SELECT COUNT(*) FROM ai_mcp_profiles WHERE account=? AND project=? AND agent=?",keys).fetchone()[0]>=MAX_MCP_PROFILES:
                raise HistoryError("MCP profile capacity reached")
            if db.execute("SELECT 1 FROM ai_mcp_profiles WHERE account=? AND project=? AND agent=? AND label=?",(*keys,label)).fetchone():
                raise HistoryError("MCP label already exists")
            db.execute("INSERT INTO ai_mcp_profiles VALUES(?,?,?,?,?,?,?)",(*keys,identifier,label,endpoint,purpose))
            if catalog_id is not None:
                db.execute("INSERT INTO ai_mcp_catalog_origins VALUES(?,?,?,?,?)",(*keys,identifier,catalog_id))
        return identifier

    def remove(self,account,project,agent,revision,connection):
        keys=self._scope_keys(account,project,agent)
        connection=self.history._id(connection)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._mcp_tables(db)
            self._advance_mcp(db,keys,revision)
            if db.execute("DELETE FROM ai_mcp_profiles WHERE account=? AND project=? AND agent=? AND id=?",(*keys,connection)).rowcount!=1:
                raise HistoryError("MCP connection unavailable in selected scope")
