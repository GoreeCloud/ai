"""Offline, non-executable review of explicitly supplied tool descriptions."""
import hashlib
import json
import re

from .history import HistoryError
from .mcp_profiles import MCPProfiles, MAX_MCP_PROFILES

MAX_MANIFEST_BYTES = 128 * 1024
MAX_TOOLS = 64


def _canonical(value):
    return json.dumps(value, sort_keys=True, ensure_ascii=True, separators=(",", ":"), allow_nan=False)


def _digest(value):
    return hashlib.sha256(_canonical(value).encode("ascii")).hexdigest()


def _pairs(pairs):
    result = {}
    for k,v in pairs:
        if k in result:
            raise ValueError("duplicate key")
        result[k]=v
    return result


def _constant(_):
    raise ValueError("non-finite number")


def _validate_tree(value,depth=0):
    if depth>16:
        raise ValueError("nesting limit")
    if isinstance(value,dict):
        if len(value)>128:
            raise ValueError("object size")
        for k,v in value.items():
            _validate_tree(k,depth+1)
            _validate_tree(v,depth+1)
    elif isinstance(value,list):
        if len(value)>128:
            raise ValueError("array size")
        for v in value:
            _validate_tree(v,depth+1)
    elif isinstance(value,str):
        if len(value)>4096 or any(not c.isprintable() and c not in "\n\t" for c in value):
            raise ValueError("invalid text")
        value.encode("utf-8")


def parse_manifest(raw):
    """Accept one bounded, complete tools array. No network or schema evaluation."""
    if not isinstance(raw,bytes) or not 1<=len(raw)<=MAX_MANIFEST_BYTES:
        raise HistoryError("Invalid tool manifest size")
    try:
        root=json.loads(raw.decode("utf-8"),object_pairs_hook=_pairs,parse_constant=_constant)
        _validate_tree(root)
        if not isinstance(root,dict) or set(root)!={"tools"} or not isinstance(root["tools"],list) or len(root["tools"])>MAX_TOOLS:
            raise ValueError("expected complete tools array")
        tools={}
        for item in root["tools"]:
            if not isinstance(item,dict):
                raise ValueError("invalid tool")
            name=item.get("name")
            if not isinstance(name,str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}",name) or name in tools:
                raise ValueError("invalid or duplicate name")
            schema=item.get("inputSchema")
            if not isinstance(schema,dict) or schema.get("type")!="object":
                raise ValueError("expected object input schema")
            if "description" in item and not isinstance(item["description"],str):
                raise ValueError("invalid description")
            if "title" in item and not isinstance(item["title"],str):
                raise ValueError("invalid title")
            if "annotations" in item and not isinstance(item["annotations"],dict):
                raise ValueError("invalid annotations")
            tools[name]={"name":name,"digest":_digest(item),
                         "title":item.get("title",""),"description":item.get("description",""),
                         "input_schema":schema,"annotations":item.get("annotations",{}),
                         "descriptor":item,"claims_verified":False,"execution_available":False}
        return {"manifest_digest":_digest(sorted((v["name"],v["digest"]) for v in tools.values())),
                "tools":[tools[k] for k in sorted(tools)]}
    except (ValueError,TypeError,UnicodeError,RecursionError,OverflowError):
        raise HistoryError("Invalid or unsupported tool manifest") from None


class MCPToolReview(MCPProfiles):
    """Retain fingerprints only; never treat imported descriptions as permissions."""

    @staticmethod
    def _review_tables(db):
        MCPProfiles._mcp_tables(db)
        db.execute("""CREATE TABLE IF NOT EXISTS ai_mcp_tool_reviews (
            account TEXT NOT NULL, project TEXT NOT NULL, agent TEXT NOT NULL, id TEXT NOT NULL,
            definition_revision INTEGER NOT NULL, manifest_digest TEXT NOT NULL,
            fingerprints TEXT NOT NULL, PRIMARY KEY(account,project,agent,id),
            FOREIGN KEY(account,project,agent,id) REFERENCES ai_mcp_profiles(account,project,agent,id) ON DELETE CASCADE)""")

    def _baseline(self,db,keys,connection):
        row=db.execute("SELECT definition_revision,manifest_digest,fingerprints FROM ai_mcp_tool_reviews WHERE account=? AND project=? AND agent=? AND id=?",(*keys,connection)).fetchone()
        if row is None:
            return None
        revision,digest,encoded=row
        self._revision(revision)
        try:
            if not isinstance(encoded,str) or len(encoded)>MAX_MANIFEST_BYTES:
                raise ValueError
            fingerprints=json.loads(encoded,object_pairs_hook=_pairs,parse_constant=_constant)
            if (not isinstance(fingerprints,dict) or len(fingerprints)>MAX_TOOLS
                    or any(not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}",k) or not isinstance(v,str)
                           or not re.fullmatch(r"[0-9a-f]{64}",v) for k,v in fingerprints.items())
                    or _digest(sorted(fingerprints.items()))!=digest):
                raise ValueError
        except (ValueError,TypeError,RecursionError):
            raise HistoryError("Invalid stored review fingerprint") from None
        return {"revision":revision,"manifest_digest":digest,"fingerprints":fingerprints}

    def status(self, account, project, agent, revision, connection):
        """Return minimal review metadata without reloading a manifest or advancing revisions."""
        keys = self._scope_keys(account, project, agent)
        connection = self.history._id(connection)
        self._revision(revision)
        with self.history._db() as db:
            self._review_tables(db)
            db.execute("BEGIN")
            if self._scope_revision(db, keys) != revision:
                raise HistoryError("MCP configuration changed; review current revision")
            profile = self._read(db, keys, connection)
            baseline = self._baseline(db, keys, connection)
            return self._status_metadata(revision, connection, profile, baseline)

    @staticmethod
    def _status_metadata(revision, connection, profile, baseline):
        if baseline is not None and baseline["revision"] > revision:
            raise HistoryError("Invalid stored review revision")
        return {
            "revision": revision, "connection": connection, "status": profile["status"],
            "review_status": ("unreviewed" if baseline is None else
                              "current" if baseline["revision"] == revision else "outdated"),
            "review_revision": None if baseline is None else baseline["revision"],
            "manifest_digest": None if baseline is None else baseline["manifest_digest"],
            "tool_count": None if baseline is None else len(baseline["fingerprints"]),
            "qualification": "not-assessed", "execution_available": False,
        }

    def summary(self, account, project, agent, revision):
        """Observe one bounded scope in a single database snapshot."""
        keys = self._scope_keys(account, project, agent)
        self._revision(revision)
        with self.history._db() as db:
            self._review_tables(db)
            db.execute("BEGIN")
            if self._scope_revision(db, keys) != revision:
                raise HistoryError("MCP configuration changed; review current revision")
            rows = db.execute(self._SELECT + " ORDER BY p.label,p.id LIMIT ?",
                              (*keys, MAX_MCP_PROFILES + 1)).fetchall()
            if len(rows) > MAX_MCP_PROFILES:
                raise HistoryError("MCP definition capacity exceeded")
            connections = []
            counts = dict.fromkeys(("unreviewed", "current", "outdated"), 0)
            for row in rows:
                profile = self._record(row)
                connection = self.history._id(profile["id"])
                baseline = self._baseline(db, keys, connection)
                status = self._status_metadata(revision, connection, profile, baseline)
                counts[status["review_status"]] += 1
                connections.append(status)
        return {
            "revision": revision, "revision_domain": "mcp-definitions",
            "scope": "agent" if agent else "project" if project else "personal",
            "review_counts": counts, "connections": connections,
            "qualification": "not-assessed", "execution_available": False,
        }

    def preview(self,account,project,agent,revision,connection,raw):
        keys=self._scope_keys(account,project,agent)
        connection=self.history._id(connection)
        self._revision(revision)
        parsed=parse_manifest(raw)
        with self.history._db() as db:
            self._review_tables(db)
            db.execute("BEGIN")
            if self._scope_revision(db,keys)!=revision:
                raise HistoryError("MCP configuration changed; review current revision")
            profile=self._read(db,keys,connection)
            baseline=self._baseline(db,keys,connection)
        old={} if baseline is None else baseline["fingerprints"]
        new={r["name"]:r["digest"] for r in parsed["tools"]}
        return {"revision":revision,"connection":connection,"status":profile["status"],
                "source":"user-supplied-offline","qualification":"not-assessed",
                "execution_available":False,"baseline_current":baseline is not None and baseline["revision"]==revision,
                "added":sorted(new.keys()-old.keys()),"removed":sorted(old.keys()-new.keys()),
                "changed":sorted(k for k in old.keys() & new.keys() if old[k]!=new[k]),
                **parsed}

    def record(self,account,project,agent,revision,connection,raw,*,expected_digest):
        keys=self._scope_keys(account,project,agent)
        connection=self.history._id(connection)
        parsed=parse_manifest(raw)
        if expected_digest!=parsed["manifest_digest"]:
            raise HistoryError("Tool manifest changed; review preview again")
        fingerprints={r["name"]:r["digest"] for r in parsed["tools"]}
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._review_tables(db)
            self._advance_mcp(db,keys,revision)
            self._read(db,keys,connection)
            db.execute("""INSERT INTO ai_mcp_tool_reviews VALUES(?,?,?,?,?,?,?)
                ON CONFLICT(account,project,agent,id) DO UPDATE SET
                definition_revision=excluded.definition_revision,manifest_digest=excluded.manifest_digest,
                fingerprints=excluded.fingerprints""",(*keys,connection,revision+1,
                parsed["manifest_digest"],_canonical(fingerprints)))
        return {"revision":revision+1,"manifest_digest":parsed["manifest_digest"],
                "tool_count":len(fingerprints),"qualification":"not-assessed","execution_available":False}

    def forget_review(self,account,project,agent,revision,connection):
        keys=self._scope_keys(account,project,agent)
        connection=self.history._id(connection)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._review_tables(db)
            self._advance_mcp(db,keys,revision)
            self._read(db,keys,connection)
            if db.execute("DELETE FROM ai_mcp_tool_reviews WHERE account=? AND project=? AND agent=? AND id=?",(*keys,connection)).rowcount!=1:
                raise HistoryError("No recorded tool review")
