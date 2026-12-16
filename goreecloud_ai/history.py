"""Opt-in owner-local conversation history; not authenticated tenant storage."""
from contextlib import contextmanager
import os
import json
import re
import sqlite3
import stat
import uuid

from .accounts import AccountStore, AccountError
from .gateway import MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES

MAX_PORTABLE_TURNS = 100
MAX_PORTABLE_TEXT_BYTES = 4 * 1024 * 1024
MAX_EXPORT_BYTES = 16 * 1024 * 1024

class HistoryError(RuntimeError):
    pass

class HistoryStore:
    def __init__(self, accounts: AccountStore):
        self.accounts = accounts

    @contextmanager
    def _db(self):
        root = self.accounts._open()
        db = None
        try:
            # The trusted parent and private OS-owned account directory are the boundary.
            fd = os.open("conversations.sqlite3", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600, dir_fd=root)
            try:
                st = os.fstat(fd)
                if not stat.S_ISREG(st.st_mode) or st.st_uid != os.getuid() or stat.S_IMODE(st.st_mode) != 0o600 or st.st_nlink != 1:
                    raise HistoryError("Conversation database must be a private regular file")
            finally:
                os.close(fd)
            db = sqlite3.connect(self.accounts.root / "conversations.sqlite3", timeout=5)
            db.execute("PRAGMA foreign_keys=ON")
            db.execute("CREATE TABLE IF NOT EXISTS conversations (account TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(account,id))")
            db.execute("CREATE TABLE IF NOT EXISTS turns (account TEXT NOT NULL, id TEXT NOT NULL, seq INTEGER NOT NULL, prompt TEXT NOT NULL, answer TEXT NOT NULL, PRIMARY KEY(account,id,seq), FOREIGN KEY(account,id) REFERENCES conversations(account,id))")
            db.execute("CREATE TABLE IF NOT EXISTS branches (account TEXT NOT NULL, child TEXT NOT NULL, parent TEXT NOT NULL, through_seq INTEGER NOT NULL, PRIMARY KEY(account,child), FOREIGN KEY(account,child) REFERENCES conversations(account,id), FOREIGN KEY(account,parent) REFERENCES conversations(account,id))")
            db.execute("CREATE TABLE IF NOT EXISTS turn_models (account TEXT NOT NULL, id TEXT NOT NULL, seq INTEGER NOT NULL, requested_model TEXT NOT NULL, model_alias TEXT NOT NULL, PRIMARY KEY(account,id,seq), FOREIGN KEY(account,id,seq) REFERENCES turns(account,id,seq))")
            with db:
                yield db
        except (OSError, sqlite3.Error):
            raise HistoryError("Conversation storage unavailable") from None
        finally:
            if db is not None:
                db.close()
            os.close(root)

    def _account(self, account_id):
        return self.accounts.get(account_id).id

    @staticmethod
    def _id(conversation_id):
        if not isinstance(conversation_id, str) or not re.fullmatch(r"[0-9a-f]{32}", conversation_id):
            raise HistoryError("Invalid conversation identifier")
        return conversation_id

    def create(self, account_id):
        account = self._account(account_id)
        identifier = uuid.uuid4().hex
        with self._db() as db:
            db.execute("INSERT INTO conversations(account,id) VALUES (?,?)", (account, identifier))
        return identifier

    def list(self, account_id):
        account = self._account(account_id)
        with self._db() as db:
            return db.execute("SELECT id, revision FROM conversations WHERE account=? ORDER BY rowid DESC LIMIT 100", (account,)).fetchall()

    def read(self, account_id, conversation_id, limit=100):
        if type(limit) is not int or not 0 <= limit <= 100:
            raise HistoryError("Invalid history limit")
        account, identifier = self._account(account_id), self._id(conversation_id)
        with self._db() as db:
            db.execute("BEGIN")
            row = db.execute("SELECT revision FROM conversations WHERE account=? AND id=?", (account, identifier)).fetchone()
            if row is None:
                raise HistoryError("Conversation unavailable for selected account")
            turns = db.execute("SELECT prompt,answer FROM turns WHERE account=? AND id=? ORDER BY seq DESC LIMIT ?", (account,identifier,limit)).fetchall()
            return row[0], list(reversed(turns))

    @staticmethod
    def _provenance(model, alias):
        if model is None and alias is None:
            return None
        if (not isinstance(model,str) or not 1<=len(model)<=256
                or not model.isprintable() or model!=model.strip()
                or not isinstance(alias,str) or not re.fullmatch(r"[a-z][a-z0-9-]{0,31}",alias,re.ASCII)):
            raise HistoryError("Invalid requested model provenance")
        try:
            model.encode("utf-8")
        except UnicodeError:
            raise HistoryError("Invalid requested model encoding") from None
        return {"requested_model":model,"model_alias":alias}

    @classmethod
    def _records(cls, db, account, identifier, limit):
        rows=db.execute("SELECT t.seq,t.prompt,t.answer,m.requested_model,m.model_alias FROM turns t LEFT JOIN turn_models m ON (t.account=m.account AND t.id=m.id AND t.seq=m.seq) WHERE t.account=? AND t.id=? ORDER BY t.seq DESC LIMIT ?",(account,identifier,limit)).fetchall()
        return [{"sequence":seq,"user":prompt,"assistant":answer,"model_provenance":cls._provenance(model,alias)} for seq,prompt,answer,model,alias in reversed(rows)]

    def read_records(self, account_id, conversation_id, limit=100):
        if type(limit) is not int or not 0<=limit<=100:
            raise HistoryError("Invalid history limit")
        account,identifier=self._account(account_id),self._id(conversation_id)
        with self._db() as db:
            db.execute("BEGIN")
            row=db.execute("SELECT revision FROM conversations WHERE account=? AND id=?",(account,identifier)).fetchone()
            if row is None:
                raise HistoryError("Conversation unavailable for selected account")
            return row[0],self._records(db,account,identifier,limit)

    def append(self, account_id, conversation_id, expected_revision, prompt, answer, *, requested_model=None, model_alias=None):
        account, identifier = self._account(account_id), self._id(conversation_id)
        if type(expected_revision) is not int or not 0<=expected_revision<2**63-1:
            raise HistoryError("Invalid conversation revision")
        try:
            if not isinstance(prompt, str) or not prompt.strip() or len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES or not isinstance(answer, str) or len(answer.encode("utf-8")) > MAX_RESPONSE_BYTES:
                raise HistoryError("Invalid conversation turn")
        except UnicodeError:
            raise HistoryError("Invalid conversation encoding") from None
        provenance=self._provenance(requested_model,model_alias)
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            updated = db.execute("UPDATE conversations SET revision=revision+1 WHERE account=? AND id=? AND revision=?", (account,identifier,expected_revision))
            if updated.rowcount != 1:
                raise HistoryError("Conversation unavailable or changed; no turn saved")
            db.execute("INSERT INTO turns(account,id,seq,prompt,answer) VALUES (?,?,?,?,?)", (account,identifier,expected_revision+1,prompt,answer))
            if provenance is not None:
                db.execute("INSERT INTO turn_models VALUES (?,?,?,?,?)",(account,identifier,expected_revision+1,requested_model,model_alias))

    @staticmethod
    def _prefix(db, account, identifier, through):
        if type(through) is not int or not 0 <= through <= MAX_PORTABLE_TURNS:
            raise HistoryError("Conversation prefix exceeds development turn limit")
        row = db.execute("SELECT revision FROM conversations WHERE account=? AND id=?", (account,identifier)).fetchone()
        if row is None or through > row[0]:
            raise HistoryError("Conversation or requested prefix unavailable for selected account")
        count, low, high, size = db.execute(
            "SELECT COUNT(*), MIN(seq), MAX(seq), COALESCE(SUM(length(CAST(prompt AS BLOB))+length(CAST(answer AS BLOB))),0) FROM turns WHERE account=? AND id=? AND seq<=?",
            (account,identifier,through)).fetchone()
        if count != through or (through and (low != 1 or high != through)):
            raise HistoryError("Conversation prefix is incomplete")
        if size > MAX_PORTABLE_TEXT_BYTES:
            raise HistoryError("Conversation prefix exceeds development byte limit")

    def fork(self, account_id, conversation_id, through):
        """Create an independent same-account branch, copying a complete prefix atomically."""
        account, identifier = self._account(account_id), self._id(conversation_id)
        child = uuid.uuid4().hex
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._prefix(db, account, identifier, through)
            db.execute("INSERT INTO conversations(account,id,revision) VALUES (?,?,?)", (account,child,through))
            db.execute("INSERT INTO turns(account,id,seq,prompt,answer) SELECT account,?,seq,prompt,answer FROM turns WHERE account=? AND id=? AND seq<=?", (child,account,identifier,through))
            db.execute("INSERT INTO turn_models(account,id,seq,requested_model,model_alias) SELECT account,?,seq,requested_model,model_alias FROM turn_models WHERE account=? AND id=? AND seq<=?",(child,account,identifier,through))
            db.execute("INSERT INTO branches(account,child,parent,through_seq) VALUES (?,?,?,?)", (account,child,identifier,through))
        return child

    def export(self, account_id, conversation_id, *, include_models=False):
        """Return a complete bounded versioned JSON snapshot; never include profile settings."""
        account, identifier = self._account(account_id), self._id(conversation_id)
        with self._db() as db:
            db.execute("BEGIN")
            row = db.execute("SELECT revision FROM conversations WHERE account=? AND id=?", (account,identifier)).fetchone()
            if row is None:
                raise HistoryError("Conversation unavailable for selected account")
            revision = row[0]
            self._prefix(db, account, identifier, revision)
            lineage = db.execute("SELECT parent,through_seq FROM branches WHERE account=? AND child=?", (account,identifier)).fetchone()
            turns = db.execute("SELECT prompt,answer FROM turns WHERE account=? AND id=? ORDER BY seq", (account,identifier)).fetchall()
            record = {"format":"goreecloud-ai-conversation","version":1,"conversation_id":identifier,"revision":revision,
                      "branch":None if lineage is None else {"parent_id":lineage[0],"through_turn":lineage[1]},
                      "turns":[{"user":prompt,"assistant":answer} for prompt,answer in turns]}
            if include_models:
                record["version"]=2
                record["turns"]=self._records(db,account,identifier,MAX_PORTABLE_TURNS)
            encoded = json.dumps(record, ensure_ascii=True, separators=(",",":"))
            if len(encoded) > MAX_EXPORT_BYTES:
                raise HistoryError("Conversation export exceeds development output limit")
            return encoded

    @staticmethod
    def _copy_selection(expected_revision, sequences):
        if type(expected_revision) is not int or not 0<=expected_revision<=2**63-1:
            raise HistoryError("Invalid conversation revision")
        if (not isinstance(sequences,(list,tuple)) or not 1<=len(sequences)<=20
                or any(type(n) is not int or not 1<=n<=expected_revision for n in sequences)
                or len(set(sequences))!=len(sequences)):
            raise HistoryError("Select one to twenty distinct complete turns")
        return sorted(sequences)

    @staticmethod
    def _encode_chat_copy(rows, chosen):
        if [row[0] for row in rows]!=chosen:
            raise HistoryError("Selected conversation turns unavailable")
        if sum(len(p.encode("utf-8"))+len(a.encode("utf-8")) for _,p,a in rows)>MAX_PORTABLE_TEXT_BYTES:
            raise HistoryError("Conversation copy exceeds text limit")
        result=json.dumps({"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":p,"assistant":a} for _,p,a in rows]},ensure_ascii=True,separators=(",",":"))
        if len(result)>MAX_EXPORT_BYTES:
            raise HistoryError("Conversation copy exceeds output limit")
        return result

    def share_copy(self, account_id, conversation_id, expected_revision, sequences):
        """Return a minimized snapshot of explicitly selected complete turns."""
        account,identifier=self._account(account_id),self._id(conversation_id)
        chosen=self._copy_selection(expected_revision,sequences)
        with self._db() as db:
            db.execute("BEGIN")
            row=db.execute("SELECT revision FROM conversations WHERE account=? AND id=?",(account,identifier)).fetchone()
            if row is None or row[0]!=expected_revision:
                raise HistoryError("Conversation unavailable or changed; review current revision")
            rows=db.execute("SELECT seq,prompt,answer FROM turns WHERE account=? AND id=? AND seq IN ("+",".join("?" for _ in chosen)+") ORDER BY seq",(account,identifier,*chosen)).fetchall()
            return self._encode_chat_copy(rows,chosen)

    def import_chat_copy(self, account_id, raw):
        """Import a reviewed, untrusted chat copy atomically without model execution."""
        account=self._account(account_id)
        if type(raw) is not bytes or len(raw)>MAX_EXPORT_BYTES:
            raise HistoryError("Invalid chat copy size")
        def unique(pairs):
            result={}
            for key,value in pairs:
                if key in result:
                    raise ValueError("Duplicate field")
                result[key]=value
            return result
        try:
            data=json.loads(raw.decode("utf-8"),object_pairs_hook=unique)
            if (not isinstance(data,dict) or set(data)!={"format","version","turns"}
                    or data["format"]!="goreecloud-ai-chat-copy" or type(data["version"]) is not int or data["version"]!=1
                    or not isinstance(data["turns"],list) or not 1<=len(data["turns"])<=20):
                raise ValueError("Invalid chat copy schema")
            turns=[]
            size=0
            for turn in data["turns"]:
                if not isinstance(turn,dict) or set(turn)!={"user","assistant"}:
                    raise ValueError("Invalid chat copy turn")
                prompt,answer=turn["user"],turn["assistant"]
                if not isinstance(prompt,str) or not prompt.strip() or not isinstance(answer,str):
                    raise ValueError("Invalid chat copy text")
                pbytes,abytes=len(prompt.encode("utf-8")),len(answer.encode("utf-8"))
                size+=pbytes+abytes
                if pbytes>MAX_PROMPT_BYTES or abytes>MAX_RESPONSE_BYTES or size>MAX_PORTABLE_TEXT_BYTES:
                    raise ValueError("Chat copy exceeds text limit")
                turns.append((prompt,answer))
        except (ValueError,TypeError,RecursionError):
            raise HistoryError("Invalid chat copy") from None
        identifier=uuid.uuid4().hex
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("INSERT INTO conversations(account,id,revision) VALUES(?,?,?)",(account,identifier,len(turns)))
            db.executemany("INSERT INTO turns(account,id,seq,prompt,answer) VALUES(?,?,?,?,?)",[(account,identifier,i,p,a) for i,(p,a) in enumerate(turns,1)])
        return identifier
