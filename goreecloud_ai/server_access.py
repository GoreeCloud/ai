"""Which apps may use this person's GoreeCloud AI server. Each app has its own access token."""
from contextlib import closing, contextmanager
from dataclasses import dataclass
import hashlib
import os
from pathlib import Path
import secrets
import sqlite3
import stat
import time

from .accounts import AccountError, AccountStore

FILE = "server-access.sqlite3"
PREFIX = "gcai_"
MAX_APPS = 64
MAX_DAYS = 3650
DAY = 86400


class AccessError(RuntimeError):
    """A problem that is safe to show."""


@dataclass(frozen=True)
class App:
    name: str
    created: int
    expires: int | None
    last_used: int | None


def _name(value):
    if not isinstance(value, str) or not 1 <= len(value) <= 60 or value != value.strip() or not value.isprintable():
        raise AccessError("An app name needs 1 to 60 visible characters")
    return value


def _digest(token):
    # A token is 256 random bits, so nobody can guess it from a plain digest.
    return hashlib.sha256(token.encode("utf-8", "surrogatepass")).digest()


class AppAccess:
    """Keeps only a digest of each token, in a folder that only this operating-system user can open."""

    def __init__(self, root: Path, *, now=time.time):
        try:
            self._folder = AccountStore(root)
        except AccountError as problem:
            raise AccessError(str(problem)) from None
        self._now = now

    @contextmanager
    def _db(self, create=False):
        try:
            root = self._folder._open(create=create)
        except AccountError as problem:
            raise AccessError(str(problem)) from None
        try:
            file = os.open(FILE, os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK | (os.O_CREAT if create else 0), 0o600, dir_fd=root)
            try:
                found = os.fstat(file)
                if (not stat.S_ISREG(found.st_mode) or found.st_uid != os.getuid()
                        or stat.S_IMODE(found.st_mode) != 0o600 or found.st_nlink != 1):
                    raise AccessError("The list of apps is not a private file")
            finally:
                os.close(file)
            with closing(sqlite3.connect(self._folder.root / FILE, timeout=5)) as db:
                db.execute("CREATE TABLE IF NOT EXISTS apps (name TEXT PRIMARY KEY, digest BLOB NOT NULL UNIQUE, "
                           "created INTEGER NOT NULL, expires INTEGER, last_used INTEGER)")
                with db:
                    yield db
        except (OSError, sqlite3.Error):
            raise AccessError("The list of apps is unavailable") from None
        finally:
            os.close(root)

    def add(self, name, *, days=None):
        """Return the new token. It cannot be shown again."""
        name = _name(name)
        if days is not None and (type(days) is not int or not 1 <= days <= MAX_DAYS):
            raise AccessError(f"Choose 1 to {MAX_DAYS} days")
        token = PREFIX + secrets.token_urlsafe(32)
        now = int(self._now())
        with self._db(create=True) as db:
            db.execute("BEGIN IMMEDIATE")
            if db.execute("SELECT COUNT(*) FROM apps").fetchone()[0] >= MAX_APPS:
                raise AccessError(f"This server allows {MAX_APPS} apps. Remove one first")
            if db.execute("SELECT 1 FROM apps WHERE name=?", (name,)).fetchone():
                raise AccessError("An app with that name already has access")
            db.execute("INSERT INTO apps VALUES (?,?,?,?,NULL)",
                       (name, _digest(token), now, None if days is None else now + days * DAY))
        return token

    def remove(self, name):
        with self._db() as db:
            if not db.execute("DELETE FROM apps WHERE name=?", (_name(name),)).rowcount:
                raise AccessError("No app with that name has access")

    def list(self):
        with self._db(create=True) as db:
            return [App(*row) for row in db.execute("SELECT name,created,expires,last_used FROM apps ORDER BY name")]

    def find(self, token):
        """The app that this token belongs to, or None when it is unknown, removed or expired."""
        if not isinstance(token, str) or not token.startswith(PREFIX) or len(token) > 128:
            return None
        now, digest = int(self._now()), _digest(token)
        with self._db() as db:
            row = db.execute("SELECT name,created,expires,last_used FROM apps WHERE digest=?", (digest,)).fetchone()
            if row is None:
                return None
            app = App(*row)
            if app.expires is not None and now >= app.expires:
                return None
            # The day is enough to notice an app that nobody uses. The exact time would say more than needed.
            if app.last_used is None or app.last_used // DAY != now // DAY:
                db.execute("UPDATE apps SET last_used=? WHERE digest=?", (now // DAY * DAY, digest))
            return app
