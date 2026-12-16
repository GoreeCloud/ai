"""Independent owner-local project model preferences; not model admission."""
from .history import HistoryError, HistoryStore
from .projects import ProjectStore


class ProjectModels(ProjectStore):
    @staticmethod
    def _model_table(db):
        db.execute(
            "CREATE TABLE IF NOT EXISTS ai_project_models ("
            "account TEXT NOT NULL, project TEXT NOT NULL, model TEXT NOT NULL, "
            "streaming INTEGER NOT NULL CHECK(streaming IN (0,1)), "
            "PRIMARY KEY(account,project), FOREIGN KEY(account,project) "
            "REFERENCES ai_projects(account,id) ON DELETE CASCADE)"
        )

    @staticmethod
    def _validate(model, streaming):
        if type(streaming) is not int or streaming not in (0, 1):
            raise HistoryError("Invalid project model streaming declaration")
        # Reuse the history model ID validation, without importing a profile alias.
        HistoryStore._provenance(model, "project-default")
        return {"model": model, "streaming_declared": bool(streaming)}

    @classmethod
    def _settings(cls, db, account, project):
        row = db.execute(
            "SELECT model,streaming FROM ai_project_models WHERE account=? AND project=?",
            (account, project),
        ).fetchone()
        if row is None:
            return {"model": None, "streaming_declared": None}
        return cls._validate(*row)

    def settings(self, account, project, revision=None):
        account, project = self._scope(account, project)
        if revision is not None:
            self._revision(revision)
        with self.history._db() as db:
            self._table(db)
            self._model_table(db)
            db.execute("BEGIN")
            _, current = self._require(db, account, project)
            if revision is not None and current != revision:
                raise HistoryError("Project changed; review current revision")
            return {"revision": current, **self._settings(db, account, project)}

    def set_model(self, account, project, revision, model, *, streaming=False):
        account, project = self._scope(account, project)
        self._revision(revision)
        if type(streaming) is not bool:
            raise HistoryError("Invalid project model streaming declaration")
        self._validate(model, int(streaming))
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._model_table(db)
            self._advance(db, account, project, revision)
            db.execute(
                "INSERT INTO ai_project_models VALUES(?,?,?,?) "
                "ON CONFLICT(account,project) DO UPDATE SET "
                "model=excluded.model,streaming=excluded.streaming",
                (account, project, model, int(streaming)),
            )

    def clear_model(self, account, project, revision):
        account, project = self._scope(account, project)
        self._revision(revision)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            self._model_table(db)
            self._advance(db, account, project, revision)
            db.execute("DELETE FROM ai_project_models WHERE account=? AND project=?",
                       (account, project))
