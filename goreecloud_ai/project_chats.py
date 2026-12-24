"""Separate owner-local project conversations; no authenticated sharing."""
import json
import re
import uuid

from .projects import ProjectStore, MAX_CONTEXT_ITEMS
from .history import HistoryError, HistoryStore
from .project_sources import ProjectSources
from .project_models import ProjectModels
from .gateway import MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES, MAX_CONTEXT_TURNS

MAX_CHATS = 16
MAX_TURNS = 100
MAX_CHAT_BYTES = 8 * 1024 * 1024
MAX_CHAT_QUERY_BYTES = 256
MAX_CHAT_SEARCH_RESULTS = 16


class ProjectChats(ProjectStore):
    @staticmethod
    def _table(db):
        ProjectStore._table(db)
        db.execute("CREATE TABLE IF NOT EXISTS project_chats (account TEXT NOT NULL, project TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(account,project,id), FOREIGN KEY(account,project) REFERENCES ai_projects(account,id))")
        db.execute("CREATE TABLE IF NOT EXISTS project_chat_turns (account TEXT NOT NULL, project TEXT NOT NULL, chat TEXT NOT NULL, seq INTEGER NOT NULL, prompt TEXT NOT NULL, answer TEXT NOT NULL, provenance TEXT NOT NULL, PRIMARY KEY(account,project,chat,seq), FOREIGN KEY(account,project,chat) REFERENCES project_chats(account,project,id))")

    @staticmethod
    def _chat_revision(db,account,project,chat):
        row=db.execute("SELECT revision FROM project_chats WHERE account=? AND project=? AND id=?",(account,project,chat)).fetchone()
        if row is None:
            raise HistoryError("Project conversation unavailable")
        return row[0]

    def read_turn(self, account, project, project_revision, chat, chat_revision, sequence):
        """Read one explicitly selected turn at the reviewed workspace and chat revisions."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        if type(sequence) is not int or not 1 <= sequence <= MAX_TURNS:
            raise HistoryError("Invalid project conversation turn number")
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            if self._require(db, account, project)[1] != project_revision:
                raise HistoryError("Project changed; review current revision")
            if self._chat_revision(db, account, project, chat) != chat_revision:
                raise HistoryError("Project conversation changed; review current revision")
            turn = db.execute(
                "SELECT prompt,answer FROM project_chat_turns "
                "WHERE account=? AND project=? AND chat=? AND seq=?",
                (account, project, chat, sequence),
            ).fetchone()
            if turn is None:
                raise HistoryError("Selected project conversation turn unavailable")
            return {"revision": project_revision, "conversation_revision": chat_revision,
                    "turn": {"sequence": sequence, "user": turn[0], "assistant": turn[1]}}

    def create_chat(self,account,project,revision):
        account,project=self._scope(account,project)
        self._revision(revision)
        chat=uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if self._require(db,account,project)[1]!=revision:
                raise HistoryError("Project changed; review current revision")
            if db.execute("SELECT COUNT(*) FROM project_chats WHERE account=? AND project=?",(account,project)).fetchone()[0]>=MAX_CHATS:
                raise HistoryError("Project conversation capacity reached")
            self._advance(db,account,project,revision)
            db.execute("INSERT INTO project_chats VALUES(?,?,?,0)",(account,project,chat))
        return chat

    @staticmethod
    def _branch_table(db):
        db.execute(
            "CREATE TABLE IF NOT EXISTS project_chat_branches ("
            "account TEXT NOT NULL, project TEXT NOT NULL, child TEXT NOT NULL, "
            "parent TEXT NOT NULL, parent_revision INTEGER NOT NULL, through_seq INTEGER NOT NULL, "
            "PRIMARY KEY(account,project,child), "
            "FOREIGN KEY(account,project,child) REFERENCES project_chats(account,project,id), "
            "FOREIGN KEY(account,project,parent) REFERENCES project_chats(account,project,id))"
        )

    def _check_fork(self, db, account, project, project_revision, chat,
                    chat_revision, through, extra_bytes=0):
        if self._require(db, account, project)[1] != project_revision:
            raise HistoryError("Project changed; review current revision")
        if self._chat_revision(db, account, project, chat) != chat_revision:
            raise HistoryError("Project conversation changed; review current revision")
        if db.execute(
            "SELECT COUNT(*) FROM project_chats WHERE account=? AND project=?",
            (account, project),
        ).fetchone()[0] >= MAX_CHATS:
            raise HistoryError("Project conversation capacity reached")
        rows = db.execute(
            "SELECT seq, length(CAST(prompt AS BLOB))+length(CAST(answer AS BLOB))"
            "+length(CAST(provenance AS BLOB)) FROM project_chat_turns "
            "WHERE account=? AND project=? AND chat=? AND seq<=? ORDER BY seq",
            (account, project, chat, through),
        ).fetchall()
        if [row[0] for row in rows] != list(range(1, through + 1)):
            raise HistoryError("Project conversation prefix unavailable")
        total = db.execute(
            "SELECT COALESCE(SUM(length(CAST(prompt AS BLOB))+length(CAST(answer AS BLOB))"
            "+length(CAST(provenance AS BLOB))),0) FROM project_chat_turns "
            "WHERE account=? AND project=?",
            (account, project),
        ).fetchone()[0]
        if total + sum(row[1] for row in rows) + extra_bytes > MAX_CHAT_BYTES:
            raise HistoryError("Project conversation byte capacity reached")

    def _write_fork(self, db, account, project, project_revision, chat,
                    chat_revision, through, child):
        self._advance(db, account, project, project_revision)
        db.execute("INSERT INTO project_chats VALUES(?,?,?,?)",
                   (account, project, child, through))
        db.execute(
            "INSERT INTO project_chat_turns(account,project,chat,seq,prompt,answer,provenance) "
            "SELECT account,project,?,seq,prompt,answer,provenance FROM project_chat_turns "
            "WHERE account=? AND project=? AND chat=? AND seq<=?",
            (child, account, project, chat, through),
        )
        db.execute("INSERT INTO project_chat_branches VALUES(?,?,?,?,?,?)",
                   (account, project, child, chat, chat_revision, through))

    def fork_chat(self, account, project, project_revision, chat, chat_revision, through):
        """Copy a reviewed complete prefix into a new chat in the same workspace."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        if type(through) is not int or not 0 <= through <= min(chat_revision, MAX_TURNS):
            raise HistoryError("Invalid project conversation branch prefix")
        child = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._branch_table(db)
            self._check_fork(db, account, project, project_revision, chat, chat_revision, through)
            self._write_fork(db, account, project, project_revision, chat, chat_revision, through, child)
        return child

    def _regeneration_snapshot(self, db, account, project, project_revision,
                               chat, chat_revision, sequence, resume):
        """Read the exact prompt and optional earlier suffix; never reuse old references."""
        self._check_fork(db, account, project, project_revision, chat,
                         chat_revision, sequence - 1)
        row = db.execute(
            "SELECT prompt FROM project_chat_turns WHERE account=? AND project=? AND chat=? AND seq=?",
            (account, project, chat, sequence),
        ).fetchone()
        if row is None:
            raise HistoryError("Selected project conversation turn unavailable")
        prompt = row[0]
        if not isinstance(prompt, str) or not prompt.strip() or len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES:
            raise HistoryError("Invalid project regeneration prompt")
        turns = []
        if resume:
            rows = db.execute(
                "SELECT prompt,answer FROM project_chat_turns WHERE account=? AND project=? AND chat=? "
                "AND seq<? ORDER BY seq DESC LIMIT ?",
                (account, project, chat, sequence, MAX_CONTEXT_TURNS),
            ).fetchall()
            turns = list(reversed(rows))
        preference = ProjectModels._settings(db, account, project)
        return prompt, turns, preference["model"]

    def regenerate_chat(self, account, project, project_revision, chat, chat_revision,
                        sequence, *, resume=False, env, reviewed=None, control=None):
        """Create a completed replacement branch, or no branch on failure."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        if type(sequence) is not int or not 1 <= sequence <= min(chat_revision, MAX_TURNS):
            raise HistoryError("Invalid project regeneration turn")
        if type(resume) is not bool:
            raise HistoryError("Invalid project regeneration context option")
        if reviewed is not None and resume:
            raise HistoryError("Reviewed regeneration permits only the selected prompt")
        if control is not None:
            control.check()
        profile = self.history.accounts.get(account)
        with self.history._db() as db:
            self._table(db)
            ProjectModels._model_table(db)
            db.execute("BEGIN")
            prompt, turns, preference = self._regeneration_snapshot(
                db, account, project, project_revision, chat, chat_revision, sequence, resume)
            model = profile.model if preference is None else preference
            alias = "default" if preference is None else "project-default"
            if reviewed is not None and (profile,prompt,model) != reviewed:
                raise HistoryError("Reviewed regeneration prompt or model changed")
            provenance = {
                "project_revision": project_revision, "item_ids": [], "instructions_included": False,
                **HistoryStore._provenance(model, alias),
                "regenerated_from": {"conversation": chat, "conversation_revision": chat_revision,
                                     "sequence": sequence},
                "history_requested": resume,
            }
            if preference is not None:
                provenance["model_scope"] = "project"
            meta = json.dumps(provenance, ensure_ascii=True, separators=(",", ":"))
            self._check_fork(db, account, project, project_revision, chat,
                             chat_revision, sequence - 1,
                             extra_bytes=len(prompt.encode("utf-8")) + len(meta.encode("utf-8")))
        # No transaction is held across inference. The existing transport owns
        # context bounds, model validation, timeouts and loopback admission.
        if control is not None:
            control.check()
        gateway = profile.gateway(env)
        if control is not None:
            control.watch(gateway)
        answer = gateway.chat_with_history(model, prompt, turns) if resume else gateway.chat(model, prompt)
        if control is not None:
            control.check()
        if not isinstance(answer, str) or "\x00" in answer or len(answer.encode("utf-8")) > MAX_RESPONSE_BYTES:
            raise HistoryError("Invalid project regeneration response")
        size = sum(len(value.encode("utf-8")) for value in (prompt, answer, meta))
        child = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._branch_table(db)
            ProjectModels._model_table(db)
            current = self._regeneration_snapshot(
                db, account, project, project_revision, chat, chat_revision, sequence, resume)
            if current != (prompt, turns, preference) or self.history.accounts.get(account) != profile:
                raise HistoryError("Project regeneration selection changed; no branch saved")
            self._check_fork(db, account, project, project_revision, chat,
                             chat_revision, sequence - 1, extra_bytes=size)
            if control is not None:
                control.begin_save()
            self._write_fork(db, account, project, project_revision, chat,
                             chat_revision, sequence - 1, child)
            db.execute("UPDATE project_chats SET revision=? WHERE account=? AND project=? AND id=?",
                       (sequence, account, project, child))
            db.execute("INSERT INTO project_chat_turns VALUES(?,?,?,?,?,?,?)",
                       (account, project, child, sequence, prompt, answer, meta))
        return child

    def chat_lineage(self, account, project, chat):
        """Return direct-parent metadata only, not conversation content."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        with self.history._db() as db:
            self._table(db)
            self._branch_table(db)
            db.execute("BEGIN")
            _, revision = self._require(db, account, project)
            chat_revision = self._chat_revision(db, account, project, chat)
            row = db.execute(
                "SELECT parent,parent_revision,through_seq FROM project_chat_branches "
                "WHERE account=? AND project=? AND child=?",
                (account, project, chat),
            ).fetchone()
            return {"revision": revision, "conversation_revision": chat_revision,
                    "parent": None if row is None else {
                        "conversation": row[0], "conversation_revision": row[1],
                        "through": row[2]}}

    def related_chats(self, account, project, chat, project_revision, chat_revision):
        """Return direct lineage references only at the reviewed revisions."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        with self.history._db() as db:
            self._table(db)
            self._branch_table(db)
            db.execute("BEGIN")
            if self._require(db, account, project)[1] != project_revision:
                raise HistoryError("Project changed; refresh before navigation")
            if self._chat_revision(db, account, project, chat) != chat_revision:
                raise HistoryError("Conversation changed; refresh before navigation")
            rows = db.execute(
                "SELECT child,parent,parent_revision,through_seq FROM project_chat_branches "
                "WHERE account=? AND project=? AND (child=? OR parent=?) "
                "ORDER BY child LIMIT ?", (account,project,chat,chat,MAX_CHATS+1)
            ).fetchall()
            if len(rows) >= MAX_CHATS:
                raise HistoryError("Related conversation capacity exceeded")
            relations = []
            for child,parent,previous,through in rows:
                self.history._id(child)
                self.history._id(parent)
                child_revision = self._chat_revision(db,account,project,child)
                current_parent = self._chat_revision(db,account,project,parent)
                if (child == parent or type(previous) is not int or type(through) is not int
                        or not 0 <= through <= min(previous,child_revision)
                        or not previous <= current_parent <= MAX_TURNS
                        or not child_revision <= MAX_TURNS):
                    raise HistoryError("Conversation lineage is inconsistent")
                is_parent = child == chat
                relations.append({
                    "relation": "parent" if is_parent else "branch",
                    "conversation": parent if is_parent else child,
                    "conversation_revision": current_parent if is_parent else child_revision,
                    "parent_revision": previous, "through": through,
                })
            return sorted(relations,key=lambda item:(item["relation"] != "parent",item["conversation"]))

    def compare_regeneration(self, account, project, project_revision, original,
                             original_revision, alternative, alternative_revision):
        """Read an exact direct regeneration pair in one consistent snapshot."""
        account, project = self._scope(account, project)
        original, alternative = self.history._id(original), self.history._id(alternative)
        for revision in (project_revision, original_revision, alternative_revision):
            self._revision(revision)
        if original == alternative:
            raise HistoryError("Select a distinct regenerated conversation")
        with self.history._db() as db:
            self._table(db)
            self._branch_table(db)
            db.execute("BEGIN")
            if self._require(db, account, project)[1] != project_revision:
                raise HistoryError("Project changed; refresh before comparison")
            if (self._chat_revision(db, account, project, original) != original_revision or
                    self._chat_revision(db, account, project, alternative) != alternative_revision):
                raise HistoryError("Conversation changed; refresh before comparison")
            branch = db.execute(
                "SELECT parent_revision,through_seq FROM project_chat_branches "
                "WHERE account=? AND project=? AND child=? AND parent=?",
                (account,project,alternative,original)).fetchone()
            if branch is None:
                raise HistoryError("Select a direct regenerated branch")
            previous, through = branch
            if (type(previous) is not int or type(through) is not int or
                    not 0 <= through < previous <= original_revision <= MAX_TURNS or
                    not through < alternative_revision <= MAX_TURNS):
                raise HistoryError("No comparable regenerated turn")
            seq = through + 1
            rows = []
            for chat in (original, alternative):
                row = db.execute(
                    "SELECT prompt,answer,provenance FROM project_chat_turns "
                    "WHERE account=? AND project=? AND chat=? AND seq=?",
                    (account,project,chat,seq)).fetchone()
                if row is None:
                    raise HistoryError("Comparable turn unavailable")
                prompt, answer, meta = row
                try:
                    if (not isinstance(meta,str) or len(meta.encode("utf-8")) > MAX_PROMPT_BYTES
                            or not isinstance(prompt,str) or not isinstance(answer,str)
                            or not prompt.strip() or "\x00" in prompt or "\x00" in answer
                            or len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES
                            or len(answer.encode("utf-8")) > MAX_RESPONSE_BYTES):
                        raise ValueError()
                    provenance = json.loads(meta)
                    if not isinstance(provenance,dict):
                        raise ValueError()
                except (ValueError, UnicodeError, RecursionError):
                    raise HistoryError("Invalid comparable turn data") from None
                rows.append((prompt,answer,provenance))
            source, child = rows
            expected = {"conversation":original,"conversation_revision":previous,"sequence":seq}
            lineage = child[2].get("regenerated_from")
            if (not isinstance(lineage,dict) or type(lineage.get("sequence")) is not int
                    or type(lineage.get("conversation_revision")) is not int
                    or lineage != expected or source[0] != child[0]):
                raise HistoryError("No verified regeneration pair")
            return {"sequence":seq,"prompt":source[0],"original":source[1],
                    "alternative":child[1],"original_id":original,"alternative_id":alternative,
                    "original_revision":original_revision,"alternative_revision":alternative_revision,
                    "project_revision":project_revision}

    def turn_provenance(self, account, project, project_revision, chat, chat_revision, sequence):
        """Read only saved request metadata, not current settings or source bodies."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        if type(sequence) is not int or not 1 <= sequence <= min(chat_revision, MAX_TURNS):
            raise HistoryError("Invalid provenance turn")
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            if self._require(db,account,project)[1] != project_revision:
                raise HistoryError("Project changed; refresh before inspection")
            if self._chat_revision(db,account,project,chat) != chat_revision:
                raise HistoryError("Conversation changed; refresh before inspection")
            row = db.execute(
                "SELECT provenance FROM project_chat_turns WHERE account=? AND project=? AND chat=? AND seq=?",
                (account,project,chat,sequence)).fetchone()
            if row is None:
                raise HistoryError("Saved turn unavailable")
            try:
                raw = row[0]
                if not isinstance(raw,str) or len(raw.encode("utf-8")) > MAX_PROMPT_BYTES:
                    raise ValueError()
                meta = json.loads(raw)
                if not isinstance(meta,dict):
                    raise ValueError()
                result = {}
                if "requested_model" in meta or "model_alias" in meta:
                    model = HistoryStore._provenance(meta.get("requested_model"),meta.get("model_alias"))
                    if model is None:
                        raise ValueError()
                    result.update(model)
                if "model_scope" in meta:
                    if meta["model_scope"] != "project" or result.get("model_alias") != "project-default":
                        raise ValueError()
                    result["model_scope"] = "project"
                if "project_revision" in meta:
                    revision = meta["project_revision"]
                    self._revision(revision)
                    if revision > project_revision:
                        raise ValueError()
                    result["project_revision"] = revision
                if "instructions_included" in meta:
                    if type(meta["instructions_included"]) is not bool:
                        raise ValueError()
                    result["instructions_included"] = meta["instructions_included"]
                if "item_ids" in meta:
                    ids = meta["item_ids"]
                    if not isinstance(ids,list) or len(ids)>MAX_CONTEXT_ITEMS:
                        raise ValueError()
                    result["item_ids"] = [self.history._id(i) for i in ids]
                if "source_refs" in meta:
                    refs = meta["source_refs"]
                    if not isinstance(refs,list) or len(refs)+len(result.get("item_ids",[]))>MAX_CONTEXT_ITEMS:
                        raise ValueError()
                    result["source_refs"] = []
                    for ref in refs:
                        if (not isinstance(ref,dict) or set(ref)!={"id","sha256"}
                                or not isinstance(ref["sha256"],str)
                                or not re.fullmatch(r"[0-9a-f]{64}",ref["sha256"])):
                            raise ValueError()
                        result["source_refs"].append({"id":self.history._id(ref["id"]),"sha256":ref["sha256"]})
                if "replayed_turns" in meta:
                    turns = meta["replayed_turns"]
                    if (not isinstance(turns,list) or len(turns)>MAX_CONTEXT_TURNS or len(turns)>=sequence
                            or any(type(n) is not int for n in turns)
                            or turns != list(range(sequence-len(turns),sequence))):
                        raise ValueError()
                    result["replayed_turns"] = turns
                if "regenerated_from" in meta:
                    ref = meta["regenerated_from"]
                    if not isinstance(ref,dict) or set(ref)!={"conversation","conversation_revision","sequence"}:
                        raise ValueError()
                    self._revision(ref["conversation_revision"])
                    if type(ref["sequence"]) is not int or not 1<=ref["sequence"]<=ref["conversation_revision"]<=MAX_TURNS:
                        raise ValueError()
                    result["regenerated_from"] = {"conversation":self.history._id(ref["conversation"]),
                        "conversation_revision":ref["conversation_revision"],"sequence":ref["sequence"]}
                if "history_requested" in meta:
                    if type(meta["history_requested"]) is not bool:
                        raise ValueError()
                    result["history_requested"] = meta["history_requested"]
            except (ValueError,UnicodeError,RecursionError,HistoryError):
                raise HistoryError("Saved provenance is invalid or unavailable") from None
            return result

    def browse_snapshot(self, account, project):
        """Return bounded metadata only from one consistent workspace snapshot."""
        account, project = self._scope(account, project)
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            name, revision = self._require(db, account, project)
            rows = db.execute(
                "SELECT id,revision FROM project_chats WHERE account=? AND project=? "
                "ORDER BY rowid DESC LIMIT ?", (account, project, MAX_CHATS+1)).fetchall()
            if len(rows) > MAX_CHATS:
                raise HistoryError("Project conversation capacity exceeded")
            chats = []
            for chat, chat_revision in rows:
                self.history._id(chat)
                if type(chat_revision) is not int or not 0 <= chat_revision <= MAX_TURNS:
                    raise HistoryError("Invalid project conversation revision")
                sequences = [row[0] for row in db.execute(
                    "SELECT seq FROM project_chat_turns WHERE account=? AND project=? "
                    "AND chat=? ORDER BY seq LIMIT ?", (account, project, chat, MAX_TURNS+1))]
                if sequences != list(range(1, chat_revision+1)):
                    raise HistoryError("Project conversation turn index inconsistent")
                chats.append({"id":chat,"revision":chat_revision,"turns":sequences})
            return {"name":name,"revision":revision,"chats":chats}

    def list_chats(self,account,project):
        account,project=self._scope(account,project)
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            self._require(db,account,project)
            rows=db.execute("SELECT id,revision FROM project_chats WHERE account=? AND project=? ORDER BY rowid DESC",(account,project)).fetchall()
            return [{"id":i,"revision":r} for i,r in rows]

    def search_chats(self, account, project, project_revision, query, *, limit=MAX_CHAT_SEARCH_RESULTS):
        """Find scoped turn references without returning text or replaying context."""
        account, project = self._scope(account, project)
        self._revision(project_revision)
        if not isinstance(query, str) or not query.strip() or not query.isprintable():
            raise HistoryError("Invalid project conversation search query")
        try:
            if len(query.encode("utf-8")) > MAX_CHAT_QUERY_BYTES:
                raise HistoryError("Project conversation search query exceeds size limit")
        except UnicodeError:
            raise HistoryError("Invalid project conversation search encoding") from None
        if type(limit) is not int or not 1 <= limit <= MAX_CHAT_SEARCH_RESULTS:
            raise HistoryError("Invalid project conversation search result limit")

        needle = query.casefold()
        max_turns = MAX_CHATS * MAX_TURNS
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            _, current = self._require(db, account, project)
            if current != project_revision:
                raise HistoryError("Project changed; review current revision")
            count, size = db.execute(
                "SELECT COUNT(*), COALESCE(SUM(length(CAST(prompt AS BLOB)) + "
                "length(CAST(answer AS BLOB))),0) FROM project_chat_turns WHERE account=? AND project=?",
                (account, project),
            ).fetchone()
            if count > max_turns or size > MAX_CHAT_BYTES:
                raise HistoryError("Project conversation search capacity exceeded")
            rows = db.execute(
                "SELECT t.chat,c.revision,t.seq,t.prompt,t.answer FROM project_chat_turns AS t "
                "JOIN project_chats AS c ON (c.account,c.project,c.id)=(t.account,t.project,t.chat) "
                "WHERE t.account=? AND t.project=? ORDER BY t.chat,t.seq LIMIT ?",
                (account, project, max_turns),
            )
            matches = []
            truncated = False
            for chat, chat_revision, sequence, prompt, answer in rows:
                if needle in prompt.casefold() or needle in answer.casefold():
                    if len(matches) == limit:
                        truncated = True
                        break
                    matches.append({"conversation": chat, "conversation_revision": chat_revision,
                                    "sequence": sequence})
            return {"revision": current, "matches": matches, "truncated": truncated}

    def read_chat(self,account,project,chat,limit=None):
        if limit is None:
            limit=MAX_TURNS
        account,project=self._scope(account,project)
        chat=self.history._id(chat)
        if type(limit) is not int or not 0<=limit<=MAX_TURNS:
            raise HistoryError("Invalid project history limit")
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            revision=self._chat_revision(db,account,project,chat)
            rows=db.execute("SELECT seq,prompt,answer,provenance FROM project_chat_turns WHERE account=? AND project=? AND chat=? ORDER BY seq DESC LIMIT ?",(account,project,chat,limit)).fetchall()
            return revision,[{"sequence":seq,"user":p,"assistant":a,"provenance":json.loads(meta)} for seq,p,a,meta in reversed(rows)]

    def share_project_copy(self, account, project, project_revision, chat, chat_revision, sequences):
        """Export only selected turn text from one reviewed project snapshot."""
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        chosen = self.history._copy_selection(chat_revision, sequences)
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            if self._require(db, account, project)[1] != project_revision:
                raise HistoryError("Project changed; review current revision")
            if self._chat_revision(db, account, project, chat) != chat_revision:
                raise HistoryError("Project conversation changed; review current revision")
            placeholders = ",".join("?" for _ in chosen)
            rows = db.execute(
                "SELECT seq,prompt,answer FROM project_chat_turns "
                f"WHERE account=? AND project=? AND chat=? AND seq IN ({placeholders}) ORDER BY seq",
                (account, project, chat, *chosen),
            ).fetchall()
            return self.history._encode_chat_copy(rows, chosen)

    def append_chat(self,account,project,project_revision,chat,chat_revision,prompt,answer,*,items=(),include_instructions=False,sources=(),requested_model,model_alias,project_model=False,replayed_turns=()):
        account,project=self._scope(account,project)
        chat=self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        if type(include_instructions) is not bool or not isinstance(items,(list,tuple)) or not isinstance(sources,(list,tuple)) or len(items)+len(sources)>MAX_CONTEXT_ITEMS:
            raise HistoryError("Invalid project context selection")
        chosen=[self.history._id(item) for item in items]
        source_refs=[]
        for source in sources:
            if not isinstance(source,dict) or set(source)!={"id","sha256"} or not isinstance(source["sha256"],str) or re.fullmatch(r"[0-9a-f]{64}",source["sha256"]) is None:
                raise HistoryError("Invalid project source provenance")
            source_refs.append({"id":self.history._id(source["id"]),"sha256":source["sha256"]})
        combined=chosen+[source["id"] for source in source_refs]
        if len(set(combined))!=len(combined):
            raise HistoryError("Duplicate project reference")
        if not isinstance(prompt,str) or not prompt.strip() or not isinstance(answer,str):
            raise HistoryError("Invalid project conversation turn")
        try:
            if len(prompt.encode("utf-8"))>MAX_PROMPT_BYTES or len(answer.encode("utf-8"))>MAX_RESPONSE_BYTES:
                raise HistoryError("Project conversation turn exceeds size limit")
        except UnicodeError:
            raise HistoryError("Invalid project conversation encoding") from None
        model=HistoryStore._provenance(requested_model,model_alias)
        if model is None:
            raise HistoryError("Requested model required")
        if type(project_model) is not bool or (project_model and model_alias != "project-default"):
            raise HistoryError("Invalid project model provenance")
        provenance={"project_revision":project_revision,"item_ids":chosen,"instructions_included":include_instructions,**model}
        if (not isinstance(replayed_turns,(list,tuple)) or len(replayed_turns)>MAX_CONTEXT_TURNS
                or any(type(n) is not int for n in replayed_turns)
                or list(replayed_turns)!=list(range(chat_revision-len(replayed_turns)+1,chat_revision+1))
                or len(replayed_turns)>chat_revision):
            raise HistoryError("Invalid replayed conversation turn selection")
        if replayed_turns:
            provenance["replayed_turns"] = list(replayed_turns)
        if project_model:
            provenance["model_scope"] = "project"
        if source_refs:
            provenance["source_refs"]=source_refs
        meta=json.dumps(provenance,ensure_ascii=True,separators=(",",":"))
        size=sum(len(x.encode("utf-8")) for x in (prompt,answer,meta))
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if source_refs:
                ProjectSources._source_table(db)
            if self._require(db,account,project)[1]!=project_revision:
                raise HistoryError("Project changed; no turn saved")
            if self._chat_revision(db,account,project,chat)!=chat_revision:
                raise HistoryError("Project conversation changed; no turn saved")
            if project_model:
                ProjectModels._model_table(db)
                if ProjectModels._settings(db,account,project)["model"] != requested_model:
                    raise HistoryError("Project model changed; no turn saved")
            if chat_revision>=MAX_TURNS:
                raise HistoryError("Project conversation turn capacity reached")
            if replayed_turns:
                rows = db.execute(
                    "SELECT seq FROM project_chat_turns WHERE account=? AND project=? AND chat=? "
                    "AND seq>=? ORDER BY seq",(account,project,chat,replayed_turns[0])).fetchall()
                if [row[0] for row in rows] != list(replayed_turns):
                    raise HistoryError("Selected replayed conversation turns unavailable")
            if include_instructions and not self._instructions(db,account,project):
                raise HistoryError("Selected project instructions unavailable")
            for item in chosen:
                if db.execute("SELECT 1 FROM ai_project_items WHERE account=? AND project=? AND id=?",(account,project,item)).fetchone() is None:
                    raise HistoryError("Selected project item unavailable")
            for source in source_refs:
                reference=ProjectSources._selected_reference(db,account,project,source["id"])
                if reference["sha256"]!=source["sha256"]:
                    raise HistoryError("Selected project source changed; no turn saved")
            total=db.execute("SELECT COALESCE(SUM(length(CAST(prompt AS BLOB))+length(CAST(answer AS BLOB))+length(CAST(provenance AS BLOB))),0) FROM project_chat_turns WHERE account=? AND project=?",(account,project)).fetchone()[0]
            if total+size>MAX_CHAT_BYTES:
                raise HistoryError("Project conversation byte capacity reached")
            db.execute("UPDATE project_chats SET revision=revision+1 WHERE account=? AND project=? AND id=?",(account,project,chat))
            db.execute("INSERT INTO project_chat_turns VALUES(?,?,?,?,?,?,?)",(account,project,chat,chat_revision+1,prompt,answer,meta))
