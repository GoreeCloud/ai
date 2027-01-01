"""Ask GoreeCloud Context for approved files before a local model answers.

The person connects one Context program to one profile, turns it on, and says yes
to each request after seeing what would be sent. The model gets text only. It
has no tools and cannot ask for more. Everything Context sends is untrusted.
"""
import hashlib
import json
import os
import re
import stat
import time
import unicodedata

from .accounts import AccountError
from .gateway import GatewayError, MAX_PROMPT_BYTES
from .history import HistoryError, HistoryStore
from .mcp_stdio import McpError, McpSession

TOOL = "get_context"
# How much Context may send for one question. The first one is what it sends
# unless a person chooses more. The question and Context's own words need room too.
AMOUNTS = (4096, 8192, 16384, 24576)
# What the model needs beside the files, and how many bytes make one token. Plain
# English has about four; three leaves room for names, numbers and other languages.
SPARE_TOKENS = 2048
BYTES_PER_TOKEN = 3
MAX_SEARCH_BYTES = 2048  # Context accepts no longer question.
MAX_ITEMS = 256  # A long document of rules comes in many short sections.
MAX_RECORDS = 500
MAX_PROGRAM_BYTES = 256 * 1024 * 1024
TIMEOUT_SECONDS = 30
MAX_SECTION = 4096
KINDS = ("instruction", "knowledge", "memory", "checkpoint", "decision")
# What a record can say. Only the last three mean that the model got the files.
# "started" and "sent" stay as they are if the program is interrupted, so the
# record never says less than what happened.
OPEN, SENT = "started", "sent"
NOT_SENT = (OPEN, "refused", "failed", "declined", "stopped")
WAS_SENT = (SENT, "unanswered", "answered")
# A part of a file has its lines under its name. Text from files is quoted, so it
# cannot look like either.
_HEADER = re.compile(r"^\[(file|rule): (.+)\]$(?:\n\(lines (\d+) to (\d+) of (\d+)\)$)?", re.M)


# Context words its messages for an AI, which passes them on. Here a person reads
# them. The founder approved these words on December 25 and 27, 2026. A message that is
# not listed is shown as Context wrote it.
FOR_A_PERSON = {
    "What came back was not signed by this Context for this question, so it was thrown away. No context is available. Tell the user, because someone may be tampering with it.":
        "This answer was changed on the way, so it was thrown away. Nothing was sent to the AI. Try once more. If it happens again, turn Context off and check what sits between this app and Context.",
    "Context is busy, so this question was not answered. Wait a few seconds, then ask it once more. If it is still busy, tell the user.":
        "Context is busy because too many questions came at once. Nothing was sent to the AI. Try again in a few seconds.",
    "Context cannot check the owner's files at the place they come from right now. Its copies could be out of date, so it gave none of them. Do not guess what they say. Tell the user that this may work again in a few minutes.":
        "Context cannot check your files in GoreeCloud Drive right now, and its copies could be out of date. Nothing was sent to the AI. Try again in a few minutes.",
    "Context cannot read one of the owner's approved files any more at the place they come from, so it gave none of them. Do not guess what they say. Tell the user that the owner has to look at it.":
        "Context cannot read one of your approved files in GoreeCloud Drive any more. Nothing was sent to the AI. To see which file and why, an administrator can run: sudo gc-context status",
}


# Context does not say why it refuses. These are the reasons a person can check.
REFUSED = "Context refused the request. No context is available."


def refused(amount, lowered=False):
    """What a person can do after a refusal without a reason."""
    if lowered:
        why = f"This model also has room for only {amount >> 10} KB, which may be too little for your rules."
    else:
        why = f"The {amount >> 10} KB chosen under Connection may also be more than your policy allows, or too little for your rules."
    return "Context refused this question. Nothing was sent to the AI. Check that your files are approved. " + why


class NothingFound(HistoryError):
    """Context answered, and no approved file matches the question."""


def visible(text):
    """Spell out everything that a terminal would hide or obey."""
    return "".join(c if c.isprintable() else "\\u%04x" % ord(c) for c in text)


def readable(text):
    """The same for longer text, where line ends and tabs are ordinary."""
    return "".join(c if c in "\n\t" else visible(c) for c in text)


def search_text(question):
    """The question as Context takes it: plain characters, and not too long."""
    text = "".join(c if c.isprintable() or c in "\n\t" else " " for c in question).strip()
    return text.encode("utf-8")[:MAX_SEARCH_BYTES].decode("utf-8", "ignore") or "?"


def place(item):
    """The name of a file, and which part of it."""
    name = visible(item["id"])
    if "section" in item:
        return name + ", " + (visible(item["section"]) or "the beginning")
    return name + ", lines {} to {} of {}".format(*item["lines"]) if "lines" in item else name


def left_out(count, sent=False):
    """What a person has to know about rules that the model does not get."""
    if not count:
        return ""
    if sent:
        return f"The model did not see {count} {'part' if count == 1 else 'parts'} of your rules that {'matches' if count == 1 else 'match'} this question."
    if count == 1:
        return "1 more part of your rules matches too. The model will not see it."
    return f"{count} more parts of your rules match too. The model will not see them."


def names(items):
    """Each file once, however many of its parts there are."""
    return list(dict.fromkeys(i["id"] for i in items))


def _path(value, what):
    if (not isinstance(value, str) or not 1 <= len(value) <= 1024 or not value.isprintable()
            or not os.path.isabs(value)):
        raise HistoryError(f"Give {what} as a full path")
    return value


def fingerprint(program):
    """Read a program that nobody else can change, and return its digest."""
    try:
        with open(program, "rb", opener=lambda p, f: os.open(p, f | os.O_NOFOLLOW | os.O_NONBLOCK)) as f:
            s = os.fstat(f.fileno())
            if (not stat.S_ISREG(s.st_mode) or not s.st_mode & 0o111 or s.st_mode & 0o022
                    or s.st_uid not in (0, os.getuid()) or s.st_size > MAX_PROGRAM_BYTES):
                raise HistoryError("The Context program must be a program file that only you or an administrator can change")
            return hashlib.file_digest(f, "sha256").hexdigest()
    except OSError:
        raise HistoryError("The Context program cannot be read") from None


class ContextLink:
    def __init__(self, accounts):
        self.history = HistoryStore(accounts)

    @staticmethod
    def _tables(db):
        db.execute("""CREATE TABLE IF NOT EXISTS ai_context_links (
            account TEXT NOT NULL PRIMARY KEY, revision INTEGER NOT NULL, enabled INTEGER NOT NULL CHECK(enabled IN (0,1)),
            program TEXT NOT NULL, sha256 TEXT NOT NULL, home TEXT NOT NULL, key_file TEXT NOT NULL)""")
        db.execute("CREATE TABLE IF NOT EXISTS ai_context_amounts (account TEXT NOT NULL PRIMARY KEY, bytes INTEGER NOT NULL)")
        db.execute("""CREATE TABLE IF NOT EXISTS ai_context_uses (
            account TEXT NOT NULL, number INTEGER NOT NULL, at INTEGER NOT NULL, state TEXT NOT NULL,
            model TEXT NOT NULL, bytes INTEGER NOT NULL, items TEXT NOT NULL, PRIMARY KEY(account,number))""")
        # Kept apart from the records, so numbers are not used again after clearing.
        db.execute("CREATE TABLE IF NOT EXISTS ai_context_numbers (account TEXT NOT NULL PRIMARY KEY, last INTEGER NOT NULL)")

    @staticmethod
    def _link(db, account):
        row = db.execute("SELECT revision,enabled,program,sha256,home,key_file FROM ai_context_links WHERE account=?", (account,)).fetchone()
        if row is None:
            raise HistoryError("This profile is not connected to Context")
        return {**dict(zip(("revision", "enabled", "program", "sha256", "home", "key_file"), row)), "amount": ContextLink._amount(db, account)}

    @staticmethod
    def _amount(db, account):
        row = db.execute("SELECT bytes FROM ai_context_amounts WHERE account=?", (account,)).fetchone()
        return row[0] if row and row[0] in AMOUNTS else AMOUNTS[0]

    def connect(self, account, *, program, home, key_file):
        """Save which Context to use. It stays off until the person turns it on."""
        account = self.history._account(account)
        program = os.path.realpath(_path(program, "the Context program"))
        home, key_file = _path(home, "the agent's folder"), _path(key_file, "the agent's key file")
        digest = fingerprint(_path(program, "the Context program"))
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._tables(db)
            if db.execute("SELECT 1 FROM ai_context_links WHERE account=?", (account,)).fetchone():
                raise HistoryError("This profile is already connected to Context; disconnect it first")
            # Never reuse a revision, so a request started before cannot match.
            db.execute("INSERT INTO ai_context_links VALUES(?,?,0,?,?,?,?)", (account, time.time_ns(), program, digest, home, key_file))
        return self.status(account)

    def disconnect(self, account):
        account = self.history._account(account)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._tables(db)
            if db.execute("DELETE FROM ai_context_links WHERE account=?", (account,)).rowcount != 1:
                raise HistoryError("This profile is not connected to Context")
            db.execute("DELETE FROM ai_context_amounts WHERE account=?", (account,))

    def allow(self, account, amount):
        """Choose how much Context may send for one question. Its policy can allow less."""
        if type(amount) is not int or amount not in AMOUNTS:
            raise HistoryError("Choose " + ", ".join(f"{a >> 10}" for a in AMOUNTS[:-1]) + f" or {AMOUNTS[-1] >> 10} KB")
        account = self.history._account(account)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._tables(db)
            self._link(db, account)
            db.execute("INSERT INTO ai_context_amounts VALUES(?,?) ON CONFLICT(account) DO UPDATE SET bytes=excluded.bytes", (account, amount))

    def switch(self, account, on):
        """Turning off takes effect for every request that has not been sent yet."""
        if type(on) is not bool:
            raise HistoryError("Choose on or off")
        account = self.history._account(account)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._tables(db)
            link = self._link(db, account)
            if on and fingerprint(link["program"]) != link["sha256"]:
                raise HistoryError("The Context program changed; disconnect, check it, and connect again")
            db.execute("UPDATE ai_context_links SET enabled=?,revision=revision+1 WHERE account=?", (int(on), account))

    def status(self, account):
        account = self.history._account(account)
        with self.history._db() as db:
            self._tables(db)
            row = db.execute("SELECT enabled,program,sha256,home FROM ai_context_links WHERE account=?", (account,)).fetchone()
            amount = self._amount(db, account)
        if row is None:
            return {"connected": False, "on": False}
        return {"connected": True, "on": bool(row[0]), "program": row[1], "program_sha256": row[2], "agent_folder": row[3], "bytes_per_question": amount}

    def records(self, account, limit=50):
        """The newest uses first. No question, answer or file text is kept."""
        if type(limit) is not int or not 1 <= limit <= MAX_RECORDS:
            raise HistoryError("Invalid record limit")
        account = self.history._account(account)
        with self.history._db() as db:
            self._tables(db)
            rows = db.execute("SELECT number,at,state,model,bytes,items FROM ai_context_uses WHERE account=? ORDER BY number DESC LIMIT ?", (account, limit)).fetchall()
        try:
            return [{"number": n, "at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(at)), "state": state,
                     "model": model, "bytes": size, "items": json.loads(items)} for n, at, state, model, size, items in rows]
        except (ValueError, OverflowError, TypeError):
            raise HistoryError("The Context record is damaged") from None

    def clear(self, account):
        account = self.history._account(account)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._tables(db)
            return db.execute("DELETE FROM ai_context_uses WHERE account=?", (account,)).rowcount

    def begin(self, account, model):
        """Write down a request before anything starts. Refuses while it is off."""
        account = self.history._account(account)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._tables(db)
            link = self._link(db, account)
            if not link["enabled"]:
                raise HistoryError("Context is off for this profile")
            db.execute("INSERT INTO ai_context_numbers VALUES(?,1) ON CONFLICT(account) DO UPDATE SET last=last+1", (account,))
            number = db.execute("SELECT last FROM ai_context_numbers WHERE account=?", (account,)).fetchone()[0]
            db.execute("INSERT INTO ai_context_uses VALUES(?,?,?,?,?,0,'[]')", (account, number, int(time.time()), OPEN, model))
            db.execute("DELETE FROM ai_context_uses WHERE account=? AND number<=?", (account, number - MAX_RECORDS))
        return Request(self, account, number, link)


class Request:
    """One question to Context, from the first record to the last."""

    def __init__(self, link, account, number, connection):
        self._store, self._account, self.number, self._connection = link, account, number, connection
        self.items, self.text, self._sent, self.nothing_found, self.rules_left_out = [], "", False, False, 0

    def _state(self, state, *, only_if_on=False):
        # A heading is text from a file, and the record keeps none.
        kept = [{k: v for k, v in i.items() if k != "section"} for i in self.items]
        with self._store.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._store._tables(db)
            if only_if_on:
                row = db.execute("SELECT revision,enabled FROM ai_context_links WHERE account=?", (self._account,)).fetchone()
                if row != (self._connection["revision"], 1):
                    state = "stopped"
            changed = db.execute("UPDATE ai_context_uses SET state=?,bytes=?,items=? WHERE account=? AND number=?",
                                 (state, len(self.text.encode("utf-8")), json.dumps(kept, ensure_ascii=True), self._account, self.number))
            if changed.rowcount != 1 and state == SENT:
                raise HistoryError("The Context record is missing; nothing was sent to the model")
        return state

    def close(self, state):
        allowed = WAS_SENT if self._sent else NOT_SENT
        if state not in allowed:
            raise HistoryError("Invalid Context state")
        self._state(state)

    @property
    def amount(self):
        """How much the person allows for one question, in bytes."""
        return self._connection["amount"]

    def fetch(self, question="", amount=None):
        """Get the approved files. Nothing has reached the model yet.

        With a question, Context returns the parts that match it. An older
        Context cannot search and returns whole files.
        """
        c, amount = self._connection, amount or self.amount
        # Without the option, a Context gives what AMOUNTS begins with.
        more = ["-budget", str(amount)] if amount != AMOUNTS[0] else []
        try:
            if fingerprint(c["program"]) != c["sha256"]:
                raise HistoryError("The Context program changed; disconnect, check it, and connect again")
            # The model server is on this machine, so the destination is always
            # "local". Context decides what that destination may receive.
            with McpSession([c["program"], "lab", "mcp", "-home", c["home"], "-agent-key-file", c["key_file"], "-destination", "local", *more],
                            timeout=TIMEOUT_SECONDS) as server:
                server.discover()
                tools = server.tools()
                if [t.name for t in tools] != [TOOL]:
                    raise HistoryError("The Context program does not offer what was expected")
                accepts = tools[0].input_schema.get("properties")
                search = question and isinstance(accepts, dict) and "question" in accepts
                # Context applies its own size limit.
                result = server.call(TOOL, {"question": search_text(question)} if search else {})
        except HistoryError:
            self.close("failed")
            raise
        except McpError as problem:
            self.close("failed")
            raise HistoryError(f"Context is not available. {problem}") from None
        if result.is_error:
            self.close("refused")
            if result.text == REFUSED:
                raise HistoryError(refused(amount, amount < self.amount))
            raise HistoryError(FOR_A_PERSON.get(result.text) or "Context gave nothing. " + visible(result.text)[:200])
        unmatched = _count(result, "no_match") if search else 0
        if unmatched and result.structured.get("entries") == []:
            self.close("refused")
            raise NothingFound("None of your approved files matches this question. Try other words. The model was not asked.")
        try:
            self.items = _items(result, amount)
        except HistoryError:
            self.close("failed")
            raise
        self.text = result.text
        self.rules_left_out = _count(result, "rules_left_out")
        self.nothing_found = unmatched > 0 and all(i["kind"] == "instruction" for i in self.items)
        return self

    def allow_sending(self):
        """The last check before the model gets the text."""
        if self._state(SENT, only_if_on=True) != SENT:
            raise HistoryError("Context was turned off or changed; nothing was sent to the model")
        self._sent = True


class Question:
    """One question, from Context's files to the answer. Every way to ask uses this.

    prepare() gets the files. Then a person sees them, and the caller calls
    send(), decline() or fail(). Only send() lets the model have anything.
    """

    def __init__(self, accounts, account, env):
        self._accounts, self.profile = accounts, accounts.get(account)
        self.model = self.profile.model
        self._gateway = self.profile.gateway(env)
        self._request, self.prompt, self.lowered = None, "", 0

    @property
    def items(self):
        return self._request.items

    @property
    def sent(self):
        """Whether the model may have the files already."""
        return self._request._sent

    @property
    def text(self):
        """What Context sent, without the question."""
        return self._request.text

    @property
    def number(self):
        return self._request.number

    @property
    def nothing_found(self):
        """No file matches, so only the owner's rules would be sent."""
        return self._request.nothing_found

    @property
    def rules_left_out(self):
        """How many parts of the owner's rules match but are not sent."""
        return self._request.rules_left_out

    def prepare(self, question):
        if self._request is not None:
            raise HistoryError("Start again for another question")
        compose(question, "")  # A bad question must not start anything.
        self._request = ContextLink(self._accounts).begin(self.profile.id, self.model)
        amount = self._fitting(self._request.amount)
        self.lowered = amount if amount < self._request.amount else 0
        self._request.fetch(question, amount)
        try:
            self.prompt = compose(question, self._request.text)
        except HistoryError:
            self.fail()
            raise

    def _fitting(self, amount):
        """The person's choice, or less if the model can keep less in view."""
        if amount == AMOUNTS[0]:
            return amount
        try:
            size = self._gateway.context_sizes([self.model]).get(self.model)
        except GatewayError:
            size = None  # Not every model program says it. A question that is too long is refused by it.
        if not size:
            return amount
        return max([a for a in AMOUNTS if a <= min(amount, (size - SPARE_TOKENS) * BYTES_PER_TOKEN)], default=AMOUNTS[0])

    @property
    def notes(self):
        """What a person has to know before saying yes, beside the list."""
        return [n for n in (f"This model has room for less, so Context was asked for {self.lowered >> 10} KB." if self.lowered else "", left_out(self.rules_left_out)) if n]

    def describe(self):
        return describe(self.items, self.model, self.profile.endpoint, self.nothing_found, self.notes)

    def decline(self):
        self._request.close("declined")

    def fail(self):
        self._request.close("failed")

    def send(self):
        """Call this only after a person allowed it."""
        try:
            if self._accounts.get(self.profile.id) != self.profile:
                raise HistoryError("Account changed; review current profile")
        except (AccountError, HistoryError):
            self.fail()
            raise
        self._request.allow_sending()
        try:
            answer = self._gateway.chat(self.model, self.prompt)
        except GatewayError:
            self._request.close("unanswered")
            raise
        self._request.close("answered")
        return answer


def _count(result, name):
    """A number that Context adds only when it is not zero."""
    count = result.structured.get(name, 0) if isinstance(result.structured, dict) else 0
    return count if type(count) is int and count > 0 else 0


def _label(entry):
    """How Context names one section of its rules in the text."""
    section = re.sub("\r\n|[\r\v\f\x85\u2028\u2029]", "\n", entry["section"])
    section = "".join(c for c in section if c in "\n\t" or unicodedata.category(c) != "Cc").strip("\n").replace("\n", " ")
    return section.replace("[", "(").replace("]", ")")


def _items(result, amount=AMOUNTS[0]):
    """Check that the list a person sees is the list the text really holds."""
    bad = HistoryError("Context sent something unexpected; nothing was sent to the model")
    data = result.structured
    if not isinstance(data, dict) or not isinstance(data.get("entries"), list) or not 1 <= len(data["entries"]) <= MAX_ITEMS:
        raise bad
    items, listed, total = [], [], 0
    for e in data["entries"]:
        if (not isinstance(e, dict) or e.get("kind") not in KINDS or not isinstance(e.get("content"), str)
                or not isinstance(e.get("id"), str) or not 1 <= len(e["id"]) <= 128 or not e["id"].isprintable()
                or not isinstance(e.get("revision"), str) or not 1 <= len(e["revision"]) <= 128 or not e["revision"].isprintable()):
            raise bad
        size = len(e["content"].encode("utf-8"))
        total += size
        item = {"id": e["id"], "kind": e["kind"], "revision": e["revision"], "bytes": size}
        if e.get("lines") is not None:
            lines = e["lines"]
            if not isinstance(lines, dict):
                raise bad
            item["lines"] = [lines.get(k) for k in ("first", "last", "of")]
            if any(type(n) is not int for n in item["lines"]) or not 1 <= item["lines"][0] <= item["lines"][1] <= item["lines"][2]:
                raise bad
        named = e["id"]
        if e["kind"] == "instruction" and "lines" in item:
            # A rule with lines is one whole section of a long document.
            section = e.setdefault("section", "")
            if not isinstance(section, str) or len(section) > MAX_SECTION:
                raise bad
            item["section"] = _label(e)
            named += ", " + (item["section"] or "beginning")
        elif "section" in e:
            raise bad
        items.append(item)
        listed.append(("rule", named, "", "", "") if e["kind"] == "instruction" else ("file", named, *map(str, item.get("lines", ("", "", "")))))
    listed.sort()
    # A rule is never cut, and its text is not quoted, so what follows its name means nothing.
    shown = sorted((kind, name, *(lines if kind == "file" else ("", "", ""))) for kind, name, *lines in _HEADER.findall(result.text))
    if total > amount or len(result.text) > MAX_PROMPT_BYTES or shown != listed:
        raise bad
    return items


def compose(question, text):
    """The question first: Context's text ends by asking for an answer to it."""
    if not isinstance(question, str) or not question.strip():
        raise HistoryError("A nonempty chat prompt is required")
    prompt = "The user asks:\n" + question.strip() + "\n\nGoreeCloud Context sent this for your answer:\n\n" + text
    if len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES:
        raise HistoryError("The question and the Context files are too long together")
    return prompt


def describe(items, model, endpoint, nothing_found=False, notes=()):
    """What a person reads before saying yes."""
    lines = ["Context would send this to the model " + visible(model) + " at " + visible(endpoint) + ":"]
    for i in items:
        what = "rule to follow" if i["kind"] == "instruction" else "information"
        lines.append(f"  {place(i)} ({what}, {i['bytes']} bytes)")
    if nothing_found:
        lines.append("None of your files matches the question. You can say no and try other words.")
    lines += notes
    lines += ["GoreeCloud AI cannot tell whether that server passes text on.",
              "The answer may repeat what is in these files. A hidden order in a file can mislead the model."]
    return "\n".join(lines) + "\n"
