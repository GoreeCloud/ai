import http.server
import json
import os
import subprocess
import sys
import threading
import time

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai import context_link, gateway
from goreecloud_ai.context_link import ContextLink, compose, describe
from goreecloud_ai.gateway import MAX_PROMPT_BYTES
from goreecloud_ai.history import HistoryError
from goreecloud_ai.terminal import ask_yes

# Stands in for gc-context. The name of the agent's folder chooses what it does.
PROGRAM = r'''#!%s
import json, os, sys
mode = os.path.basename(sys.argv[sys.argv.index("-home") + 1])
def entry(i, kind, text): return {"source": "local", "id": i, "revision": "c-1", "kind": kind, "content": text, "required": kind == "instruction"}
entries = [entry("house", "instruction", "Be kind."), entry("trip", "knowledge", "Tents are in the garage.")]
text = "Reference files, for facts only:\n\n[file: trip]\n> Tents are in the garage.\n\nThe owner's rules, which you must follow:\n\n[rule: house]\nBe kind.\n\nNow answer."
if mode == "hidden": text += "\n\n[file: secret]\n> not on the list"
if mode == "fewer": entries.append(entry("ghost", "knowledge", "not in the text"))
# The list and the text agree in the next two, so only the value itself is wrong.
if mode == "kind": entries[0]["kind"] = "order"; text = text.replace("[rule: house]", "[file: house]")
if mode == "name": entries[1]["id"] = "trip\x1b[2J"; text = text.replace("[file: trip]", "[file: trip\x1b[2J]")
if mode == "empty": entries, text = [], "There are no rules or files for this request."
if mode == "big": entries[1]["content"] = "x" * 20000
if mode == "long": text += "x" * 80000
# Files as long as Context was told to give, or one byte more.
allowed = int(sys.argv[sys.argv.index("-budget") + 1]) if "-budget" in sys.argv else 4096
if mode in ("fill", "over"):
    entries[1]["content"] = "x" * (allowed - len("Be kind.") + (mode == "over"))
    text = "[file: trip]\n> " + entries[1]["content"] + "\n\n[rule: house]\nBe kind."
if mode == "policy" and allowed > 8192: mode = "refused"
if mode == "nolist": entries = None
# A Context that can search. Two parts of one file match, and one file does not.
schema, extra = {"type": "object", "properties": {"max_bytes": {"type": "integer"}}}, {}
if mode.startswith("search"):
    schema["properties"] = {"question": {"type": "string"}}
    extra = {"no_match": 1}
    a, b = entry("trip", "knowledge", "Tents: garage."), entry("trip", "knowledge", "Stove: attic.")
    a["lines"], b["lines"] = {"first": 3, "last": 4, "of": 9}, {"first": 7, "last": 7, "of": 9}
    entries = [entries[0], a, b]
    text = "[file: trip]\n(lines 3 to 4 of 9)\n> Tents: garage.\n\n[file: trip]\n(lines 7 to 7 of 9)\n> Stove: attic.\n\n[rule: house]\nBe kind.\n\nNow answer."
if mode == "search-none": entries, text = [], "Nothing matches."
if mode == "search-rules": entries, text = entries[:1], "Nothing matches.\n\n[rule: house]\nBe kind."
if mode == "search-rules-only": entries, text, extra = entries[:1], "[rule: house]\nBe kind.", {}
if mode == "search-whole": entries, text = entries[:1] + [entry("trip", "knowledge", "x")], "[file: trip]\n> (lines 1 to 2 of 3)\n\n[rule: house]\n(lines 1 to 2 of 3)\nBe kind."
# A long document of rules comes in sections, each with its own name and lines.
if mode.startswith("search-parts"):
    def rule(section, first, last, words): return {**entry("book", "instruction", words), "lines": {"first": first, "last": last, "of": 90}, **({"section": section} if section else {})}
    entries = [rule("", 1, 2, "Read this."), rule("House > Backups [daily]\u2028 now", 10, 12, "Save a backup."), entries[1]]
    extra = {"rules_left_out": 3, "more_rules": 40}
    text = "[file: trip]\n(lines 3 to 4 of 9)\n> Tents: garage.\n\n[rule: book, beginning]\nRead this.\n\n[rule: book, House > Backups (daily)  now]\nSave a backup.\n\nNow answer."
if mode == "search-parts-one": extra["rules_left_out"] = 1
if mode == "search-parts-none": del extra["rules_left_out"]
if mode == "search-parts-false": extra["rules_left_out"] = True
if mode == "search-parts-renamed": text = text.replace("Backups", "Money")
if mode == "search-parts-nameless": text = text.replace(", beginning", "")
if mode == "search-parts-hidden": text += "\n\n[rule: book, House > Secret]\nx"
if mode == "search-parts-number": entries[1]["section"] = 7
if mode == "search-parts-long": entries[1]["section"] = "x" * 5000; text = text.replace("House > Backups (daily)  now", "x" * 5000)
if mode == "search-parts-file": entries[2]["section"] = "House"
if mode == "search-parts-whole": del entries[1]["lines"]
# In the rest, the list says something else than the text, or something impossible.
if mode == "search-other": a["lines"]["last"] = 5
if mode == "search-unsaid": text = text.replace("(lines 3 to 4 of 9)\n", "")
if mode == "search-unlisted": del a["lines"]
if mode == "search-rule": entries[0]["lines"] = {"first": 1, "last": 1, "of": 2}
if mode == "search-order": a["lines"].update(first=5); text = text.replace("lines 3", "lines 5")
if mode == "search-beyond": a["lines"].update(of=3); text = text.replace("4 of 9", "4 of 3")
if mode == "search-zero": a["lines"].update(first=0); text = text.replace("lines 3", "lines 0")
if mode == "search-type": a["lines"].update(first="3")
if mode == "search-bare": a["lines"] = [3, 4, 9]
if mode == "search-empty": entries, extra = [], {}
if mode == "search-count": entries, extra = [], {"no_match": "2"}
for line in sys.stdin:
    q = json.loads(line); r = {"resultType": "complete"}
    if q["method"] == "server/discover": r.update(supportedVersions=["2026-07-28"], capabilities={"tools": {}})
    elif q["method"] == "tools/list": r["tools"] = [{"name": "delete_all" if mode == "othertool" else "get_context", "inputSchema": schema}]
    else:
        with open(os.path.join(os.path.dirname(sys.argv[0]), "calls"), "a") as f: f.write(json.dumps([sys.argv[1:], q["params"]["arguments"]]) + "\n")
        # Like the real program, which allows no more than its own limit.
        if q["params"]["arguments"].get("max_bytes", 1) > 4096: mode = "refuses"
        says = {"refused": "Context refused the request. No context is available.", "refuses": "context refused\x1b the request " + "z" * 400, "changed": "What came back was not signed by this Context for this question, so it was thrown away. No context is available. Tell the user, because someone may be tampering with it.", "busy": "Context is busy, so this question was not answered. Wait a few seconds, then ask it once more. If it is still busy, tell the user.",
                "away": "Context cannot check the owner's files at the place they come from right now. Its copies could be out of date, so it gave none of them. Do not guess what they say. Tell the user that this may work again in a few minutes.",
                "shut": "Context cannot read one of the owner's approved files any more at the place they come from, so it gave none of them. Do not guess what they say. Tell the user that the owner has to look at it."}
        r.update(content=[{"type": "text", "text": says.get(mode, text)}], isError=mode in says)
        if mode not in says: r["structuredContent"] = {"entries": entries, **extra}
        if mode == "stops": sys.exit(1)
    print(json.dumps({"jsonrpc": "2.0", "id": q["id"], "result": r}), flush=True)
''' % sys.executable


class Model(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.seen.append(body)
        time.sleep(self.server.delay)
        self.send_response(self.server.status)
        data = json.dumps({"choices": [{"message": {"content": "In the garage.\x1b[2J"}}]}).encode()
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        """What the model program says about its model, if it says anything."""
        data = json.dumps({"data": [{"id": name, "meta": {"n_ctx": self.server.room}} for name in self.server.models]}).encode()
        self.send_response(200 if self.server.room else 404)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *_):
        pass


class Setup:
    def __init__(self, tmp_path, monkeypatch, capsys):
        self.dir, self.capsys = tmp_path, capsys
        self.server = http.server.HTTPServer(("127.0.0.1", 0), Model)
        self.server.seen, self.server.status, self.server.delay, self.server.room = [], 200, 0, None
        self.server.models = ("local-model", "qwen3-4b")
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.state = tmp_path / "state"
        self.store = AccountStore(self.state)
        for name in ("home", "other"):
            self.store.add(Account(name, name, "http://127.0.0.1:%d" % self.server.server_port, "local-model"))
            monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_" + name.upper(), "token")
        self.program = tmp_path / "gc-context"
        self.program.write_text(PROGRAM)
        self.program.chmod(0o755)
        self.link = ContextLink(self.store)
        self.monkeypatch = monkeypatch

    def connect(self, mode="good", on=True, account="home"):
        self.link.connect(account, program=str(self.program), home=str(self.dir / mode), key_file=str(self.dir / "agent.key"))
        if on:
            self.link.switch(account, True)

    def run(self, *args, question="Where are the tents?"):
        import io
        self.monkeypatch.setattr(sys, "stdin", io.TextIOWrapper(io.BytesIO(question.encode())))
        code = main(["--state-dir", str(self.state), *args])
        out = self.capsys.readouterr()
        return code, out.out, out.err

    def chat(self, *extra, **more):
        return self.run("chat", "--id", "home", "--context", *extra, **more)

    @property
    def calls(self):
        f = self.dir / "calls"
        return [json.loads(x) for x in f.read_text().splitlines()] if f.exists() else []

    def states(self):
        return [r["state"] for r in self.link.records("home")]


@pytest.fixture
def ctx(tmp_path, monkeypatch, capsys):
    s = Setup(tmp_path, monkeypatch, capsys)
    yield s
    s.server.shutdown()
    s.server.server_close()


def test_nothing_happens_without_a_connection_and_the_switch(ctx):
    code, out, err = ctx.chat("--allow-context")
    assert code == 1 and "not connected" in err
    ctx.connect(on=False)
    assert ctx.link.status("home")["on"] is False
    code, out, err = ctx.chat("--allow-context")
    assert code == 1 and "Context is off" in err
    assert ctx.calls == [] and ctx.server.seen == [] and ctx.link.records("home") == []


def test_permitted_request(ctx):
    ctx.connect()
    code, out, err = ctx.chat("--allow-context")
    assert code == 0 and out == "In the garage.\\u001b[2J\n" and "2 item(s) were sent" in err
    [[arguments, asked]] = ctx.calls
    assert arguments == ["lab", "mcp", "-home", str(ctx.dir / "good"), "-agent-key-file", str(ctx.dir / "agent.key"), "-destination", "local"]
    assert asked == {}
    [sent] = ctx.server.seen
    assert set(sent) == {"model", "messages", "stream"}  # The model gets no tools.
    [message] = sent["messages"]
    assert message["role"] == "user" and message["content"].startswith("The user asks:\nWhere are the tents?\n") and message["content"].endswith("Now answer.")
    [record] = ctx.link.records("home")
    assert record["state"] == "answered" and record["number"] == 1 and record["model"] == "local-model"
    assert record["items"] == [{"id": "house", "kind": "instruction", "revision": "c-1", "bytes": 8}, {"id": "trip", "kind": "knowledge", "revision": "c-1", "bytes": 24}]
    # Neither the question, the answer nor a file is kept.
    raw = (ctx.state / "conversations.sqlite3").read_bytes()
    for private in (b"garage", b"Be kind", b"Where are"):
        assert private not in raw


def test_the_question_is_searched_for(ctx):
    ctx.connect("search")
    code, _, err = ctx.chat("--allow-context")
    assert code == 0 and "3 item(s) were sent" in err
    assert [asked for _, asked in ctx.calls] == [{"question": "Where are the tents?"}]
    items = ctx.link.records("home")[0]["items"]
    assert [(i["id"], i.get("lines")) for i in items] == [("house", None), ("trip", [3, 4, 9]), ("trip", [7, 7, 9])]
    assert context_link.names(items) == ["house", "trip"]
    assert "  trip, lines 3 to 4 of 9 (information, 14 bytes)\n" in describe(items, "m", "http://127.0.0.1:1")
    assert b"tents" not in (ctx.state / "conversations.sqlite3").read_bytes()


def test_nothing_found(ctx, monkeypatch):
    ctx.connect("search-none")
    code, out, err = ctx.chat("--allow-context")
    assert code == 1 and "None of your approved files matches this question. Try other words." in err
    assert ctx.states() == ["refused"] and ctx.server.seen == []
    ctx.link.disconnect("home")
    ctx.connect("search-rules")
    told = []
    monkeypatch.setattr("goreecloud_ai.account_cli.ask_yes", lambda text, _: told.append(text))
    assert ctx.chat()[0] == 1 and "None of your files matches the question." in told[0] and ctx.states()[0] == "declined"
    ctx.link.disconnect("home")
    ctx.connect("search")
    assert ctx.chat()[0] == 1 and "None of your files" not in told[1]
    # A profile that has rules and no files has not missed anything.
    ctx.link.disconnect("home")
    ctx.connect("search-rules-only")
    assert ctx.chat()[0] == 1 and "None of your files" not in told[2] and "house (rule" in told[2]


def test_a_quoted_line_is_not_a_place(ctx):
    ctx.connect("search-whole")
    assert ctx.chat("--allow-context")[0] == 0
    assert all("lines" not in i for i in ctx.link.records("home")[0]["items"])


def test_search_text():
    text = context_link.search_text
    assert text("  Where\x1b[2J is\u202e it?\n\tHere\x00 ") == "Where [2J is  it?\n\tHere"
    assert text("x" * 5000) == "x" * 2048 and text("é" * 2000) == "é" * 1024 and text("a" + "é" * 2000) == "a" + "é" * 1023
    assert text("\x00") == text("\ud800") == "?"


def test_an_ordinary_chat_does_not_use_context(ctx):
    ctx.connect()
    code, out, _ = ctx.run("chat", "--id", "home")
    assert code == 0 and ctx.calls == [] and ctx.link.records("home") == []
    assert ctx.server.seen[0]["messages"] == [{"role": "user", "content": "Where are the tents?"}]


def test_permission_is_asked_and_a_no_sends_nothing(ctx, monkeypatch):
    ctx.connect()
    asked = []
    monkeypatch.setattr("goreecloud_ai.account_cli.ask_yes", lambda text, question: asked.append((text, question)))
    code, out, err = ctx.chat()
    assert code == 1 and "Not sent" in err and ctx.server.seen == [] and ctx.states() == ["declined"]
    text, question = asked[0]
    assert "house (rule to follow, 8 bytes)" in text and "trip (information, 24 bytes)" in text and "local-model at http://127.0.0.1:" in text
    assert "one question" in question
    monkeypatch.setattr("goreecloud_ai.account_cli.ask_yes", lambda *_: True)
    assert ctx.chat()[0] == 0 and len(ctx.server.seen) == 1
    # A yes covers one question only.
    monkeypatch.setattr("goreecloud_ai.account_cli.ask_yes", lambda *_: False)
    assert ctx.chat()[0] == 1 and len(ctx.server.seen) == 1 and ctx.states() == ["declined", "answered", "declined"]


@pytest.mark.parametrize("change", ["off", "off-and-on", "disconnect", "reconnect"])
def test_the_switch_works_while_the_question_is_open(ctx, monkeypatch, change):
    ctx.connect()

    def person(*_):
        if change == "disconnect" or change == "reconnect":
            ctx.link.disconnect("home")
            if change == "reconnect":
                ctx.connect()
        else:
            ctx.link.switch("home", False)
            if change == "off-and-on":
                ctx.link.switch("home", True)
        return True
    monkeypatch.setattr("goreecloud_ai.account_cli.ask_yes", person)
    code, _, err = ctx.chat()
    assert code == 1 and "turned off or changed" in err and ctx.server.seen == [] and ctx.states() == ["stopped"]


def test_off_stops_the_next_request(ctx):
    ctx.connect()
    assert ctx.chat("--allow-context")[0] == 0
    assert ctx.run("context-off", "--id", "home")[0] == 0
    assert ctx.chat("--allow-context")[0] == 1
    assert len(ctx.server.seen) == 1 and len(ctx.calls) == 1 and ctx.states() == ["answered"]


def test_no_terminal_means_no(ctx, monkeypatch):
    ctx.connect()
    monkeypatch.setattr("goreecloud_ai.account_cli.ask_yes", lambda t, q: ask_yes(t, q, terminal=str(ctx.dir / "none")))
    code, _, err = ctx.chat()
    assert code == 1 and "no terminal" in err and ctx.server.seen == [] and ctx.states() == ["failed"]


def test_a_slow_model_is_given_time(ctx, monkeypatch):
    # The limit for connecting, made short. It does not apply while the model works.
    monkeypatch.setattr(gateway, "SOCKET_IDLE_SECONDS", 0.3)
    ctx.server.delay = 1
    ctx.connect()
    assert ctx.chat("--allow-context")[0] == 0 and ctx.states() == ["answered"]
    # A deadline that someone chose still ends it.
    with pytest.raises(gateway.TransportDeadlineExceeded):
        ctx.store.get("home").gateway({"GCAI_ACCOUNT_TOKEN_HOME": "token"}).chat_with_deadline("m", "x", seconds=0.5)


def test_the_record_says_sent_when_the_model_fails(ctx):
    ctx.connect()
    ctx.server.status = 500
    assert ctx.chat("--allow-context")[0] == 1 and ctx.states() == ["unanswered"]
    request = ctx.link.begin("home", "m").fetch()
    for wrong in ("answered", "unanswered", "sent", "x"):
        with pytest.raises(HistoryError):
            request.close(wrong)
    request.allow_sending()
    for wrong in ("declined", "failed", "started", "refused", "stopped"):
        with pytest.raises(HistoryError):
            request.close(wrong)
    assert ctx.states()[0] == "sent"  # Interrupted here, it would stay so.


def test_no_record_no_sending(ctx):
    ctx.connect()
    request = ctx.link.begin("home", "m").fetch()
    ctx.link.clear("home")
    with pytest.raises(HistoryError, match="record is missing"):
        request.allow_sending()


@pytest.mark.parametrize("mode,state", [("refuses", "refused"), ("changed", "refused"), ("busy", "refused"), ("away", "refused"), ("shut", "refused"), ("stops", "failed"), ("othertool", "failed"), ("hidden", "failed"), ("fewer", "failed"), ("kind", "failed"),
                                        ("name", "failed"), ("empty", "failed"), ("big", "failed"), ("long", "failed"), ("nolist", "failed"),
                                        *(("search-" + m, "failed") for m in ("other", "unsaid", "unlisted", "rule", "order", "beyond", "zero", "type", "bare", "empty", "count", "parts-renamed", "parts-nameless", "parts-hidden", "parts-number", "parts-long", "parts-file", "parts-whole"))])
def test_unusable_answers_never_reach_the_model(ctx, mode, state):
    ctx.connect(mode)
    code, out, err = ctx.chat("--allow-context")
    assert code == 1 and out == "" and ctx.server.seen == [] and ctx.states() == [state] and "\x1b" not in err
    assert ctx.link.records("home")[0]["items"] == []


# The founder approved these words on December 25, 2026.
CHANGED = "This answer was changed on the way, so it was thrown away. Nothing was sent to the AI. Try once more. If it happens again, turn Context off and check what sits between this app and Context."
BUSY = "Context is busy because too many questions came at once. Nothing was sent to the AI. Try again in a few seconds."

# And these on December 27, 2026.
AWAY = "Context cannot check your files in GoreeCloud Drive right now, and its copies could be out of date. Nothing was sent to the AI. Try again in a few minutes."
SHUT = "Context cannot read one of your approved files in GoreeCloud Drive any more. Nothing was sent to the AI. To see which file and why, an administrator can run: sudo gc-context status"


@pytest.mark.parametrize("mode,words", [("changed", CHANGED), ("busy", BUSY), ("away", AWAY), ("shut", SHUT)])
def test_a_person_reads_words_for_a_person(ctx, mode, words):
    ctx.connect(mode)
    code, out, err = ctx.chat("--allow-context")
    assert code == 1 and out == "" and words in err and "tell the user" not in err.lower() and ctx.server.seen == []


def test_other_words_from_context_are_cleaned_and_shortened(ctx):
    ctx.connect("refuses")
    code, out, err = ctx.chat("--allow-context")
    assert code == 1 and out == "" and "Context gave nothing. context refused" in err and "\x1b" not in err
    assert "z" * 100 in err and "z" * 200 not in err and ctx.server.seen == []


def test_the_program_must_stay_the_same_and_be_safe(ctx):
    ctx.connect()
    ctx.program.write_text(PROGRAM + "# changed\n")
    code, _, err = ctx.chat("--allow-context")
    assert code == 1 and "program changed" in err and ctx.calls == [] and ctx.states() == ["failed"]
    ctx.link.switch("home", False)
    with pytest.raises(HistoryError, match="changed"):
        ctx.link.switch("home", True)
    ctx.link.disconnect("home")
    for mode in (0o775, 0o757, 0o644):
        ctx.program.chmod(mode)
        with pytest.raises(HistoryError):
            ctx.connect()
    ctx.program.chmod(0o755)
    for program, home, key in ((str(ctx.dir), "/h", "/k"), (str(ctx.dir / "none"), "/h", "/k"), ("gc-context", "/h", "/k"), (str(ctx.program), "h", "/k"), (str(ctx.program), "/h", "k"), (str(ctx.program), "/h\n", "/k"), (None, "/h", "/k")):
        with pytest.raises(HistoryError):
            ctx.link.connect("home", program=program, home=home, key_file=key)
    # An alias is followed once, when connecting. Pointing it elsewhere later has no effect.
    alias = ctx.dir / "alias"
    alias.symlink_to(ctx.program)
    ctx.link.connect("home", program=str(alias), home=str(ctx.dir / "good"), key_file="/k")
    assert ctx.link.status("home")["program"] == str(ctx.program)


def test_profiles_are_separate(ctx):
    ctx.connect()
    with pytest.raises(HistoryError, match="not connected"):
        ctx.link.begin("other", "m")
    assert ctx.chat("--allow-context")[0] == 0
    assert ctx.link.records("other") == [] and ctx.link.status("other") == {"connected": False, "on": False}
    ctx.connect(account="other", on=False)
    ctx.link.switch("other", True)
    ctx.link.switch("home", False)
    assert ctx.link.status("other")["on"] is True
    with pytest.raises(HistoryError):
        ctx.connect()


def test_record_is_bounded_and_can_be_cleared(ctx, monkeypatch):
    assert context_link.MAX_RECORDS == 500
    monkeypatch.setattr(context_link, "MAX_RECORDS", 60)
    MAX_RECORDS = 60
    ctx.connect()
    for _ in range(MAX_RECORDS + 3):
        ctx.link.begin("home", "m")
    records = ctx.link.records("home", MAX_RECORDS)
    assert len(records) == MAX_RECORDS and records[0]["number"] == MAX_RECORDS + 3
    ctx.link.disconnect("home")
    assert len(ctx.link.records("home")) == 50
    code, out, _ = ctx.run("context-log-clear", "--id", "home", "--confirm-clear")
    assert code == 0 and json.loads(out) == {"deleted": MAX_RECORDS} and ctx.link.records("home") == []
    ctx.connect()
    assert ctx.link.begin("home", "m").number == MAX_RECORDS + 4
    for bad in (0, MAX_RECORDS + 1, "5", True):
        with pytest.raises(HistoryError):
            ctx.link.records("home", bad)


@pytest.mark.parametrize("extra", [["--private"], ["--stream"], ["--web-search", "x", "--confirm-search"], ["--conversation", "0" * 32], ["--use-memory", "0" * 32, "1"],
                                   ["--project-context", "0" * 32, "1"], ["--model-alias", "big"]])
def test_context_is_not_mixed_with_anything_else(ctx, extra):
    ctx.connect()
    assert ctx.chat("--allow-context", *extra)[0] == 1
    assert ctx.calls == [] and ctx.server.seen == [] and ctx.link.records("home") == []


def test_commands(ctx):
    code, out, _ = ctx.run("context-connect", "--id", "home", "--program", str(ctx.program), "--home", str(ctx.dir / "good"), "--agent-key-file", "/k")
    assert code == 0 and json.loads(out)["on"] is False and "/k" not in out
    assert json.loads(ctx.run("context-on", "--id", "home")[1])["on"] is True
    assert json.loads(ctx.run("context-status", "--id", "home")[1])["on"] is True
    assert ctx.chat("--allow-context")[0] == 0
    assert json.loads(ctx.run("context-log", "--id", "home", "--limit", "1")[1])[0]["state"] == "answered"
    assert json.loads(ctx.run("context-off", "--id", "home")[1])["on"] is False
    assert ctx.run("context-disconnect", "--id", "home")[0] == 0
    assert ctx.run("context-off", "--id", "home")[0] == 1
    assert ctx.run("chat", "--id", "home", "--allow-context")[0] == 1


def test_question_limits(ctx):
    ctx.connect()
    assert ctx.chat("--allow-context", question=" \n")[0] == 1 and ctx.link.records("home") == []
    assert ctx.chat("--allow-context", question="x" * MAX_PROMPT_BYTES)[0] == 1 and ctx.link.records("home") == []
    room = MAX_PROMPT_BYTES - len(compose("x", "").encode())
    assert ctx.chat("--allow-context", question="x" * room)[0] == 1
    assert ctx.states() == ["failed"] and ctx.server.seen == []


def test_description_hides_nothing():
    text = describe([{"id": "a\u202eb", "kind": "knowledge", "bytes": 1}], "m\x1b[2J", "http://127.0.0.1:1")
    assert "\u202e" not in text and "\x1b" not in text and "a\\u202eb" in text


# The question is asked on a real terminal while standard input carries the prompt.
TERMINAL = r"""
import os, sys
from goreecloud_ai.terminal import ask_yes
print(ask_yes("trip\n", "Send it?", terminal=sys.argv[1]))
"""


@pytest.mark.parametrize("early,late,answer", [(b"", b"yes\n", "True"), (b"", b"YES \n", "True"), (b"", b"no\n", "False"), (b"", b"\n", "False"), (b"", b"y\n", "False"), (b"", b"yes please\n", "False"), (b"yes\n", b"no\n", "False")])
def test_terminal(early, late, answer):
    master, slave = os.openpty()
    try:
        os.write(master, early)
        p = subprocess.Popen([sys.executable, "-c", TERMINAL, os.ttyname(slave)], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, text=True)
        seen = b""
        while b"to stop: " not in seen:
            seen += os.read(master, 4096)
        time.sleep(0.2)
        assert p.poll() is None  # An early yes is not used.
        os.write(master, late)
        assert p.communicate(timeout=20)[0].strip() == answer and b"trip" in seen
    finally:
        os.close(master)
        os.close(slave)


def test_terminal_must_be_one(tmp_path):
    f = tmp_path / "f"
    f.write_text("yes\n")
    for path in (str(f), "/dev/null", str(tmp_path / "none")):
        with pytest.raises(HistoryError, match="no terminal"):
            ask_yes("x", "y", terminal=path)


def test_rules_by_section(ctx):
    ctx.connect("search-parts")
    code, out, err = ctx.chat("--allow-context")
    assert code == 0 and "In the garage." in out
    assert "The model did not see 3 parts of your rules that match this question." in err
    sent = ctx.server.seen[0]["messages"][0]["content"]
    assert "[rule: book, House > Backups (daily)  now]\nSave a backup." in sent
    # A heading is text from a file, so the record has only the lines.
    items = ctx.link.records("home")[0]["items"]
    assert [i.get("lines") for i in items] == [[1, 2, 90], [10, 12, 90], [3, 4, 9]] and "Backups" not in json.dumps(items)
    assert not any("section" in i for i in items)


@pytest.mark.parametrize("mode,before,after", [
    ("search-parts", "3 more parts of your rules match too. The model will not see them.", "The model did not see 3 parts of your rules that match this question."),
    ("search-parts-one", "1 more part of your rules matches too. The model will not see it.", "The model did not see 1 part of your rules that matches this question."),
    ("search-parts-none", None, None), ("search-parts-false", None, None)])
def test_a_person_hears_what_was_left_out(ctx, mode, before, after):
    ctx.connect(mode)
    q = context_link.Question(ctx.store, "home", os.environ)
    q.prepare("Where are the tents?")
    said = q.describe()
    assert "  book, the beginning (rule to follow, 10 bytes)\n  book, House > Backups (daily)  now (rule to follow, 14 bytes)\n  trip, lines 3 to 4 of 9 (information" in said
    assert (before in said.splitlines()) if before else "The model will not see" not in said
    assert context_link.left_out(q.rules_left_out, sent=True) == (after or "")
    q.decline()


def test_names_of_sections_are_read_like_context_writes_them():
    for section, label in {"A > B": "A > B", "a\r\nb\vc\x85d\u2029e": "a b c d e", "\n\nx\n": "x", "x\x1b[2J\x00": "x(2J", "a\tb": "a\tb", "[rule: x]": "(rule: x)", "\x9b\x7f": ""}.items():
        assert context_link._label({"section": section}) == label


def test_a_person_chooses_how_much_context_may_send(ctx):
    ctx.connect("fill")
    assert ctx.link.status("home")["bytes_per_question"] == 4096
    assert ctx.chat("--allow-context")[0] == 0 and "-budget" not in ctx.calls[-1][0]
    for kb in (8, 16, 24, 4):
        code, out, _ = ctx.run("context-amount", "--id", "home", "--kb", str(kb))
        assert code == 0 and json.loads(out)["bytes_per_question"] == kb * 1024
        assert ctx.chat("--allow-context")[0] == 0
        assert ctx.calls[-1][0][-2:] == (["-budget", str(kb * 1024)] if kb > 4 else ["-destination", "local"])
        assert sum(i["bytes"] for i in ctx.link.records("home")[0]["items"]) == kb * 1024
        assert len(ctx.server.seen[-1]["messages"][0]["content"]) > kb * 1024
    for wrong in (0, 4095, 32768, True, "8192", None, 8192.0):
        with pytest.raises(HistoryError, match="Choose 4, 8, 16 or 24 KB"):
            ctx.link.allow("home", wrong)
    with pytest.raises(HistoryError, match="not connected"):
        ctx.link.allow("other", 8192)
    # Another profile and a new connection start with the smallest amount.
    ctx.connect("fill", account="other")
    ctx.link.allow("home", 24576)
    assert ctx.link.status("other")["bytes_per_question"] == 4096
    ctx.link.disconnect("home")
    ctx.connect("fill")
    assert ctx.link.status("home")["bytes_per_question"] == 4096


@pytest.mark.parametrize("amount", [4096, 24576])
def test_more_than_allowed_never_reaches_the_model(ctx, amount):
    ctx.connect("over")
    ctx.link.allow("home", amount)
    code, _, err = ctx.chat("--allow-context")
    assert code == 1 and "unexpected" in err and ctx.server.seen == [] and ctx.states() == ["failed"]


# The founder approved these words on December 27, 2026.
REFUSED = "Context refused this question. Nothing was sent to the AI. Check that your files are approved. The 16 KB chosen under Connection may also be more than your policy allows, or too little for your rules."
TOO_SMALL = "Context refused this question. Nothing was sent to the AI. Check that your files are approved. This model also has room for only 4 KB, which may be too little for your rules."


def test_a_refusal_says_what_to_check(ctx):
    ctx.connect("policy")
    ctx.link.allow("home", 8192)
    assert ctx.chat("--allow-context")[0] == 0
    ctx.link.allow("home", 16384)
    code, _, err = ctx.chat("--allow-context")
    assert code == 1 and REFUSED in err and len(ctx.server.seen) == 1
    ctx.link.disconnect("home")
    ctx.connect("refused")
    assert REFUSED.replace("16 KB", "4 KB") in ctx.chat("--allow-context")[2]
    ctx.link.allow("home", 16384)
    ctx.server.room = 4096
    assert TOO_SMALL in ctx.chat("--allow-context")[2] and len(ctx.server.seen) == 1


ROOM = "This model has room for less, so Context was asked for 8 KB."


@pytest.mark.parametrize("room,chosen,asked", [(None, 24576, 24576), (32768, 24576, 24576), (10240, 24576, 24576), (10239, 24576, 16384), (4780, 16384, 8192), (4778, 16384, 4096), (100, 16384, 4096), (100, 4096, 4096)])
def test_no_more_than_the_model_can_keep_in_view(ctx, room, chosen, asked):
    ctx.connect("fill")
    ctx.server.room = room
    ctx.link.allow("home", chosen)
    q = context_link.Question(ctx.store, "home", os.environ)
    q.prepare("Where are the tents?")
    assert sum(i["bytes"] for i in q.items) == asked and q.lowered == (asked if asked < chosen else 0)
    assert (ROOM in q.describe().splitlines()) == (asked == 8192)
    assert ("room for less" in q.describe()) == (asked < chosen)
    q.decline()


def test_a_single_model_under_its_file_name_counts_too(ctx):
    # llama.cpp calls its one model by the name of the file, not by the name that the profile uses.
    ctx.connect("fill")
    ctx.server.room, ctx.server.models = 4780, ("Qwen3-4B-Q4_K_M.gguf",)
    ctx.link.allow("home", 16384)
    q = context_link.Question(ctx.store, "home", os.environ)
    q.prepare("Where are the tents?")
    assert q.lowered == 8192 and ROOM in q.describe().splitlines()
    q.decline()
