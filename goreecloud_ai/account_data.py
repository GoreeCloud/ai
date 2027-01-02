"""What each person keeps on their own GoreeCloud AI server. See docs/SERVER-ACCOUNTS.md.

A person is known only by the issuer and subject that GoreeCloud Identity confirmed. Every read and
write starts from that person, so no request can name somebody else's data. Contents are locked with a
key of that person, and those keys are locked with one data key that stays outside this folder.
"""
from contextlib import closing, contextmanager
from dataclasses import dataclass
import fcntl
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import sqlite3
import stat
import time

from .accounts import AccountError, AccountStore

FILE = "accounts.sqlite3"
KINDS = frozenset(("chat", "message", "project", "prompt", "document", "agent", "task", "tool", "setting", "file", "secret", "memory"))
MAX_PEOPLE = 64
MAX_RECORDS = 200_000
MAX_VALUE = 1024 * 1024
MAX_CHANGES = 200
MAX_LINKS = 64
MAX_FILE = 64 * 1024 * 1024
PAGE_RECORDS = 500
PAGE_BYTES = 4 * 1024 * 1024
DEFAULT_ROOM = 20_000_000_000
PIECE = 1024 * 1024
TAG = 16
DAY = 86400
_ID = re.compile(r"[A-Za-z0-9_-]{1,64}\Z", re.ASCII)
_SHA = re.compile(r"[0-9a-f]{64}\Z", re.ASCII)
_SCHEMA = """
CREATE TABLE IF NOT EXISTS about (name TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS people (id TEXT PRIMARY KEY, issuer TEXT NOT NULL, subject TEXT NOT NULL, key BLOB NOT NULL,
  created INTEGER NOT NULL, seq INTEGER NOT NULL DEFAULT 0, used INTEGER NOT NULL DEFAULT 0, UNIQUE (issuer, subject)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS records (person TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL,
  seq INTEGER NOT NULL, change TEXT NOT NULL, value BLOB, PRIMARY KEY (person, kind, id)) WITHOUT ROWID;
CREATE UNIQUE INDEX IF NOT EXISTS in_order ON records (person, seq);
CREATE TABLE IF NOT EXISTS files (person TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, added INTEGER NOT NULL,
  PRIMARY KEY (person, name)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS links (person TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL,
  PRIMARY KEY (person, kind, id, name)) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS used_by ON links (person, name);
"""


class DataError(RuntimeError):
    """The data cannot be used right now. The text is safe to show."""


class NotValid(DataError):
    """The app asked for something that is not possible."""


class NoRoom(DataError):
    pass


class Missing(DataError):
    pass


class StartAgain(DataError):
    """The server's data is a restored copy, so the app has to read everything once more."""


class Conflict(DataError):
    def __init__(self, records):
        super().__init__("Something newer is already saved")
        self.records = records


@dataclass(frozen=True)
class Person:
    id: str
    key: bytes

    def __repr__(self):
        return "Person"


def _ciphers():
    try:
        from cryptography.exceptions import InvalidTag
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    except ImportError:
        raise DataError("Accounts need the Python package cryptography") from None
    return AESGCM, InvalidTag


def _derive(key, purpose, extra=b""):
    return hmac.digest(key, purpose + b"\0" + extra, "sha256")


def _lock(key, data, place):
    nonce = secrets.token_bytes(12)
    return nonce + _ciphers()[0](key).encrypt(nonce, data, place)


def _open_locked(key, data, place):
    cipher, wrong = _ciphers()
    try:
        return cipher(key).decrypt(data[:12], data[12:], place)
    except (wrong, ValueError):
        raise DataError("Saved data is damaged, or this is not its data key") from None


def make_data_key(file):
    """Write a new data key. An existing one is never replaced, because that would lose everything."""
    file = Path(file)
    try:
        fd = os.open(file, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        with os.fdopen(fd, "wb") as out:
            out.write(secrets.token_bytes(32).hex().encode() + b"\n")
            out.flush()
            os.fsync(out.fileno())
    except FileExistsError:
        raise DataError("That file already exists. A data key is never replaced") from None
    except OSError:
        raise DataError("The data key could not be written") from None


def read_data_key(file):
    try:
        fd = os.open(file, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as found:
            about = os.fstat(found.fileno())
            if not stat.S_ISREG(about.st_mode) or about.st_uid != os.getuid() or stat.S_IMODE(about.st_mode) & 0o077:
                raise DataError("The data key must be a file that only this user can open")
            text = found.read(100)
        if not re.fullmatch(rb"[0-9a-f]{64}\n?", text):
            raise DataError("The data key is not valid")
        return bytes.fromhex(text.decode())
    except OSError:
        raise DataError("The data key cannot be opened") from None


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError
    return result


def _checked(change):
    """One change, checked completely: kind, id, base, change, value, linked files."""
    if not isinstance(change, dict) or not {"kind", "id", "base", "change"} <= set(change) <= {
            "kind", "id", "base", "change", "value", "deleted", "files"}:
        raise NotValid("A change needs kind, id, base and change, and either value or deleted")
    if not isinstance(change["kind"], str) or change["kind"] not in KINDS:
        raise NotValid("This kind of data is not known")
    for name in ("id", "change"):
        if not isinstance(change[name], str) or not _ID.match(change[name]):
            raise NotValid("An id has 1 to 64 letters, digits, - or _")
    if type(change["base"]) is not int or not 0 <= change["base"] < 2**53:
        raise NotValid("base is the revision that the app knew, or 0 for something new")
    links = change.get("files", [])
    if (not isinstance(links, list) or len(links) > MAX_LINKS or len(set(map(str, links))) != len(links)
            or not all(isinstance(one, str) and _SHA.match(one) for one in links)):
        raise NotValid(f"files is a list of up to {MAX_LINKS} SHA-256 values")
    if ("value" in change) == ("deleted" in change) or change.get("deleted", True) is not True:
        raise NotValid("Send either value, or deleted as true")
    if "deleted" in change:
        if links:
            raise NotValid("Something deleted has no files")
        return change["kind"], change["id"], change["base"], change["change"], None, []
    try:
        value = json.dumps(change["value"], ensure_ascii=False, allow_nan=False, separators=(",", ":")).encode("utf-8")
    except (ValueError, RecursionError):
        raise NotValid("The value cannot be saved") from None
    if len(value) > MAX_VALUE:
        raise NotValid(f"One value may be {MAX_VALUE // 1024} KB. Send larger things as files")
    return change["kind"], change["id"], change["base"], change["change"], value, links


class AccountData:
    def __init__(self, root: Path, data_key: bytes, *, room=DEFAULT_ROOM, now=time.time):
        if type(data_key) is not bytes or len(data_key) != 32:
            raise DataError("The data key is not valid")
        if type(room) is not int or room < 1:
            raise DataError("The room for each account must be a number of bytes")
        _ciphers()
        try:
            self._folder = AccountStore(root)
        except AccountError as problem:
            raise DataError(str(problem)) from None
        self.root, self.room, self._now = self._folder.root, room, now
        self._master = data_key
        try:
            os.close(self._folder._open(create=True))
            (self.root / "files").mkdir(mode=0o700, exist_ok=True)
            os.close(os.open(self.root / FILE, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600))
        except AccountError as problem:
            raise DataError(str(problem)) from None
        except OSError:
            raise DataError("The folder for accounts cannot be used") from None
        with self._db() as db:
            db.executescript(_SCHEMA)
            with db:
                # The mark tells at once when the data key does not belong to this folder.
                db.execute("INSERT OR IGNORE INTO about VALUES ('epoch', ?)", (secrets.token_hex(16),))
                db.execute("INSERT OR IGNORE INTO about VALUES ('key', ?)", (_derive(data_key, b"mark").hex(),))
            if not hmac.compare_digest(self._about(db, "key"), _derive(data_key, b"mark").hex()):
                raise DataError("This is not the data key of these accounts")

    @contextmanager
    def _db(self):
        try:
            os.close(self._folder._open())
            with closing(sqlite3.connect(self.root / FILE, timeout=10, isolation_level=None)) as db:
                db.execute("PRAGMA journal_mode=WAL")
                db.execute("PRAGMA synchronous=FULL")
                yield db
        except AccountError as problem:
            raise DataError(str(problem)) from None
        except (sqlite3.Error, OSError):
            raise DataError("The accounts are unavailable right now") from None

    @contextmanager
    def _writing(self):
        with self._db() as db:
            db.execute("BEGIN IMMEDIATE")
            try:
                yield db
                db.execute("COMMIT")
            except BaseException:
                if db.in_transaction:
                    db.execute("ROLLBACK")
                raise

    @contextmanager
    def _keeping_files(self, alone):
        """A copy of everything must not lose a file while it runs. None when somebody else is busy."""
        with open(self.root / "files.lock", "a", opener=lambda path, flags: os.open(path, flags | os.O_NOFOLLOW, 0o600)) as held:
            try:
                fcntl.flock(held, (fcntl.LOCK_EX | fcntl.LOCK_NB) if alone else fcntl.LOCK_SH)
            except BlockingIOError:
                yield False
                return
            yield True

    @staticmethod
    def _about(db, name):
        return db.execute("SELECT value FROM about WHERE name=?", (name,)).fetchone()[0]

    # People

    def person(self, issuer, subject):
        """The person that Identity confirmed. The first visit prepares an empty place for them."""
        for part in (issuer, subject):
            if not isinstance(part, str) or not 1 <= len(part) <= 255 or not part.isprintable():
                raise NotValid("The sign-in does not name a person")
        find = "SELECT id, key FROM people WHERE issuer=? AND subject=?"
        with self._db() as db:
            row = db.execute(find, (issuer, subject)).fetchone()
        if row is None:
            with self._writing() as db:
                row = db.execute(find, (issuer, subject)).fetchone()
                if row is None:
                    if db.execute("SELECT COUNT(*) FROM people").fetchone()[0] >= MAX_PEOPLE:
                        raise NoRoom(f"This server keeps {MAX_PEOPLE} accounts")
                    name = secrets.token_hex(16)
                    row = name, _lock(self._master, secrets.token_bytes(32), b"person\0" + name.encode())
                    db.execute("INSERT INTO people (id, issuer, subject, key, created) VALUES (?,?,?,?,?)",
                               (name, issuer, subject, row[1], int(self._now())))
        return Person(row[0], _open_locked(self._master, row[1], b"person\0" + row[0].encode()))

    def people(self):
        """For the person who runs the server: which accounts exist and how much they use. No contents."""
        with self._db() as db:
            return db.execute("SELECT id, issuer, subject, created, used FROM people ORDER BY created, id").fetchall()

    def remove(self, name):
        """Delete one account with everything in it. Its key goes too, so an old copy of a file stays locked."""
        with self._keeping_files(alone=True) as mine:
            if not mine:
                raise DataError("A copy is being made. Try again when it is finished")
            with self._writing() as db:
                if not db.execute("DELETE FROM people WHERE id=?", (name,)).rowcount:
                    raise Missing("There is no such account")
                for table in ("records", "files", "links"):
                    db.execute(f"DELETE FROM {table} WHERE person=?", (name,))
            shutil.rmtree(self.root / "files" / name, ignore_errors=True)

    def about(self, person):
        with self._db() as db:
            seq, used = self._state(db, person)
            counts = dict(db.execute("SELECT kind, COUNT(*) FROM records WHERE person=? AND value IS NOT NULL GROUP BY kind", (person.id,)))
            return {"epoch": self._about(db, "epoch"), "newest": seq, "used": used, "room": self.room, "counts": counts,
                    "kinds": sorted(KINDS)}  # An app asks this before it sends a kind that older servers refuse.

    @staticmethod
    def _state(db, person):
        row = db.execute("SELECT seq, used FROM people WHERE id=?", (person.id,)).fetchone()
        if row is None:
            raise Missing("This account was removed")
        return row

    # Records

    @staticmethod
    def _place(person, kind, name, revision):
        # Locked to its place: an old value, or one of another record or person, does not open here.
        return "\0".join(("record", person.id, kind, name, str(revision))).encode()

    def _value(self, person, kind, name, revision, locked):
        return json.loads(_open_locked(_derive(person.key, b"records"), locked, self._place(person, kind, name, revision)))

    def save(self, person, changes):
        """Save all of these changes, or none of them. Sending the same changes again is harmless."""
        if not isinstance(changes, list) or not 1 <= len(changes) <= MAX_CHANGES:
            raise NotValid(f"Send 1 to {MAX_CHANGES} changes")
        changes = [_checked(one) for one in changes]
        if len({one[:2] for one in changes}) != len(changes):
            raise NotValid("Change each thing only once in a request")
        key, results, conflicts = _derive(person.key, b"records"), [], []
        with self._writing() as db:
            seq, used = self._state(db, person)
            total = db.execute("SELECT COUNT(*) FROM records WHERE person=?", (person.id,)).fetchone()[0]
            for kind, name, base, change, value, links in changes:
                at = person.id, kind, name
                old = db.execute("SELECT revision, change, LENGTH(value) FROM records WHERE person=? AND kind=? AND id=?", at).fetchone()
                revision, last, size = old or (0, None, 0)
                if last == change and revision == base + 1:
                    results.append({"kind": kind, "id": name, "revision": revision})  # The answer to it was lost.
                    continue
                if revision != base:
                    conflicts.append({"kind": kind, "id": name, "revision": revision})
                    continue
                if old is None:
                    total += 1
                    if total > MAX_RECORDS:
                        raise NoRoom(f"An account keeps {MAX_RECORDS} things")
                revision, seq = revision + 1, seq + 1
                locked = None if value is None else _lock(key, value, self._place(person, kind, name, revision))
                used += len(locked or b"") - (size or 0)
                db.execute("INSERT OR REPLACE INTO records VALUES (?,?,?,?,?,?,?)", (*at, revision, seq, change, locked))
                db.execute("DELETE FROM links WHERE person=? AND kind=? AND id=?", at)
                for one in links:
                    file = self._file_name(person, one)
                    if not db.execute("SELECT 1 FROM files WHERE person=? AND name=?", (person.id, file)).fetchone():
                        raise Missing("Send the file before the thing that uses it")
                    db.execute("INSERT INTO links VALUES (?,?,?,?)", (*at, file))
                results.append({"kind": kind, "id": name, "revision": revision})
            if conflicts:
                raise Conflict(conflicts)
            if used > self.room:
                raise NoRoom("This account is full")
            db.execute("UPDATE people SET seq=?, used=? WHERE id=?", (seq, used, person.id))
        return results

    def changes(self, person, after=0, epoch=None):
        """What is new since the app last asked, oldest first. Deleted things are told as deleted."""
        if type(after) is not int or not 0 <= after < 2**53:
            raise NotValid("after is the number of the last answer")
        with self._db() as db:
            db.execute("BEGIN")
            now, (newest, _) = self._about(db, "epoch"), self._state(db, person)
            if (after and epoch != now) or after > newest:
                raise StartAgain("Read everything again from the start")
            found, size, more = [], 0, False
            for kind, name, revision, seq, locked in db.execute(
                    "SELECT kind, id, revision, seq, value FROM records WHERE person=? AND seq>? ORDER BY seq", (person.id, after)):
                if len(found) == PAGE_RECORDS or (found and size + len(locked or b"") > PAGE_BYTES):
                    more = True
                    break
                size, after = size + len(locked or b""), seq
                one = {"kind": kind, "id": name, "revision": revision}
                if locked is None:
                    one["deleted"] = True
                elif kind == "secret":
                    one["set"] = True  # A key can be used and replaced, but never read again.
                else:
                    one["value"] = self._value(person, kind, name, revision, locked)
                found.append(one)
            db.execute("COMMIT")
        return {"epoch": now, "records": found, "next": after, "more": more}

    def secret(self, person, name):
        """For this server's own work, such as calling OpenRouter for this person. Never for an answer to an app."""
        with self._db() as db:
            row = db.execute("SELECT revision, value FROM records WHERE person=? AND kind='secret' AND id=?", (person.id, name)).fetchone()
        if row is None or row[1] is None:
            raise Missing("This key is not set")
        return self._value(person, "secret", name, *row)

    # Files

    @staticmethod
    def _file_name(person, digest):
        # The disk does not show which well-known file somebody keeps.
        return _derive(person.key, b"file name", bytes.fromhex(digest)).hex()

    def _file(self, person, name):
        return self.root / "files" / person.id / name

    @staticmethod
    def _digest(digest):
        if not isinstance(digest, str) or not _SHA.match(digest):
            raise NotValid("A file is named by its SHA-256")
        return digest

    def missing(self, person, digests):
        """Which of these files the app still has to send."""
        if not isinstance(digests, list) or not 1 <= len(digests) <= 1000:
            raise NotValid("Ask about 1 to 1000 files")
        names = {self._digest(one): self._file_name(person, one) for one in digests}
        with self._db() as db:
            self._state(db, person)
            return [one for one, name in names.items()
                    if not db.execute("SELECT 1 FROM files WHERE person=? AND name=?", (person.id, name)).fetchone()]

    def put_file(self, person, digest, length, read):
        """Take one file in pieces. It counts only when it arrived completely and is what the app said."""
        name = self._file_name(person, self._digest(digest))
        if type(length) is not int or not 0 <= length <= MAX_FILE:
            raise NotValid(f"A file may be {MAX_FILE // 1024 // 1024} MB")
        with self._db() as db:
            used = self._state(db, person)[1]
            here = db.execute("SELECT 1 FROM files WHERE person=? AND name=?", (person.id, name)).fetchone()
        if not here and used + length > self.room:
            raise NoRoom("This account is full")
        final = self._file(person, name)
        salt, seen, left, number = secrets.token_bytes(16), hashlib.sha256(), length, 0
        cipher = _ciphers()[0](_derive(person.key, b"file", salt))
        part = final.with_name("part-" + secrets.token_hex(16))
        try:
            final.parent.mkdir(mode=0o700, exist_ok=True)
            with os.fdopen(os.open(part, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), "wb") as out:
                out.write(salt)
                while True:
                    piece = bytearray()
                    while len(piece) < min(PIECE, left):
                        got = read(min(65536, min(PIECE, left) - len(piece)))
                        if not got:
                            raise NotValid("The file did not arrive completely")
                        piece += got
                    left -= len(piece)
                    seen.update(piece)
                    out.write(cipher.encrypt(number.to_bytes(11, "big") + bytes([left == 0]), bytes(piece), name.encode()))
                    number += 1
                    if left == 0:
                        break
                if not hmac.compare_digest(seen.hexdigest(), digest):
                    raise NotValid("The file is not what its SHA-256 says")
                out.flush()
                os.fsync(out.fileno())
            with self._writing() as db:
                used = self._state(db, person)[1]
                old = db.execute("SELECT size FROM files WHERE person=? AND name=?", (person.id, name)).fetchone()
                used += length - (old[0] if old else 0)
                if used > self.room:
                    raise NoRoom("This account is full")
                os.replace(part, final)
                folder = os.open(final.parent, os.O_RDONLY | os.O_DIRECTORY)
                try:
                    os.fsync(folder)
                finally:
                    os.close(folder)
                db.execute("INSERT OR REPLACE INTO files VALUES (?,?,?,?)", (person.id, name, length, int(self._now())))
                db.execute("UPDATE people SET used=? WHERE id=?", (used, person.id))
        except OSError:
            raise DataError("The file could not be saved") from None
        finally:
            part.unlink(missing_ok=True)

    def get_file(self, person, digest):
        """Its length, and a function that gives its pieces. A damaged file fails; it never ends early unnoticed."""
        name = self._file_name(person, self._digest(digest))
        with self._db() as db:
            self._state(db, person)
            row = db.execute("SELECT size FROM files WHERE person=? AND name=?", (person.id, name)).fetchone()
        if row is None:
            raise Missing("This file is not here")
        return row[0], lambda: self._pieces(person, name, row[0])

    def _pieces(self, person, name, size):
        cipher, wrong = _ciphers()
        try:
            with open(self._file(person, name), "rb", opener=lambda path, flags: os.open(path, flags | os.O_NOFOLLOW)) as found:
                cipher, number, left = cipher(_derive(person.key, b"file", found.read(16))), 0, size
                while True:
                    length = min(PIECE, left)
                    left -= length
                    piece = cipher.decrypt(number.to_bytes(11, "big") + bytes([left == 0]), found.read(length + TAG), name.encode())
                    number += 1
                    if left == 0 and found.read(1):
                        raise ValueError
                    yield piece
                    if left == 0:
                        return
        except (OSError, wrong, ValueError):
            raise DataError("A saved file is damaged or gone") from None

    def tidy(self):
        """Remove files that nothing uses any more. A new one gets a day, so that its chat can follow."""
        with self._keeping_files(alone=True) as mine:
            if not mine:
                return 0
            with self._writing() as db:
                old = db.execute("SELECT person, name, size FROM files f WHERE added < ? AND NOT EXISTS "
                                 "(SELECT 1 FROM links l WHERE l.person=f.person AND l.name=f.name)", (int(self._now()) - DAY,)).fetchall()
                for person, name, size in old:
                    db.execute("DELETE FROM files WHERE person=? AND name=?", (person, name))
                    db.execute("UPDATE people SET used=used-? WHERE id=?", (size, person))
                    (self.root / "files" / person / name).unlink(missing_ok=True)
            for part in (self.root / "files").glob("*/part-*"):  # Left by a power cut.
                try:
                    if part.lstat().st_mtime < self._now() - DAY:
                        part.unlink()
                except FileNotFoundError:
                    pass
            return len(old)

    # Backup

    def copy_to(self, target: Path):
        """A complete copy while the server runs. It opens like the original, with the same data key.

        The copy gets a new epoch. When it is used one day, every app notices and compares everything again.
        """
        target = Path(target)
        if not target.is_absolute():
            raise DataError("Give the whole path of the new folder")
        with self._keeping_files(alone=False):
            try:
                target.mkdir(mode=0o700)
                (target / "files").mkdir(mode=0o700)
                os.close(os.open(target / FILE, os.O_RDWR | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600))
                with self._db() as db, closing(sqlite3.connect(target / FILE)) as copy:
                    db.backup(copy)
                    copy.execute("PRAGMA journal_mode=DELETE")
                    with copy:
                        copy.execute("UPDATE about SET value=? WHERE name='epoch'", (secrets.token_hex(16),))
                    for person, name in copy.execute("SELECT person, name FROM files ORDER BY person"):
                        (target / "files" / person).mkdir(mode=0o700, exist_ok=True)
                        shutil.copyfile(self.root / "files" / person / name, target / "files" / person / name, follow_symlinks=False)
                        os.chmod(target / "files" / person / name, 0o600)
            except FileExistsError:
                raise DataError("That folder already exists") from None
            except (OSError, sqlite3.Error):
                raise DataError("The copy was not finished. Do not use it") from None

    def check(self):
        """Open every value and every file once. Returns how many there are, or fails at the first that is damaged."""
        records = files = 0
        with self._db() as db:
            if db.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
                raise DataError("The list of accounts is damaged")
            for issuer, subject in db.execute("SELECT issuer, subject FROM people").fetchall():
                person = self.person(issuer, subject)
                for kind, name, revision, locked in db.execute(
                        "SELECT kind, id, revision, value FROM records WHERE person=? AND value IS NOT NULL", (person.id,)):
                    self._value(person, kind, name, revision, locked)
                    records += 1
                for name, size in db.execute("SELECT name, size FROM files WHERE person=?", (person.id,)):
                    for _ in self._pieces(person, name, size):
                        pass
                    files += 1
        return records, files
