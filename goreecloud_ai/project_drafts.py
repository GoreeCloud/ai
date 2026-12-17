"""Explicit owner-local prompt checkpoints; no automatic save or transmission."""
from dataclasses import dataclass
import uuid

from .gateway import MAX_PROMPT_BYTES
from .history import HistoryError
from .project_chats import ProjectChats


@dataclass(frozen=True)
class Draft:
    token: str
    project_revision: int
    chat_revision: int
    prompt: str


class ProjectDrafts(ProjectChats):
    @staticmethod
    def _table(db):
        ProjectChats._table(db)
        db.execute(
            "CREATE TABLE IF NOT EXISTS project_chat_drafts ("
            "account TEXT NOT NULL, project TEXT NOT NULL, chat TEXT NOT NULL, "
            "token TEXT NOT NULL, project_revision INTEGER NOT NULL, "
            "chat_revision INTEGER NOT NULL, prompt TEXT NOT NULL, "
            "PRIMARY KEY(account,project,chat), FOREIGN KEY(account,project,chat) "
            "REFERENCES project_chats(account,project,id) ON DELETE CASCADE)"
        )

    def _target(self, db, account, project, chat):
        return self._require(db, account, project)[1], self._chat_revision(db, account, project, chat)

    @staticmethod
    def _read(db, account, project, chat):
        row = db.execute(
            "SELECT token,project_revision,chat_revision,prompt FROM project_chat_drafts "
            "WHERE account=? AND project=? AND chat=?", (account,project,chat)
        ).fetchone()
        return Draft(*row) if row is not None else None

    def read(self, account, project, chat):
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        with self.history._db() as db:
            self._table(db)
            db.execute("BEGIN")
            self._target(db, account, project, chat)
            return self._read(db, account, project, chat)

    def save(self, account, project, chat, project_revision, chat_revision, prompt,
             *, expected_token, confirmed=False):
        if confirmed is not True:
            raise HistoryError("Confirm local draft storage")
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self._revision(project_revision)
        self._revision(chat_revision)
        if expected_token is not None:
            self.history._id(expected_token)
        try:
            valid = (isinstance(prompt, str) and bool(prompt.strip()) and
                     "\x00" not in prompt and len(prompt.encode("utf-8")) <= MAX_PROMPT_BYTES)
        except UnicodeError:
            valid = False
        if not valid:
            raise HistoryError("Invalid draft text or size")
        record = Draft(uuid.uuid4().hex, project_revision, chat_revision, prompt)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if self._target(db, account, project, chat) != (project_revision, chat_revision):
                raise HistoryError("Draft target changed; refresh before saving")
            previous = self._read(db, account, project, chat)
            if (previous.token if previous else None) != expected_token:
                raise HistoryError("Saved draft changed; review again")
            db.execute(
                "INSERT INTO project_chat_drafts VALUES(?,?,?,?,?,?,?) "
                "ON CONFLICT(account,project,chat) DO UPDATE SET "
                "token=excluded.token,project_revision=excluded.project_revision,"
                "chat_revision=excluded.chat_revision,prompt=excluded.prompt",
                (account,project,chat,record.token,project_revision,chat_revision,prompt)
            )
        return record

    def remove(self, account, project, chat, *, expected_token, confirmed=False):
        if confirmed is not True:
            raise HistoryError("Confirm saved draft removal")
        account, project = self._scope(account, project)
        chat = self.history._id(chat)
        self.history._id(expected_token)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._target(db, account, project, chat)
            if db.execute(
                "DELETE FROM project_chat_drafts WHERE account=? AND project=? AND chat=? AND token=?",
                (account,project,chat,expected_token)
            ).rowcount != 1:
                raise HistoryError("Saved draft changed; review again")
