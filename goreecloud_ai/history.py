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

    def append(self, account_id, conversation_id, expected_revision, prompt, answer):
        account, identifier = self._account(account_id), self._id(conversation_id)
        if type(expected_revision) is not int or expected_revision < 0:
            raise HistoryError("Invalid conversation revision")
        try:
            if not isinstance(prompt, str) or not prompt.strip() or len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES or not isinstance(answer, str) or len(answer.encode("utf-8")) > MAX_RESPONSE_BYTES:
                raise HistoryError("Invalid conversation turn")
        except UnicodeError:
            raise HistoryError("Invalid conversation encoding") from None
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            updated = db.execute("UPDATE conversations SET revision=revision+1 WHERE account=? AND id=? AND revision=?", (account,identifier,expected_revision))
            if updated.rowcount != 1:
                raise HistoryError("Conversation unavailable or changed; no turn saved")
            db.execute("INSERT INTO turns(account,id,seq,prompt,answer) VALUES (?,?,?,?,?)", (account,identifier,expected_revision+1,prompt,answer))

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
            db.execute("INSERT INTO branches(account,child,parent,through_seq) VALUES (?,?,?,?)", (account,child,identifier,through))
        return child

    def export(self, account_id, conversation_id):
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
            encoded = json.dumps(record, ensure_ascii=True, separators=(",",":"))
            if len(encoded) > MAX_EXPORT_BYTES:
                raise HistoryError("Conversation export exceeds development output limit")
            return encoded
