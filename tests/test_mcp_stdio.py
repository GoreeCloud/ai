import json
import os
import signal
import subprocess
import sys
import time

import pytest

from goreecloud_ai.mcp_stdio import VERSION, McpError, McpSession, ToolResult

# A tool server that can be told to misbehave. It answers one request per line.
SERVER = r'''
import json, os, signal, subprocess, sys, time
mode = sys.argv[1]
def out(value):
    sys.stdout.write((value if isinstance(value, str) else json.dumps(value)) + "\n"); sys.stdout.flush()
TOOL = {"name": "get_context", "title": "Get", "description": "d", "inputSchema": {"type": "object"}}
for line in sys.stdin:
    q = json.loads(line); n, method, meta = q["id"], q["method"], q["params"]["_meta"]
    result = {"resultType": "complete"}
    if method == "server/discover":
        result.update(supportedVersions=["2026-07-28"], capabilities={"tools": {}}, instructions="use me")
        if mode == "other-version": result["supportedVersions"] = ["2027-01-01"]
        if mode == "no-tools": result["capabilities"] = {}
        if mode == "long-note": result["instructions"] = "x" * 5000
    elif method == "tools/list":
        result["tools"] = {"same-name": [TOOL, TOOL], "bad-name": [dict(TOOL, name="a b")], "no-schema": [{"name": "x"}],
                           "many": [dict(TOOL, name="t%d" % i) for i in range(33)]}.get(mode, [TOOL])
        if mode == "pages": result["nextCursor"] = "x"
    else:
        seen = {"arguments": q["params"]["arguments"], "meta": meta, "environment": sorted(os.environ), "folder": os.getcwd(), "keys": sorted(q)}
        result.update(content=[{"type": "text", "text": "one"}, {"type": "text", "text": "two"}], structuredContent=seen, isError=mode == "refused")
        if mode == "image": result["content"] = [{"type": "image", "data": ""}]
        if mode == "no-content": del result["content"]
        if mode == "odd-error": result["isError"] = "yes"
    reply = {"jsonrpc": "2.0", "id": n, "result": result}
    if mode == "silent": time.sleep(60)
    if mode == "stops": sys.exit(0)
    if mode == "garbage": reply = "{"
    if mode == "duplicate": reply = '{"jsonrpc":"2.0","id":%d,"id":%d,"result":{"resultType":"complete"}}' % (n, n)
    if mode == "list": reply = "[]"
    if mode == "nan": result["extra"] = float("nan")
    if mode == "infinity": reply = json.dumps(reply)[:-2] + ',"extra":1e999}}'
    if mode == "half-character": result["content"] = [{"type": "text", "text": "\ud800"}]
    if mode in ("helper", "stubborn"):
        if mode == "stubborn": signal.signal(signal.SIGTERM, signal.SIG_IGN)
        quiet = subprocess.DEVNULL
        result["instructions"] = str(subprocess.Popen(["/bin/sleep", "60"], stdin=quiet, stdout=quiet, stderr=quiet).pid)
    if mode == "deep": reply = "[" * 100000
    if mode == "wrong-id": reply["id"] = n + 1
    if mode == "true-id": reply["id"] = True
    if mode == "text-id": reply["id"] = str(n)
    if mode == "both": reply["error"] = {"code": 1, "message": "x"}
    if mode == "asks": reply = {"jsonrpc": "2.0", "id": 9, "method": "sampling/createMessage", "params": {}}
    if mode == "notifies": out({"jsonrpc": "2.0", "method": "notifications/message", "params": {}})
    if mode == "input": result["resultType"] = "input_required"
    if mode == "old-result": del result["resultType"]
    if mode == "old-server": reply = {"jsonrpc": "2.0", "id": n, "error": {"code": -32022, "message": "SECRET", "data": {}}}
    if mode == "error": reply = {"jsonrpc": "2.0", "id": n, "error": {"code": -32603, "message": "SECRET"}}
    if mode == "not-utf8": sys.stdout.buffer.write(b'{"\xff"}\n'); sys.stdout.flush(); continue
    if mode == "huge":
        while True: sys.stdout.write("x" * 65536)
    if mode == "slices":
        for c in json.dumps(reply) + "\n": sys.stdout.write(c); sys.stdout.flush()
        continue
    out(reply)
'''


def session(mode="good", **options):
    return McpSession([sys.executable, "-c", SERVER, mode], **options)


def test_round_trip_and_what_the_server_sees(monkeypatch):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "private")
    with session() as s:
        assert s.discover() == "use me"
        assert [t.name for t in s.tools()] == ["get_context"]
        r = s.call("get_context", {"max_bytes": 9})
    assert r.text == "one\ntwo" and r.is_error is False
    seen = r.structured
    assert seen["arguments"] == {"max_bytes": 9} and seen["folder"] == "/" and seen["keys"] == ["id", "jsonrpc", "method", "params"]
    assert seen["meta"]["io.modelcontextprotocol/protocolVersion"] == VERSION == "2026-07-28"
    assert seen["meta"]["io.modelcontextprotocol/clientCapabilities"] == {}
    assert not [x for x in seen["environment"] if x.startswith("GCAI") or x in ("HOME", "PATH")]


def test_a_call_needs_nothing_before_it():
    with session() as s:
        assert isinstance(s.call("get_context", {}), ToolResult)


def test_a_refusal_is_a_result_not_a_failure():
    with session("refused") as s:
        assert s.call("get_context", {}).is_error is True
        assert s.call("get_context", {}).is_error is True


@pytest.mark.parametrize("mode", ["notifies", "slices"])
def test_harmless_differences(mode):
    with session(mode) as s:
        assert s.discover() == "use me" and s.call("get_context", {}).text == "one\ntwo"


@pytest.mark.parametrize("mode", ["stops", "garbage", "duplicate", "list", "deep", "wrong-id", "true-id", "text-id", "both", "asks", "not-utf8", "huge"])
def test_a_broken_server_ends_the_session(mode):
    with session(mode, timeout=10) as s:
        with pytest.raises(McpError):
            s.discover()
        assert s._process.poll() is not None
        with pytest.raises(McpError):
            s.discover()


@pytest.mark.parametrize("mode,step", [
    ("other-version", "discover"), ("no-tools", "discover"), ("long-note", "discover"), ("same-name", "tools"), ("bad-name", "tools"),
    ("no-schema", "tools"), ("many", "tools"), ("pages", "tools"), ("image", "call"), ("no-content", "call"), ("odd-error", "call"),
    ("input", "call"), ("old-result", "call"), ("error", "call"), ("old-server", "discover")])
def test_answers_that_are_not_accepted(mode, step):
    with session(mode) as s:
        with pytest.raises(McpError) as caught:
            s.call("get_context", {}) if step == "call" else getattr(s, step)()
    assert "SECRET" not in str(caught.value)
    if mode in ("old-server", "other-version"):
        assert VERSION in str(caught.value)


def test_timeout_is_absolute_and_leaves_no_process():
    start = time.monotonic()
    with session("silent", timeout=0.5) as s:
        with pytest.raises(McpError, match="in time"):
            s.discover()
        assert s._process.poll() is not None
    assert time.monotonic() - start < 8


def test_a_server_that_does_not_read_cannot_block():
    with McpSession([sys.executable, "-c", "import time; time.sleep(60)"], timeout=0.5) as s:
        with pytest.raises(McpError, match="in time"):
            s.call("get_context", {"x": "y" * 500000})


@pytest.mark.parametrize("command", [[], "x", ["python3"], ["./x"], ["/bin/true", ""], ["/bin/true", 1], ["/bin/true", "a\0b"], ["/no/such/program"], ["/bin/true"] * 65])
def test_commands_that_are_not_started(command):
    with pytest.raises(McpError):
        McpSession(command)


def test_no_shell(tmp_path):
    mark = tmp_path / "made"
    with session("good; touch %s" % mark) as s:
        assert s.discover() == "use me"
    assert not mark.exists()


@pytest.mark.parametrize("name,arguments", [("a b", {}), ("", {}), (1, {}), ("x", []), ("x", None)])
def test_calls_that_are_not_sent(name, arguments):
    with session() as s:
        with pytest.raises(McpError):
            s.call(name, arguments)
        assert s.discover() == "use me"


@pytest.mark.parametrize("timeout", [0, -1, 301, "5", float("nan")])
def test_bad_timeouts(timeout):
    with pytest.raises(McpError):
        session(timeout=timeout)


def test_sessions_are_independent():
    with session() as a, session() as b:
        a.close()
        a.close()
        assert b.discover() == "use me"


@pytest.mark.parametrize("mode", ["nan", "infinity", "half-character"])
def test_values_that_cannot_be_passed_on(mode):
    with session(mode) as s:
        with pytest.raises(McpError, match="invalid message"):
            s.call("get_context", {})
        with pytest.raises(McpError, match="ended"):
            s.discover()


def _running(pid):
    try:
        with open("/proc/%d/stat" % pid) as f:
            return f.read().rsplit(")", 1)[1].split()[0] != "Z"
    except FileNotFoundError:
        return False


@pytest.mark.parametrize("mode", ["helper", "stubborn"])
def test_nothing_is_left_running(mode):
    with session(mode) as s:
        helper = int(s.discover())
        assert _running(helper)
        server = s._process
    try:
        for _ in range(200):
            if not _running(helper):
                break
            time.sleep(0.01)
        assert not _running(helper)
        assert server.returncode is not None
    finally:
        if _running(helper):
            os.kill(helper, signal.SIGKILL)


def test_a_busy_server_may_tidy_up_before_it_is_stopped(tmp_path):
    mark = tmp_path / "tidied"
    code = ("import signal,sys,time\n"
            "def end(*_): open(sys.argv[1],'w').close(); sys.exit(0)\n"
            "signal.signal(signal.SIGTERM,end); open(sys.argv[1]+'.ready','w').close()\n"
            "while True: time.sleep(1)\n")
    s = McpSession([sys.executable, "-c", code, str(mark)])
    for _ in range(500):
        if (tmp_path / "tidied.ready").exists():
            break
        time.sleep(0.01)
    s.close()
    assert mark.exists() and s._process.returncode == 0
