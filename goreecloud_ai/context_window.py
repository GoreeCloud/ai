"""A window to ask with GoreeCloud Context: see the files, then allow or refuse.

A small Qt Quick program draws the window (desktop/context). It shows the state
it is given and reports what the person chose, as one JSON object on each line.
Every decision stays here, and that program gets no token, key or file path that
it does not have to show.
"""
import calendar
import contextlib
import html
import json
import os
import re
import subprocess
import threading
import time
from pathlib import Path

from .accounts import AccountError
from .context_link import (AMOUNTS, WAS_SENT, ContextLink, NothingFound, Question, fingerprint, left_out, names, place, readable, visible)
from .gateway import GatewayError
from .history import HistoryError

PROBLEMS = (AccountError, HistoryError, GatewayError)
# A click or key press meant for the previous screen must not allow anything.
SETTLE_SECONDS = 0.7
MAX_LINE = 1024 * 1024
LOOKS = ("computer", "light", "dark")
PROGRAM = Path(__file__).resolve().parent.parent / "desktop" / "context" / "build" / "goreecloud-ai-context"
RESULTS = {
    "answered": "Sent and answered",
    "unanswered": "Sent, but no answer came",
    "sent": "Sent, then interrupted",
    "declined": "Not sent. You said no",
    "stopped": "Not sent. Context was turned off",
    "refused": "Not sent. Context gave nothing",
    "failed": "Not sent. Something went wrong",
    "started": "Not sent. It was interrupted",
}
SURPRISE = "Something unexpected happened. Look at the record to see what was sent."
_FILE = re.compile(r"^\[file: (.+)\]\n(?:\(lines (\d+) to (\d+) of (\d+)\)\n)?((?:>.*(?:\n|\Z))*)", re.M)
_WORD = re.compile(r"\w+")
# Too common to say why a part was found.
_PLAIN = frozenset("about does from have into that their them then there they this what when where which will with your".split())


def size(count):
    return f"{count} bytes" if count < 1000 else f"{count / 1000:.1f} KB"


def when(stamp, now=None):
    at = time.localtime(calendar.timegm(time.strptime(stamp, "%Y-%m-%dT%H:%M:%SZ")))
    today = time.localtime(now)
    days = (calendar.timegm((*today[:3], 0, 0, 0)) - calendar.timegm((*at[:3], 0, 0, 0))) // 86400
    clock = f"{at.tm_hour % 12 or 12}:{at.tm_min:02d} {'AM' if at.tm_hour < 12 else 'PM'}"
    if days in (0, 1):
        return ("Today, " if days == 0 else "Yesterday, ") + clock
    return f"{time.strftime('%B', at)} {at.tm_mday}{'' if at.tm_year == today.tm_year else ', ' + str(at.tm_year)}, {clock}"


def _root(word):
    """Roughly the same word: "tents" and "tent"."""
    word = word.lower()
    for end in ("ing", "ed", "s"):
        if word.endswith(end) and len(word) - len(end) >= 3:
            return word[:-len(end)].rstrip("e")
    return word.rstrip("e")


def _marked(line, roots):
    """One line as safe rich text, with the words of the question marked."""
    out, at = [], 0
    for m in _WORD.finditer(line):
        if _root(m[0]) in roots:
            out += [html.escape(line[at:m.start()]), "\x01", html.escape(m[0]), "\x02"]
            at = m.end()
    return "".join(out) + html.escape(line[at:])


def pages(items, text, question):
    """Every part of a file as it stands in the text that would be sent.

    It is read back from that text and not from Context's list, so the page
    cannot show something else than what goes out.
    """
    roots = {_root(w) for w in _WORD.findall(question) if len(w) > 3 and w.lower() not in _PLAIN}
    found = {}
    for m in _FILE.finditer(text):
        lines = [int(n) for n in m.groups()[1:4]] if m[2] else None
        found.setdefault((m[1], tuple(lines or ())), []).append([row[2:] for row in m[5].splitlines()])
    out, shown = [], {}
    for item in items:
        lines = item.get("lines")
        part = {"name": visible(item["id"]), "rule": item["kind"] == "instruction", "size": size(item["bytes"]),
                "place": "A rule to follow" if item["kind"] == "instruction" else "Lines {} to {} of {}".format(*lines) if lines else "The whole file"}
        if "section" in item:
            # The last heading says most, and there is little room.
            part["place"] = "Rule: " + (visible(item["section"].split(" > ")[-1]) or "the beginning")
        elif lines and lines[0] == lines[1]:
            part["place"] = f"Line {lines[0]} of {lines[2]}"
        if not part["rule"]:
            rows = found[item["id"], tuple(lines or ())].pop(0)
            # Numbers are shown only where they are certain.
            sure = lines and len(rows) == lines[1] - lines[0] + 1
            part["rows"] = [{"n": lines[0] + n if sure else 0, "head": len(h[1]) if (h := re.match(r"(#{1,6}) ", row)) else 0,
                             "html": _marked(visible(row[h.end():] if h else row).replace("\\u0009", "\t"), roots)} for n, row in enumerate(rows) if row.strip()]
            if lines:
                before = shown.get(item["id"])
                left = (before[1] if before else lines[2]) - (lines[1] - lines[0] + 1)
                if before:
                    before[0]["rest"] = 0  # Said once, after the last part of a file.
                shown[item["id"]] = part, left
                part["rest"] = max(0, left)
        out.append(part)
    return out


def _thread(job):
    threading.Thread(target=job, daemon=True).start()


class Desk:
    """What the window shows, and what each choice does."""

    def __init__(self, accounts, account, env, emit, look=None, start=_thread, clock=time.monotonic):
        self.accounts, self.account, self.env, self.emit, self.start, self.clock = accounts, account, env, emit, start, clock
        self.link, self.profile = ContextLink(accounts), accounts.get(account)
        self.lock = threading.RLock()
        self.question, self.asked, self.reply, self.since = None, "", "", 0
        self.screen, self.message, self.fresh = "ask", "", False
        self.closed, self.look = False, look or self._choice("look", LOOKS)

    # Choices that stay

    def _choice(self, name, allowed):
        with self.link.history._db() as db:
            db.execute("CREATE TABLE IF NOT EXISTS ai_window_choices (name TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
            row = db.execute("SELECT value FROM ai_window_choices WHERE name=?", (name,)).fetchone()
        return row[0] if row and row[0] in allowed else allowed[0]

    def _choose(self, name, value):
        with self.link.history._db() as db:
            db.execute("CREATE TABLE IF NOT EXISTS ai_window_choices (name TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
            db.execute("INSERT INTO ai_window_choices VALUES(?,?) ON CONFLICT(name) DO UPDATE SET value=excluded.value", (name, value))

    # What is shown

    def _rows(self, limit):
        out = []
        for r in self.link.records(self.account, limit):
            different = names(r["items"])
            parts = {n: [i for i in r["items"] if i["id"] == n] for n in different}
            files = [place(p[0]) if len(p) == 1 else f"{visible(n)}, {len(p)} parts" for n, p in parts.items()]
            # A rule says little beside a file.
            if len(files) > 1:
                rules = {i["id"] for i in r["items"] if i["kind"] == "instruction"}
                files = [f for n, f in zip(different, files) if n not in rules] or files
            out.append({"done": r["state"] == "answered", "sent": r["state"] in WAS_SENT, "files": ", ".join(files), "result": RESULTS.get(r["state"], visible(r["state"])),
                        "when": when(r["at"]), "size": size(r["bytes"]) if r["bytes"] else ""})
        return out

    def state(self):
        s = {"screen": self.screen, "message": self.message, "fresh": self.fresh, "look": self.look,
             "profile": {"name": visible(self.profile.name), "model": visible(self.profile.model), "endpoint": visible(self.profile.endpoint)}}
        try:
            link = self.link.status(self.account)
            s["rows"] = self._rows(500 if self.screen == "record" else 3) if self.screen in ("ask", "record") else []
        except PROBLEMS as problem:
            link, s["rows"], s["message"] = {"connected": False, "on": False}, [], self.message or str(problem)
        s["context"] = {"connected": link["connected"], "on": link["on"], "program": visible(link.get("program", "")), "folder": visible(link.get("agent_folder", "")),
                        "amount": str(link.get("bytes_per_question", AMOUNTS[0])), "amounts": [{"value": str(a), "text": f"{a >> 10} KB"} for a in AMOUNTS]}
        if self.screen == "ask" and not link["connected"]:
            s["screen"] = "connect"
        q = self.question
        if self.screen in ("review", "nothing", "answering", "answer") and q is not None:
            files = len(names([i for i in q.items if i["kind"] != "instruction"]))
            s["review"] = {"number": q.number, "question": readable(self.asked), "exact": readable(q.prompt), "can_send": bool(q.items), "files": files,
                           "rules": len(q.items) - sum(i["kind"] != "instruction" for i in q.items), "parts": pages(q.items, q.text, self.asked)}
            # Not left to the model: a small one may forget to say it.
            s["message"] = s["message"] or ("" if self.screen == "answering" else left_out(q.rules_left_out, True) if self.screen == "answer" else " ".join(q.notes))
        elif self.screen == "nothing":
            s["review"] = {"number": 0, "question": readable(self.asked), "exact": "", "can_send": False, "files": 0, "rules": 0, "parts": []}
        if self.screen == "answer":
            s["answer"] = readable(self.reply)
        return s

    def show(self, screen, message="", fresh=False):
        with self.lock:
            self.screen, self.message, self.fresh = screen, message, fresh
            if screen == "ask":
                self.question = None
            if screen in ("review", "nothing"):
                self.since = self.clock()
            if not self.closed:
                self.emit(self.state())
            self.fresh = False

    # What a person does

    def handle(self, m):
        """One choice from the window. Anything unknown or out of place does nothing."""
        with self.lock:
            act = self.ACTIONS.get(m.get("do")) if isinstance(m, dict) and isinstance(m.get("do"), str) else None
            if act is None or self.closed:
                return
            fields, act = act
            values = [m.get(name) for name in fields]
            if any(type(v) is not kind for v, kind in zip(values, fields.values())):
                return
            act(self, *values)

    def _ready(self):
        self.show(self.screen, self.message)

    def _go(self, screen):
        if screen not in ("ask", "record", "connection", "settings") or self.screen in ("finding", "answering"):
            return
        message = ""
        if self.screen in ("review", "nothing") and self.question is not None:
            # Walking away is a no.
            message = self._refuse()
        self.question = None
        self.show(screen, message)

    def _refuse(self, state="declined"):
        try:
            self.question._request.close(state)
        except PROBLEMS as problem:
            return str(problem)
        return "Nothing was sent."

    def _find(self, text):
        if self.screen != "ask":
            return
        self.asked = text
        try:
            question = Question(self.accounts, self.account, self.env)
        except PROBLEMS as problem:
            return self.show("ask", str(problem))
        self.question = question
        self.show("finding")
        self.start(lambda: self._work(lambda: question.prepare(text), self._found))

    def _work(self, job, then):
        value = problem = None
        try:
            value = job()
        except PROBLEMS as found:
            problem = found
        except Exception:
            problem = HistoryError(SURPRISE)
        with self.lock:
            if not self.closed:
                then(value, problem)

    def _found(self, _, problem):
        if isinstance(problem, NothingFound):
            self.question = None
            self.show("nothing")
        elif problem is not None:
            self.show("ask", str(problem))
        else:
            self.show("nothing" if self.question.nothing_found else "review")

    def _send(self, number):
        # The number ties a yes to the files that were on the screen.
        if self.screen not in ("review", "nothing") or self.question is None or number != self.question.number or self.clock() - self.since < SETTLE_SECONDS:
            return
        question = self.question
        self.show("answering")
        self.start(lambda: self._work(question.send, self._answered))

    def _answered(self, value, problem):
        if problem is not None:
            return self.show("ask", str(problem))
        self.reply = value
        self.show("answer", fresh=True)

    def _switch(self, on):
        try:
            self.link.switch(self.account, on)
        except PROBLEMS as problem:
            return self.show(self.screen, str(problem))
        if on:
            self.show(self.screen, "")
        elif self.screen in ("review", "nothing") and self.question is not None:
            # Sending would be refused too. This closes the record and says so now.
            self._refuse("stopped")
            self.show("ask", "Context is off. Nothing was sent.")
        elif self.screen == "answering" and self.question.sent:
            self.show("answering", "Context is off for the next question. The model already has the files for this one.")
        else:
            self.show(self.screen)

    def _connect(self, program, home, key_file):
        try:
            self.link.connect(self.account, program=program, home=home, key_file=key_file)
        except PROBLEMS as problem:
            return self.show(self.screen, str(problem))
        self.show("ask", "Connected. Turn Context on when you want to use it.")

    def _disconnect(self):
        if self.screen != "connection":
            return
        try:
            self.link.disconnect(self.account)
        except PROBLEMS as problem:
            return self.show("connection", str(problem))
        self.show("ask", "Disconnected. The record stays.")

    def _allow(self, amount):
        if self.screen != "connection" or amount not in map(str, AMOUNTS):
            return
        try:
            self.link.allow(self.account, int(amount))
        except PROBLEMS as problem:
            return self.show("connection", str(problem))
        self.show("connection")

    def _clear(self):
        if self.screen != "record":
            return
        try:
            self.link.clear(self.account)
        except PROBLEMS as problem:
            return self.show("record", str(problem))
        self.show("record")

    def _set_look(self, look):
        if look in LOOKS:
            try:
                self._choose("look", look)
            except PROBLEMS as problem:
                return self.show(self.screen, str(problem))
            self.look = look
            self.show(self.screen)

    def close(self):
        """The window is gone. A question that waits for a yes gets a no."""
        with self.lock:
            if self.screen in ("review", "nothing") and self.question is not None:
                self._refuse()
            self.closed = True

    ACTIONS = {
        "allow": ({"to": str}, _allow),
        "ready": ({}, _ready), "go": ({"to": str}, _go), "find": ({"question": str}, _find), "send": ({"number": int}, _send),
        "switch": ({"on": bool}, _switch), "connect": ({"program": str, "home": str, "key_file": str}, _connect),
        "disconnect": ({}, _disconnect), "clear": ({}, _clear), "look": ({"to": str}, _set_look),
    }


def launch(accounts, account, env, theme=None):
    """Open the window and stay until it closes."""
    program = env.get("GCAI_CONTEXT_WINDOW") or str(PROGRAM)
    if not os.path.isfile(program):
        raise HistoryError("The window program is not built yet. docs/CONTEXT.md says how")
    fingerprint(program)  # Only a program that nobody else can change.
    if not any(env.get(name) for name in ("DISPLAY", "WAYLAND_DISPLAY", "QT_QPA_PLATFORM")):
        raise HistoryError("There is no desktop to open a window on")
    writing = threading.Lock()

    def emit(state):
        with writing:
            try:
                window.stdin.write(json.dumps(state, ensure_ascii=True).encode() + b"\n")
                window.stdin.flush()
            except OSError:
                pass  # The window is gone; the loop below ends.

    desk = Desk(accounts, account, env, emit, theme)
    # The window has no use for the tokens of this program.
    window = subprocess.Popen([program], stdin=subprocess.PIPE, stdout=subprocess.PIPE, env={k: v for k, v in env.items() if not k.startswith("GCAI_")})
    ready = False
    try:
        while line := window.stdout.readline(MAX_LINE):
            try:
                message = json.loads(line)
            except ValueError:
                break
            ready = True
            desk.handle(message)
    finally:
        desk.close()
        with contextlib.suppress(OSError):
            window.stdin.close()  # Something may still wait to be written to a window that is gone.
        window.stdout.close()
        try:
            code = window.wait(5)
        except subprocess.TimeoutExpired:
            window.kill()
            code = window.wait()
    if not ready:
        raise HistoryError("There is no desktop to open a window on")
    if code:
        raise HistoryError("The window stopped unexpectedly. The record says what was sent")
