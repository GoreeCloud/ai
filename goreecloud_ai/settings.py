"""Scoped settings discovery and presentation preferences; no authority grants."""
from .history import HistoryError
from .projects import ProjectStore, PROJECT_GLYPHS, DEFAULT_PROJECT_GLYPH, DEFAULT_PROJECT_COLOR
from .project_models import ProjectModels
from .memory import MemoryStore, KINDS
from .mcp_library import browse_library
from .mcp_profiles import MCPProfiles, MAX_MCP_PROFILES

CATEGORIES = (
    ("general", "General and appearance"), ("identity", "Account and identity"),
    ("models", "Models and inference"), ("sharing", "Chats and sharing"),
    ("projects", "Projects"), ("memory", "Memory and knowledge"),
    ("agents", "AI agents"), ("integrations", "Integrations and devices"),
    ("privacy", "Privacy and security"), ("storage", "Storage and recovery"),
    ("notifications", "Notifications"), ("accessibility", "Accessibility"),
    ("advanced", "Advanced"),
)
THEMES = ("system", "light", "dark")
THEME_KEY = "sharing.html_theme"


def _field(key, category, label, kind, value, default, source, *, command=None,
           reset=None, choices=None, effective=None, description=""):
    return {"key": key, "category": category, "label": label, "type": kind,
            "value": value, "default": default, "source": source,
            "effective": value if effective is None else effective,
            "command": command, "reset": reset, "choices": choices,
            "description": description}


class SettingsRegistry(ProjectStore):
    @staticmethod
    def _settings_tables(db):
        ProjectStore._table(db)
        ProjectModels._model_table(db)
        MemoryStore._policy_table(db)
        MCPProfiles._mcp_tables(db)
        db.execute("CREATE TABLE IF NOT EXISTS ai_account_presentation (account TEXT PRIMARY KEY, revision INTEGER NOT NULL, theme TEXT NOT NULL)")
        db.execute("CREATE TABLE IF NOT EXISTS ai_project_presentation (account TEXT NOT NULL, project TEXT NOT NULL, theme TEXT NOT NULL, PRIMARY KEY(account,project), FOREIGN KEY(account,project) REFERENCES ai_projects(account,id) ON DELETE CASCADE)")

    @staticmethod
    def _validate_theme(value):
        if not isinstance(value, str) or value not in THEMES:
            raise HistoryError("Invalid HTML sharing theme")
        return value

    def _presentation(self, db, account, project):
        if project is None:
            row = db.execute("SELECT revision,theme FROM ai_account_presentation WHERE account=?", (account,)).fetchone()
            revision, theme = row if row else (0, "system")
        else:
            revision = self._require(db, account, project)[1]
            row = db.execute("SELECT theme FROM ai_project_presentation WHERE account=? AND project=?", (account,project)).fetchone()
            theme = row[0] if row else "system"
        self._revision(revision)
        return revision, self._validate_theme(theme)

    def theme(self, account, project=None, revision=None):
        account = self.history._account(account)
        if project is not None:
            project = self.history._id(project)
        if revision is not None:
            self._revision(revision)
        with self.history._db() as db:
            self._settings_tables(db)
            db.execute("BEGIN")
            current, theme = self._presentation(db, account, project)
            if revision is not None and current != revision:
                raise HistoryError("Settings changed; review current revision")
            return theme

    def set_theme(self, account, project, revision, value):
        account = self.history._account(account)
        if project is not None:
            project = self.history._id(project)
        self._revision(revision)
        if revision >= 2**63-2:
            raise HistoryError("Settings revision capacity reached")
        self._validate_theme(value)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._settings_tables(db)
            current, _ = self._presentation(db, account, project)
            if current != revision:
                raise HistoryError("Settings changed; review current revision")
            if project is None:
                db.execute("INSERT INTO ai_account_presentation VALUES(?,?,?) ON CONFLICT(account) DO UPDATE SET revision=excluded.revision,theme=excluded.theme",
                           (account, revision+1, value))
            else:
                self._advance(db, account, project, revision)
                db.execute("INSERT INTO ai_project_presentation VALUES(?,?,?) ON CONFLICT(account,project) DO UPDATE SET theme=excluded.theme",
                           (account, project, value))

    def snapshot(self, account, project=None):
        profile = self.history.accounts.get(account)
        account = profile.id
        if project is not None:
            project = self.history._id(project)
        with self.history._db() as db:
            self._settings_tables(db)
            db.execute("BEGIN")
            revision, theme = self._presentation(db, account, project)
            fields = [_field(THEME_KEY,"sharing","Offline chat view theme","enum",theme,"system",
                             "account" if project is None else "project",
                             command="settings-theme-set",reset="settings-theme-reset",choices=list(THEMES),
                             description="Appearance only; does not publish or authorize sharing.")]
            if project is None:
                fields += [_field("identity.name","identity","Profile name","string",profile.name,None,"profile"),
                           _field("models.default","models","Default model","string",profile.model,None,"profile")]
                rows = dict(db.execute("SELECT kind,enabled FROM memory_context_policy WHERE account=?", (account,)))
                for kind in sorted(KINDS):
                    fields.append(_field("memory.context."+kind,"memory",kind.title()+" context","boolean",
                                         rows.get(kind)==1,False,"account",
                                         command="memory-policy-set",reset="memory-policy-set --context deny",
                                         description="Explicit selection remains required for every request."))
            else:
                name,_ = self._require(db,account,project)
                fields.append(_field("projects.name","projects","Project name","string",name,None,"project",command="project-rename"))
                row = db.execute("SELECT description,glyph,color FROM ai_project_appearance WHERE account=? AND project=?", (account,project)).fetchone()
                description,glyph,color = self._validate_appearance(*(row if row else ("",DEFAULT_PROJECT_GLYPH,DEFAULT_PROJECT_COLOR)))
                for key,label,kind,value,default,choices in (
                    ("description","Description","string",description,"",None),
                    ("glyph","Glyph","enum",glyph,DEFAULT_PROJECT_GLYPH,list(PROJECT_GLYPHS)),
                    ("color","Accent color","rgb",color,DEFAULT_PROJECT_COLOR,None),
                ):
                    fields.append(_field("projects."+key,"projects",label,kind,value,default,"project",
                                         command="project-appearance-set",reset="project-appearance-reset",choices=choices))
                preference = ProjectModels._settings(db,account,project)
                model = preference["model"]
                fields.append(_field("models.default","models","Project model","nullable-string",model,None,
                                     "profile-fallback" if model is None else "project",
                                     effective=profile.model if model is None else model,
                                     command="project-model-set",reset="project-model-clear"))
                fields.append(_field("models.streaming","models","Declared project streaming support","nullable-boolean",
                                     preference["streaming_declared"],None,"project",
                                     command="project-model-set",reset="project-model-clear"))
            agent_count = db.execute("SELECT COUNT(*) FROM ai_agents WHERE account=? AND project IS ? AND archived=0",
                                     (account,project)).fetchone()[0]
            fields.append(_field("agents.active_profiles","agents","Active agent profiles","integer",
                                 agent_count,0,"account" if project is None else "project",
                                 description="Manage with agent-list and agent-create. Profiles do not execute tasks."))
            keys = (account,project or "","")
            mcp_revision = MCPProfiles(self.history.accounts)._scope_revision(db,keys)
            count,disabled = db.execute("""SELECT COUNT(*),COUNT(d.id) FROM ai_mcp_profiles p
                LEFT JOIN ai_mcp_disabled d USING(account,project,agent,id)
                WHERE p.account=? AND p.project=? AND p.agent=?""",keys).fetchone()
            if count>MAX_MCP_PROFILES:
                raise HistoryError("MCP definition capacity exceeded")
            for state,label,value in (("unconnected","Configured MCP definitions",count-disabled),
                                       ("disabled","Disabled MCP definitions",disabled)):
                fields.append(_field("integrations.mcp."+state,"integrations",label,"integer",
                                     value,0,"account" if project is None else "project",
                                     description="Manage using mcp-list; no execution permission is granted."))
        libraries = [{"id":library,"label":label,
                      "catalog_count":browse_library(library,limit=1)["catalog_count"]}
                     for library,label in (("third-party","MCP Library"),("goreecloud","GoreeCloud MCP"))]
        for item in libraries:
            fields.append(_field("integrations.library."+item["id"],"integrations",item["label"],
                                 "integer",item["catalog_count"],None,"bundled-catalog",
                                 description="Browse offline connection targets; not active tool grants."))
        return {"version":1,"scope":"account" if project is None else "project","revision":revision,
                "revision_domain":"presentation" if project is None else "workspace",
                "categories":[{"id":key,"label":label,"available":any(f["category"]==key for f in fields)}
                              for key,label in CATEGORIES],
                "fields":fields,"integration_libraries":libraries,"mcp_definition_revision":mcp_revision}

    def search(self, account, project=None, query=""):
        if not isinstance(query,str) or len(query)>128 or not query.isprintable() or not query.strip():
            raise HistoryError("Invalid settings search")
        snapshot = self.snapshot(account, project)
        needle = query.casefold()
        categories = dict(CATEGORIES)
        snapshot["fields"] = [f for f in snapshot["fields"] if needle in
                              " ".join((f["key"], f["label"], f["description"], categories[f["category"]])).casefold()]
        return snapshot
