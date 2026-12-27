import json
import os
import stat
import sys
import threading
import time

import pytest

from goreecloud_ai import context_window
from goreecloud_ai.accounts import Account
from goreecloud_ai.context_link import NOT_SENT, WAS_SENT
from goreecloud_ai.context_window import RESULTS, SETTLE_SECONDS, Desk, launch, pages, size, when
from goreecloud_ai.history import HistoryError
from test_context_link import AWAY, BUSY, CHANGED, ROOM, SHUT, ctx  # noqa: F401  (the same stand-ins)


class Window:
    """Stands in for the picture: it keeps the states and passes on choices."""

    def __init__(self, ctx, **more):
        self.states, self.now, self.jobs = [], 100.0, []
        self.desk = Desk(ctx.store, "home", __import__("os").environ, lambda s: self.states.append(json.loads(json.dumps(s))),
                         start=lambda job: job() if self.eager else self.jobs.append(job), clock=lambda: self.now, **more)
        self.eager = True
        self.do("ready")

    def do(self, act, wait=1.0, **more):
        self.now += wait
        self.desk.handle({"do": act, **more})
        return self.s

    @property
    def s(self):
        return self.states[-1]

    def ask(self, question="Where are the tents?"):
        return self.do("find", question=question)

    def send(self, **more):
        return self.do("send", number=self.s["review"]["number"], **more)


@pytest.fixture
def window(ctx):
    def open_(mode="search", on=True, connect=True, **more):
        if connect:
            ctx.connect(mode, on=on)
        return Window(ctx, **more)
    return open_


def test_a_person_sees_everything_and_allows_it_once(ctx, window):
    w = window()
    assert w.s["screen"] == "ask" and w.s["context"]["on"]
    review = w.ask()["review"]
    assert [s["screen"] for s in w.states] == ["ask", "finding", "review"]
    assert ctx.server.seen == [] and ctx.states() == ["started"]
    assert [(p["name"], p["place"], p["rule"], p["size"]) for p in review["parts"]] == [
        ("house", "A rule to follow", True, "8 bytes"), ("trip", "Lines 3 to 4 of 9", False, "14 bytes"), ("trip", "Line 7 of 9", False, "13 bytes")]
    assert (review["files"], review["rules"], review["can_send"]) == (1, 1, True)
    s = w.send()
    [body] = ctx.server.seen
    # What the window showed as the exact text is exactly what went out.
    assert body["messages"][0]["content"] == review["exact"] and "tools" not in body
    assert s["screen"] == "answer" and s["answer"] == "In the garage.\\u001b[2J" and s["fresh"] is True
    assert ctx.states() == ["answered"]
    # The next question asks again, and the old yes is worth nothing.
    w.do("go", to="ask")
    w.ask()
    w.do("send", number=review["number"])
    assert w.s["screen"] == "review" and len(ctx.server.seen) == 1


def test_a_yes_needs_time_and_the_right_question(ctx, window):
    w = window()
    number = w.ask()["review"]["number"]
    w.do("send", wait=SETTLE_SECONDS - 0.01, number=number)
    for wrong in (number + 1, True, str(number), float(number), None):
        w.do("send", number=wrong)
    assert w.s["screen"] == "review" and ctx.server.seen == []
    assert w.do("send", number=number)["screen"] == "answer"


@pytest.mark.parametrize("to", ["ask", "record", "connection", "settings"])
def test_walking_away_is_a_no(ctx, window, to):
    w = window()
    w.ask()
    s = w.do("go", to=to)
    assert ctx.states() == ["declined"] and s["screen"] == to and s["message"] == "Nothing was sent." and "review" not in s
    w.do("send", number=1)
    assert ctx.server.seen == [] and w.s["screen"] == to


def test_closing_is_a_no(ctx, window):
    w = window()
    number = w.ask()["review"]["number"]
    w.desk.close()
    w.do("send", number=number)
    assert ctx.states() == ["declined"] and ctx.server.seen == []


def test_the_switch(ctx, window):
    w = window()
    w.ask()
    s = w.do("switch", on=False)
    assert ctx.states() == ["stopped"] and s["screen"] == "ask" and s["message"] == "Context is off. Nothing was sent." and not s["context"]["on"]
    calls = len(ctx.calls)
    assert "Context is off for this profile" in w.ask()["message"] and len(ctx.calls) == calls and ctx.server.seen == []
    # Asking for what already is changes nothing.
    assert w.do("switch", on=False)["context"]["on"] is False
    assert w.do("switch", on=True)["context"]["on"] is True
    # Turned off somewhere else, a yes sends nothing.
    w.ask()
    ctx.link.switch("home", False)
    s = w.send()
    assert "nothing was sent to the model" in s["message"] and s["screen"] == "ask" and ctx.states()[0] == "stopped" and ctx.server.seen == []


def test_while_the_model_answers(ctx, window):
    w = window()
    w.ask()
    w.eager = False
    assert w.send()["screen"] == "answering"
    for act in ({"do": "go", "to": "record"}, {"do": "find", "question": "x"}, {"do": "send", "number": 1}, {"do": "clear"}, {"do": "disconnect"}):
        w.desk.handle(act)
    assert w.s["screen"] == "answering" and len(w.jobs) == 1
    # Turned off in the moment before sending: it says nothing false, and nothing is sent.
    s = w.do("switch", on=False)
    assert s["message"] == "" and s["screen"] == "answering"
    w.jobs.pop()()
    assert w.s["screen"] == "ask" and "nothing was sent" in w.s["message"] and ctx.states() == ["stopped"] and ctx.server.seen == []
    # Turned off when the model has the files: this answer still comes.
    w.do("switch", on=True)
    w.eager = True
    w.ask()
    w.eager, ctx.server.delay = False, 1
    w.send()
    slow = threading.Thread(target=w.jobs.pop())
    slow.start()
    while not ctx.server.seen:
        time.sleep(0.01)
    s = w.do("switch", on=False)
    assert "The model already has the files" in s["message"] and s["screen"] == "answering"
    slow.join()
    assert w.s["screen"] == "answer" and ctx.states()[0] == "answered"


def test_nothing_found(ctx, window):
    w = window("search-none")
    s = w.ask()
    assert s["screen"] == "nothing" and s["review"]["can_send"] is False and s["review"]["question"] == "Where are the tents?" and ctx.states() == ["refused"]
    w.do("send", number=0)
    assert w.s["screen"] == "nothing" and ctx.server.seen == []
    assert w.do("go", to="ask")["message"] == "" and ctx.states() == ["refused"]


def test_only_rules_match(ctx, window):
    w = window("search-rules")
    s = w.ask()
    assert s["screen"] == "nothing" and s["review"]["can_send"] and (s["review"]["files"], s["review"]["rules"]) == (0, 1)
    assert w.send()["screen"] == "answer" and len(ctx.server.seen) == 1


def test_problems_are_told(ctx, window, monkeypatch):
    w = window("refuses")
    s = w.ask()
    assert s["screen"] == "ask" and "Context gave nothing. context refused\\u001b the request" in s["message"] and s["fresh"] is False
    assert "nonempty" in w.ask(" \n")["message"] and ctx.states() == ["refused"]
    monkeypatch.setattr(context_window.Question, "prepare", lambda *_: 1 / 0)
    assert "Something unexpected happened" in w.ask()["message"] and w.s["screen"] == "ask"


@pytest.mark.parametrize("mode,words", [("changed", CHANGED), ("busy", BUSY), ("away", AWAY), ("shut", SHUT)])
def test_the_window_says_it_for_a_person(ctx, window, mode, words):
    s = window(mode).ask()
    assert s["screen"] == "ask" and s["message"] == words and s.get("review") is None
    assert ctx.states() == ["refused"] and ctx.server.seen == []


def test_a_model_that_fails(ctx, window):
    ctx.server.status = 500
    w = window()
    w.ask()
    s = w.send()
    assert s["screen"] == "ask" and s["message"] and s["fresh"] is False and ctx.states() == ["unanswered"]
    assert w.desk.question is None  # The files are let go.


def test_a_changed_profile_gets_nothing(ctx, window, monkeypatch):
    w = window()
    w.ask()
    other = Account("home", "home", w.desk.profile.endpoint, "another-model")
    monkeypatch.setattr(ctx.store, "get", lambda account: other)
    assert "Account changed" in w.send()["message"] and ctx.states() == ["failed"] and ctx.server.seen == []


def test_connecting(ctx, window):
    w = window(connect=False)
    assert w.s["screen"] == "connect" and not w.s["context"]["connected"]
    assert "as a full path" in w.do("connect", program="", home="", key_file="")["message"] and w.s["screen"] == "connect"
    s = w.do("connect", program=str(ctx.program), home=str(ctx.dir / "search"), key_file=str(ctx.dir / "agent.key"))
    # Connecting does not turn it on, and the key's place is not shown.
    assert s["screen"] == "ask" and s["context"]["on"] is False and ctx.calls == [] and "agent.key" not in json.dumps(w.states)
    w.do("disconnect")
    assert ctx.link.status("home")["connected"]  # Only from its own page.
    assert w.do("go", to="connection")["context"]["program"] == str(ctx.program)
    assert w.do("disconnect")["screen"] == "connect" and not ctx.link.status("home")["connected"]


def test_the_record(ctx, window):
    w = window()
    w.ask()
    w.do("go", to="ask")
    w.do("clear")
    assert len(ctx.states()) == 1  # Only from its own page.
    [row] = w.do("go", to="record")["rows"]
    assert row["files"] == "trip, 2 parts" and row["result"] == "Not sent. You said no" and row["size"] == "136 bytes" and row["when"].startswith(("Today, ", "Yesterday, ")) and not row["done"] and not row["sent"]
    assert "Where are" not in json.dumps(w.s)
    assert w.do("clear")["rows"] == [] and ctx.states() == []


def test_the_look_is_kept(ctx, window):
    w = window()
    assert w.s["look"] == "computer"
    assert w.do("look", to="dark")["look"] == "dark"
    w.do("look", to="pink")
    assert Window(ctx).s["look"] == "dark" and Window(ctx, look="light").s["look"] == "light" and Window(ctx).s["look"] == "dark"


def test_strange_messages_do_nothing(ctx, window):
    w = window()
    before = len(w.states)
    for strange in (None, 5, [], {}, {"do": None}, {"do": "nope"}, {"do": "__class__"}, {"do": "find"}, {"do": "find", "question": 5}, {"do": "go", "to": "review"}, {"do": "go"},
                    {"do": "switch", "on": 1}, {"do": "connect", "program": "/x"}, {"do": "send", "number": 1}):
        w.desk.handle(strange)
    assert len(w.states) == before and ctx.calls == []


def page(content, question="", lines=(5, 7, 40), name="trip"):
    item = {"id": name, "kind": "knowledge", "revision": "r", "bytes": 1, "lines": list(lines)}
    text = f"[file: {name}]\n(lines {lines[0]} to {lines[1]} of {lines[2]})\n" + "\n".join("> " + row if row else ">" for row in content.split("\n")) + "\n\nThe end."
    [part] = pages([item], text, question)
    return part


def test_a_page_is_what_goes_out():
    part = page("# Tents\n\nTwo tents, one <b>big</b> & old.", "Where is the tent?")
    assert part["rows"] == [{"n": 5, "head": 1, "html": "\x01Tents\x02"}, {"n": 7, "head": 0, "html": "Two \x01tents\x02, one &lt;b&gt;big&lt;/b&gt; &amp; old."}]
    assert part["rest"] == 37
    # Nothing in a file can add markup, a mark or a hidden character.
    [row] = page("<img src='http://x/'>\x01\u202e\x1b[2J", "", (1, 1, 1))["rows"]
    assert row["html"] == "&lt;img src=&#x27;http://x/&#x27;&gt;\\u0001\\u202e\\u001b[2J"
    assert page("<i>a</i> tent <u>", "tent")["rows"][0]["html"] == "&lt;i&gt;a&lt;/i&gt; \x01tent\x02 &lt;u&gt;"
    # Without certainty there are no numbers.
    assert [r["n"] for r in page("one\ntwo")["rows"]] == [0, 0]


def test_parts_of_one_file_say_once_what_stays():
    items = [{"id": "a", "kind": "knowledge", "revision": "r", "bytes": 1, "lines": [n, n, 9]} for n in (2, 5)]
    text = "[file: a]\n(lines 2 to 2 of 9)\n> two\n\n[file: a]\n(lines 5 to 5 of 9)\n> five\n"
    first, second = pages(items, text, "")
    assert (first["rest"], second["rest"]) == (0, 7) and first["rows"][0]["html"] == "two" and second["rows"][0]["n"] == 5


def test_every_result_has_words():
    assert set(RESULTS) == set(NOT_SENT + WAS_SENT)
    assert all(RESULTS[s].startswith("Not sent") for s in NOT_SENT) and all(RESULTS[s].startswith("Sent") for s in WAS_SENT)


def test_words(monkeypatch):
    monkeypatch.setenv("TZ", "America/Chicago")
    time.tzset()
    try:
        now = 1798114200  # 2026-12-24, 6:10 AM in Chicago
        assert [when(s, now) for s in ("2026-12-24T12:07:00Z", "2026-12-24T05:59:00Z", "2026-12-22T18:00:00Z", "2025-12-24T06:05:00Z")] == [
            "Today, 6:07 AM", "Yesterday, 11:59 PM", "December 22, 12:00 PM", "December 24, 2025, 12:05 AM"]
    finally:
        monkeypatch.undo()
        time.tzset()
    assert (size(999), size(1540)) == ("999 bytes", "1.5 KB")


def test_the_command(ctx, monkeypatch):
    seen = []
    monkeypatch.setattr(context_window, "launch", lambda *a, **k: seen.append((a[1], k)))
    assert ctx.run("context-window", "--id", "home", "--theme", "dark")[0] == 0 and ctx.run("context-window", "--id", "home")[0] == 0
    assert seen == [("home", {"theme": "dark"}), ("home", {"theme": None})]


# A window program without a picture. It says what it was given, then follows its steps.
PICTURE = r'''#!%s
import json, os, sys
def say(m): sys.stdout.write((m if isinstance(m, str) else json.dumps(m)) + "\n"); sys.stdout.flush()
def state(): return json.loads(sys.stdin.readline())
open(os.environ["NOTES"], "w").write(json.dumps(sorted(os.environ)))
if os.environ["STEPS"] == "silent": sys.exit(0)
say({"do": "ready"}); state()
if os.environ["STEPS"] == "broken": say("{nonsense"); sys.stdin.read(); sys.exit(0)
if os.environ["STEPS"] == "crash": sys.exit(9)
say({"do": "find", "question": "Where are the tents?"}); state(); s = state(); assert s["screen"] == "review"
''' % sys.executable


@pytest.fixture
def picture(ctx, tmp_path):
    program = tmp_path / "picture"
    program.write_text(PICTURE)
    program.chmod(0o755)

    def run(steps, **more):
        env = {"PATH": "/usr/bin:/bin", "DISPLAY": ":0", "GCAI_CONTEXT_WINDOW": str(program), "GCAI_ACCOUNT_TOKEN_HOME": "token", "NOTES": str(tmp_path / "notes"), "STEPS": steps, **more}
        launch(ctx.store, "home", {k: v for k, v in env.items() if v})
    run.program = program
    return run


def test_the_window_program_gets_no_token_and_leaving_is_a_no(ctx, picture, tmp_path):
    ctx.connect("search")
    picture("ask")
    assert not any(name.startswith("GCAI_") for name in json.loads((tmp_path / "notes").read_text()))
    assert ctx.states() == ["declined"] and ctx.server.seen == []


@pytest.mark.parametrize("steps,words", [("silent", "no desktop"), ("crash", "stopped unexpectedly")])
def test_a_window_program_that_fails(ctx, picture, steps, words):
    with pytest.raises(HistoryError, match=words):
        picture(steps)


def test_nonsense_ends_the_window(ctx, picture):
    picture("broken")


def test_the_window_program_must_be_there_and_safe(ctx, picture):
    with pytest.raises(HistoryError, match="no desktop"):
        picture("ask", DISPLAY="")
    picture.program.chmod(picture.program.stat().st_mode | stat.S_IWGRP)
    with pytest.raises(HistoryError, match="only you or an administrator"):
        picture("ask")
    with pytest.raises(HistoryError, match="not built yet"):
        picture("ask", GCAI_CONTEXT_WINDOW="/nowhere/picture")


def test_threads_do_the_slow_work(ctx):
    ctx.connect("search")
    got, ready = [], threading.Event()

    def emit(state):
        got.append(state["screen"])
        if state["screen"] == "review":
            ready.set()
    desk = Desk(ctx.store, "home", __import__("os").environ, emit)
    desk.handle({"do": "find", "question": "Where are the tents?"})
    assert ready.wait(20) and got == ["finding", "review"]


def test_rules_by_section_in_the_window(ctx, window):
    w = window("search-parts")
    s = w.ask()
    assert [(p["name"], p["place"]) for p in s["review"]["parts"]] == [("book", "Rule: the beginning"), ("book", "Rule: Backups (daily)  now"), ("trip", "Lines 3 to 4 of 9")]
    assert s["message"] == "3 more parts of your rules match too. The model will not see them."
    s = w.send()
    assert s["screen"] == "answer" and s["message"] == "The model did not see 3 parts of your rules that match this question."
    # It stays there when something else changes.
    assert "did not see 3 parts" in w.do("switch", on=False)["message"]
    s = w.do("go", to="record")
    assert s["message"] == "" and s["rows"][0]["files"] == "trip, lines 3 to 4 of 9"


def test_the_note_about_rules_waits_for_the_answer(ctx, window):
    w = window("search-parts")
    w.ask()
    w.eager = False
    s = w.send()
    assert s["screen"] == "answering" and s["message"] == ""
    w.jobs.pop()()
    assert w.s["screen"] == "answer" and "did not see 3 parts" in w.s["message"]


def test_nothing_is_said_when_no_rule_is_left_out(ctx, window):
    w = window("search-parts-none")
    assert w.ask()["message"] == "" and w.send()["message"] == ""


def test_choosing_how_much_in_the_window(ctx, window):
    w = window("fill")
    # Only on the page that shows it, and only what it offers.
    w.do("allow", to="8192")
    s = w.do("go", to="connection")
    assert s["context"]["amount"] == "4096" and [a["text"] for a in s["context"]["amounts"]] == ["4 KB", "8 KB", "16 KB", "24 KB"]
    for wrong in ("8191", "", "all", 8192):
        w.do("allow", to=wrong)
    assert w.s["context"]["amount"] == "4096"
    s = w.do("allow", to="16384")
    assert s["screen"] == "connection" and s["context"]["amount"] == "16384" and s["message"] == ""
    w.do("go", to="ask")
    ctx.server.room = 4780
    s = w.ask()
    assert s["message"] == ROOM and ctx.calls[-1][0][-1] == "8192"


def test_both_notes_fit_beside_each_other(ctx, window):
    w = window("search-parts")
    ctx.link.allow("home", 16384)
    ctx.server.room = 4780
    assert w.ask()["message"] == ROOM + " 3 more parts of your rules match too. The model will not see them."
    assert w.send()["message"] == "The model did not see 3 parts of your rules that match this question."


def test_a_window_that_closes_at_the_wrong_moment(ctx):
    program = ctx.dir / "window"
    program.write_text("#!" + sys.executable + "\nimport os\nos.close(0)\nos.write(1, b'{\"do\": \"ready\"}\\n')\n")
    program.chmod(0o755)
    launch(ctx.store, "home", {**os.environ, "DISPLAY": ":0", "GCAI_CONTEXT_WINDOW": str(program)})
