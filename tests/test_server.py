import contextlib
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import signal
import socket
import ssl
import subprocess
import sys
import threading
import time

import pytest

from goreecloud_ai import server as server_module
from goreecloud_ai.gateway import GatewayError
from goreecloud_ai.server import MAX_BODY, Refused, Server, main, read_question, tls_context
from goreecloud_ai.server_access import DAY, AccessError, AppAccess

SECRET = "a private question about tomorrow"
ENGINE_TOKEN = "engine-fixture-token"


class Engine(BaseHTTPRequestHandler):
    """A stand-in for the model program. Its script decides what each answer looks like."""

    def log_message(self, *args):
        pass

    def do_GET(self):
        self.server.seen.append((self.path, self.headers["Authorization"], None))
        body = json.dumps(self.server.about if self.server.status == 200 else self.server.refusal).encode()
        self.send_response(self.server.status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.seen.append((self.path, self.headers["Authorization"], body))
        if self.server.status != 200:
            self.send_response(self.server.status)
            self.end_headers()
            self.wfile.write(json.dumps(self.server.refusal).encode())
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        try:
            for step in self.server.script:
                if isinstance(step, threading.Event):
                    # Waits like a model that is thinking, and notices when it is told to stop.
                    while not step.wait(0.02):
                        self.wfile.write(b": thinking\n")
                    continue
                delta, reason = (({}, step[1]) if isinstance(step, tuple) else
                                 (step if isinstance(step, dict) else {"content": step}, None))
                counts = self.server.counts if reason else {}
                self.wfile.write(b"data: " + json.dumps(
                    {"choices": [{"index": 0, "delta": delta, "finish_reason": reason}]} | counts).encode() + b"\n\n")
            self.wfile.write(b"data: [DONE]\n\n")
        except OSError:
            self.server.stopped.set()


@contextlib.contextmanager
def running(server):
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02})
    thread.start()
    try:
        yield server
    finally:
        server.shutdown()
        thread.join()
        server.server_close()


@pytest.fixture
def engine():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Engine)
    server.daemon_threads = True
    server.seen, server.status, server.stopped = [], 200, threading.Event()
    server.about, server.counts, server.refusal = {"data": []}, {}, {"error": {"message": SECRET}}
    server.script = ["Hel", "lo", ("end", "stop")]
    with running(server):
        yield server


@pytest.fixture
def access(tmp_path):
    return AppAccess(tmp_path / "state")


@pytest.fixture
def make(engine, access):
    with contextlib.ExitStack() as stack:
        def start(**changes):
            settings = dict(access=access, engine=f"http://127.0.0.1:{engine.server_port}", engine_token=ENGINE_TOKEN,
                            models=["small", "large"]) | changes
            return stack.enter_context(running(Server(("127.0.0.1", 0), **settings)))
        yield start


def ask(server, method="GET", path="/v1/key", token=None, body=None, headers=None, tls=None):
    connection = (http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=10) if tls is None else
                  http.client.HTTPSConnection("localhost", server.server_port, timeout=10, context=tls))
    with contextlib.closing(connection):
        sent = {} if token is None else {"Authorization": f"Bearer {token}"}
        if body is not None:
            sent["Content-Type"] = "application/json"
            body = body if isinstance(body, bytes) else json.dumps(body).encode()
        connection.request(method, path, body=body, headers=sent | (headers or {}))
        answer = connection.getresponse()
        return answer.status, answer.read(), answer.headers


def question(text=SECRET, **more):
    return {"messages": [{"role": "user", "content": text}]} | more


def chat(server, token, body=None, **more):
    return ask(server, "POST", "/v1/chat/completions", token, question() if body is None else body, **more)


# Access

def test_a_token_is_shown_once_and_only_its_digest_is_kept(access):
    token = access.add("Phone")
    assert token.startswith("gcai_") and len(token) > 45 and access.add("Tablet") != token
    assert access.find(token).name == "Phone"
    for file in access._folder.root.iterdir():
        assert token.encode() not in file.read_bytes()
        assert file.stat().st_mode & 0o777 == 0o600
    assert access._folder.root.stat().st_mode & 0o777 == 0o700


def test_removed_expired_and_unknown_tokens_open_nothing(tmp_path):
    now = [1_000_000_000]
    access = AppAccess(tmp_path / "state", now=lambda: now[0])
    kept, removed, short = access.add("Kept"), access.add("Removed"), access.add("Short", days=1)
    access.remove("Removed")
    assert access.find(removed) is None
    for wrong in ("", "gcai_", kept[:-1], kept + "x", kept.upper(), "gcai_" + "é" * 43, "\udcff", None, "gcai_" + "x" * 5000):
        assert access.find(wrong) is None
    now[0] += DAY - 1
    assert access.find(short)
    now[0] += 1
    assert access.find(short) is None and access.find(kept)


def test_only_the_day_of_last_use_is_kept(tmp_path):
    access = AppAccess(tmp_path / "state", now=lambda: 20_000 * DAY + 12_345)
    token = access.add("Phone")
    assert access.list()[0].last_used is None
    access.find(token)
    assert access.list()[0].last_used == 20_000 * DAY


def test_app_names_days_and_the_number_of_apps_are_checked(access, monkeypatch):
    for name in ("", " x", "x" * 61, "a\nb", "\x1b[31m", None):
        with pytest.raises(AccessError):
            access.add(name)
    for days in (0, -1, 3651, True, 1.5):
        with pytest.raises(AccessError):
            access.add("Phone", days=days)
    access.add("Phone")
    with pytest.raises(AccessError, match="already"):
        access.add("Phone")
    with pytest.raises(AccessError, match="No app"):
        access.remove("Tablet")
    monkeypatch.setattr("goreecloud_ai.server_access.MAX_APPS", 1)
    with pytest.raises(AccessError, match="Remove one"):
        access.add("Tablet")


def test_a_list_that_others_could_read_or_replace_is_refused(access):
    token = access.add("Phone")
    file = access._folder.root / "server-access.sqlite3"
    file.chmod(0o644)
    with pytest.raises(AccessError):
        access.find(token)
    file.chmod(0o600)
    file.rename(file.with_name("elsewhere"))
    file.symlink_to("elsewhere")
    with pytest.raises(AccessError):
        access.find(token)
    file.unlink()
    file.with_name("elsewhere").rename(file)
    access._folder.root.chmod(0o755)
    with pytest.raises(AccessError):
        access.find(token)


# Requests

def test_strangers_learn_nothing(make, access, engine):
    server = make()
    token = access.add("Phone")
    bodies = set()
    for path in ("/", "/v1/key", "/v1/models", "/v1/nothing", "/v1/key?x=1"):
        for headers in ({}, {"Authorization": "Bearer wrong"}, {"Authorization": f"Basic {token}"}, {"Authorization": token}):
            status, body, got = ask(server, path=path, headers=headers)
            assert status == 401 and got["WWW-Authenticate"] == "Bearer"
            assert "Python" not in got["Server"] and "Access-Control-Allow-Origin" not in got
            bodies.add(body)
    assert len(bodies) == 1
    assert chat(server, "gcai_wrong")[0] == 401
    assert engine.seen == []


def test_two_authorization_headers_are_refused(make, access):
    server = make()
    token = access.add("Phone")
    with socket.create_connection(("127.0.0.1", server.server_port), timeout=10) as raw:
        raw.sendall(f"GET /v1/key HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {token}\r\nAuthorization: Bearer x\r\n\r\n".encode())
        assert raw.recv(100).startswith(b"HTTP/1.1 401 ")


def test_an_app_can_test_its_connection_and_see_the_models(make, access):
    server = make()
    status, body, headers = ask(server, token=access.add("Phone"))
    assert status == 200 and headers["Cache-Control"] == "no-store"
    assert json.loads(body) == {"data": {"service": "goreecloud-ai", "api": 1, "label": "Phone", "expires_at": None}}
    short = access.add("Guest", days=1)
    assert json.loads(ask(server, token=short)[1])["data"]["expires_at"].endswith("+00:00")
    assert [m["id"] for m in json.loads(ask(server, path="/v1/models", token=short)[1])["data"]] == ["small", "large"]
    assert ask(server, path="/v1/nothing", token=short)[0] == 404
    assert ask(server, "POST", "/v1/key", short, {})[0] == 404
    assert ask(server, "PUT", token=short)[0] == 501


def test_a_whole_answer(make, access, engine):
    server = make()
    token = access.add("Phone")
    conversation = [{"role": "system", "content": "Be brief."}, {"role": "user", "content": "Hi"},
                    {"role": "assistant", "content": "Hello"}, {"role": "user", "content": "Grüße \U0001f600"}]
    status, body, _ = chat(server, token, {"model": "large", "messages": conversation, "max_tokens": 50})
    assert status == 200
    assert json.loads(body)["choices"] == [
        {"index": 0, "message": {"role": "assistant", "content": "Hello"}, "finish_reason": "stop"}]
    assert engine.seen == [("/v1/chat/completions", f"Bearer {ENGINE_TOKEN}",
                            {"model": "large", "messages": conversation, "stream": True, "max_tokens": 50})]


def test_the_first_model_is_the_default_and_an_answer_cut_short_says_so(make, access, engine):
    engine.script = ["Half", ("end", "length")]
    status, body, _ = chat(make(), access.add("Phone"))
    assert status == 200 and json.loads(body)["choices"][0]["finish_reason"] == "length"
    assert engine.seen[0][2]["model"] == "small" and "max_tokens" not in engine.seen[0][2]


def test_a_model_that_thinks_first_still_answers(make, access, engine, monkeypatch):
    monkeypatch.setattr("goreecloud_ai.gateway.MAX_QUIET_LINES", 20)
    engine.script = [{"role": "assistant", "content": None}] + [{"reasoning_content": "A thought."}] * 30 + [
        {"reasoning": "Another."}, {"reasoning_content": None, "content": "Hello"}, ("end", "stop")]
    server = make()
    token = access.add("Phone")
    status, body, _ = chat(server, token)
    assert status == 200 and json.loads(body)["choices"][0]["message"]["content"] == "Hello" and b"thought" not in body
    for unknown in ({"tool_calls": []}, {"reasoning_content": 1}):
        engine.script = [unknown, "Hello", ("end", "stop")]
        assert chat(server, token)[0] == 502


LLAMA = {"timings": {"cache_n": 100, "prompt_n": 20, "predicted_n": 7}}


@pytest.mark.parametrize("counts", [LLAMA, {"usage": {"prompt_tokens": 120, "completion_tokens": 7}}])
def test_an_answer_says_how_much_room_it_used(make, access, engine, counts):
    engine.counts = counts
    server = make()
    token = access.add("Phone")
    used = {"prompt_tokens": 120, "completion_tokens": 7, "total_tokens": 127}
    assert json.loads(chat(server, token)[1])["usage"] == used
    *_, last, done = events(chat(server, token, question(stream=True))[1])
    assert json.loads(last)["usage"] == used and done == "[DONE]"


@pytest.mark.parametrize("counts", [{}, {"usage": None}, {"usage": {"prompt_tokens": "9"}}, {"timings": {"prompt_n": -1, "predicted_n": 1}},
                                    {"timings": {"prompt_n": 5}}, {"timings": {"prompt_n": True, "predicted_n": 1}}])
def test_unknown_room_is_left_out_instead_of_guessed(make, access, engine, counts):
    engine.counts = counts
    status, body, _ = chat(make(), access.add("Phone"))
    assert status == 200 and "usage" not in json.loads(body)


def test_the_list_of_models_says_how_much_each_can_keep_in_view(make, access, engine):
    engine.about = {"data": [{"id": "small", "meta": {"n_ctx": 2048}}, {"id": "other", "max_model_len": 9}]}
    server = make()
    token = access.add("Phone")
    listed = lambda: {m["id"]: m["context_length"] for m in json.loads(ask(server, path="/v1/models", token=token)[1])["data"]}
    assert listed() == {"small": 2048, "large": None}
    engine.about = {"data": [{"id": "large", "max_model_len": 4096}, {"id": "small", "meta": {"n_ctx": "2048"}}]}
    assert listed() == {"small": None, "large": 4096}
    for broken in ([], {"data": 1}, {"data": [1]}, {"data": [{"meta": {"n_ctx": 5}}]}):
        engine.about = broken
        assert listed() == {"small": None, "large": None}
    engine.about = {"data": [{"id": "a.gguf", "aliases": ["large", 7], "meta": {"n_ctx": 512}}, {"id": "small", "aliases": None, "meta": {"n_ctx": 1024}}]}
    assert listed() == {"small": 1024, "large": 512}
    # One unknown model is not enough to say which of two names it is.
    engine.about = {"data": [{"id": "a.gguf", "meta": {"n_ctx": 512}}]}
    assert listed() == {"small": None, "large": None}


def test_a_single_model_is_known_under_any_name(make, access, engine):
    # llama.cpp calls it by its file name and answers whatever name is asked for.
    engine.about = {"data": [{"id": "Qwen3-4B-Q4_K_M.gguf", "object": "model", "meta": {"n_ctx": 16384}}]}
    server = make(models=["local-model"])
    listed = json.loads(ask(server, path="/v1/models", token=access.add("Phone"))[1])["data"]
    assert listed == [{"id": "local-model", "object": "model", "context_length": 16384}]


@pytest.mark.parametrize("stream", [False, True])
def test_a_full_conversation_is_told_apart_from_a_failure(make, access, engine, stream):
    engine.status = 400
    engine.refusal = {"error": {"type": "exceed_context_size_error", "message": SECRET, "n_prompt_tokens": 2278, "n_ctx": 2048}}
    server = make()
    token = access.add("Phone")
    status, body, _ = chat(server, token, question(stream=stream))
    error = json.loads(body)["error"]
    assert status == 400 and (error["type"], error["used"], error["size"]) == ("context_full", 2278, 2048)
    assert SECRET not in body.decode()
    engine.refusal = {"error": {"type": "exceed_context_size_error", "n_prompt_tokens": "many", "n_ctx": None}}
    assert chat(server, token)[0] == 502


def test_apps_can_see_when_memory_runs_low(make, access, tmp_path):
    server = make()
    assert ask(server, path="/v1/status")[0] == 401
    memory = json.loads(ask(server, path="/v1/status", token=access.add("Phone"))[1])["data"]["memory"]
    assert memory["state"] in ("ok", "low", "critical") and 0 <= memory["available_percent"] <= 100
    file = tmp_path / "meminfo"
    for available, state in ((500, "ok"), (100, "ok"), (90, "low"), (50, "low"), (40, "critical")):
        file.write_text(f"MemTotal: 1000 kB\nMemFree: 1 kB\nMemAvailable: {available} kB\nHugePages_Total: 0\n")
        assert server_module.memory_state(file) == {"state": state, "available_percent": available // 10}
    for text in ("", "MemTotal: 0 kB\nMemAvailable: 0 kB\n", "nonsense"):
        file.write_text(text)
        assert server_module.memory_state(file) == {"state": "unknown"}
    assert server_module.memory_state(tmp_path / "none") == {"state": "unknown"}


def events(body):
    return [line[6:] for line in body.decode().split("\n") if line.startswith("data: ")]


def test_a_streamed_answer_arrives_in_pieces(make, access):
    status, body, headers = chat(make(), access.add("Phone"), question(stream=True))
    *parts, done = events(body)
    assert status == 200 and headers["Content-Type"] == "text/event-stream" and done == "[DONE]"
    choices = [json.loads(part)["choices"][0] for part in parts]
    assert [c["delta"].get("content") for c in choices] == ["Hel", "lo", None]
    assert [c["finish_reason"] for c in choices] == [None, None, "stop"]


def test_an_old_client_gets_a_stream_without_chunks(make, access):
    server = make()
    body = json.dumps(question(stream=True)).encode()
    with socket.create_connection(("127.0.0.1", server.server_port), timeout=10) as raw:
        raw.sendall(f"POST /v1/chat/completions HTTP/1.0\r\nAuthorization: Bearer {access.add('Old')}\r\n"
                    f"Content-Type: application/json\r\nContent-Length: {len(body)}\r\n\r\n".encode() + body)
        got = b"".join(iter(lambda: raw.recv(4096), b""))
    assert b"chunked" not in got and got.endswith(b"\n\ndata: [DONE]\n\n")


@pytest.mark.parametrize("stream", [False, True])
def test_a_model_that_fails_is_reported_without_details(make, access, engine, capfd, stream):
    engine.status = 500
    status, body, _ = chat(make(), access.add("Phone"), question(stream=stream))
    assert status == 502 and json.loads(body)["error"] == {"code": 502, "message": "The model did not finish its answer"}
    assert "Local model returned HTTP 500" in capfd.readouterr().err


@pytest.mark.parametrize("stream", [False, True])
def test_a_model_that_is_still_loading_is_not_a_failed_answer(make, access, engine, stream):
    # What llama-server says to every request until its model is loaded.
    engine.status = 503
    engine.refusal = {"error": {"message": "Loading model", "type": "unavailable_error", "code": 503}}
    server, token = make(), access.add("Phone")
    status, body, headers = chat(server, token, question(stream=stream))
    assert status == 503 and headers["Retry-After"] == "5"
    assert json.loads(body)["error"] == {
        "code": 503, "message": "The model is still loading. Try again in a moment", "type": "model_loading"}
    status, body, _ = ask(server, path="/v1/models", token=token)
    assert status == 200 and [m["context_length"] for m in json.loads(body)["data"]] == [None, None]
    engine.status = 200
    assert chat(server, token, question(stream=stream))[0] == 200


@pytest.mark.parametrize("refusal", [{"error": {"message": SECRET}}, {"error": "Loading model"}, {"error": None}, ["Loading model"]])
def test_another_503_of_the_model_program_stays_a_failure(make, access, engine, refusal):
    engine.status, engine.refusal = 503, refusal
    status, body, _ = chat(make(), access.add("Phone"), question())
    assert status == 502 and json.loads(body)["error"] == {"code": 502, "message": "The model did not finish its answer"}


def test_a_stream_that_breaks_never_says_done(make, access, engine):
    engine.script = ["Half"]  # Ends without a reason.
    status, body, _ = chat(make(), access.add("Phone"), question(stream=True))
    first, last = events(body)
    assert status == 200 and "Half" in first and json.loads(last)["error"]["code"] == 502


def test_nothing_private_is_printed_or_kept(make, access, engine, capfd):
    server = make()
    token = access.add("Phone")
    chat(server, token), chat(server, token, question(stream=True)), chat(server, token, question(model="none"))
    engine.status = 500
    chat(server, token)
    printed = "".join(capfd.readouterr())
    kept = b"".join(file.read_bytes() for file in access._folder.root.iterdir())
    for private in (SECRET, token, ENGINE_TOKEN, "127.0.0.1"):
        assert private not in printed and private.encode() not in kept


@pytest.mark.parametrize("change", [
    {"tools": []}, {"model": "none"}, {"model": None}, {"model": ["small"]}, {"stream": 1}, {"stream": None},
    {"max_tokens": 0}, {"max_tokens": True}, {"max_tokens": 131073}, {"max_tokens": 1.5},
    {"messages": []}, {"messages": {}}, {"messages": ["x"]}, {"messages": [{"role": "user", "content": " "}]},
    {"messages": [{"role": "user", "content": [{"type": "text"}]}]}, {"messages": [{"role": "tool", "content": "x"}]},
    {"messages": [{"role": "user", "content": "x", "name": "y"}]}, {"messages": [{"role": "assistant", "content": "x"}]},
    {"messages": [{"role": "user", "content": "x"}, {"role": "system", "content": "x"}, {"role": "user", "content": "x"}]},
    {"messages": [{"role": "user", "content": "\ud800"}]}, {"messages": [{"role": "user", "content": "x"}] * 257}])
def test_a_question_that_is_not_supported_is_refused(change):
    with pytest.raises(Refused) as refused:
        read_question(json.dumps(question() | change).encode(), ("small",))
    assert refused.value.code == (404 if "model" in change else 400)


@pytest.mark.parametrize("body", [b"", b"[]", b"{", b"\xff", b'{"a":1,"a":2}', b"[" * 100_000, b"9" * 5000])
def test_broken_json_is_refused(body):
    with pytest.raises(Refused):
        read_question(body, ("small",))


def test_the_size_and_kind_of_a_request_are_checked(make, access, engine):
    server = make()
    token = access.add("Phone")
    assert chat(server, token, b"x" * (MAX_BODY + 1))[0] == 413
    assert chat(server, "gcai_wrong", b"x" * MAX_BODY)[0] == 401
    assert chat(server, token, headers={"Content-Type": "text/plain"})[0] == 415
    assert chat(server, token, headers={"Content-Type": "application/json; charset=utf-16"})[0] == 415
    assert chat(server, token, headers={"Content-Length": "-1"})[0] == 400
    assert chat(server, token, headers={"Transfer-Encoding": "chunked"})[0] == 411
    assert chat(server, token, headers={"Content-Type": "application/json; charset=UTF-8"})[0] == 200
    assert len(engine.seen) == 1


def test_an_app_that_is_still_sending_sees_why_it_was_refused(make):
    server = make()
    with socket.create_connection(("127.0.0.1", server.server_port), timeout=10) as raw:
        raw.sendall(b"POST /v1/chat/completions HTTP/1.1\r\nHost: x\r\nContent-Length: 300000\r\n\r\n" + b"x" * 100_000)
        time.sleep(0.3)
        raw.sendall(b"x" * 100_000)
        time.sleep(0.1)
        raw.sendall(b"x" * 100_000)
        assert raw.recv(100).startswith(b"HTTP/1.1 401 ")


def test_a_request_that_trickles_in_is_cut_off(make, monkeypatch):
    monkeypatch.setattr(server_module, "REQUEST_SECONDS", 0.5)
    server = make()
    with socket.create_connection(("127.0.0.1", server.server_port), timeout=10) as raw:
        started = time.monotonic()
        with contextlib.suppress(OSError):
            while time.monotonic() - started < 8:
                raw.sendall(b"G")
                time.sleep(0.1)
        assert time.monotonic() - started < 5


def test_too_many_connections_are_turned_away_and_the_server_recovers(make, access, monkeypatch):
    monkeypatch.setattr(server_module, "MAX_CONNECTIONS", 2)
    server = make()
    token = access.add("Phone")
    idle = [socket.create_connection(("127.0.0.1", server.server_port)) for _ in range(2)]
    time.sleep(0.3)
    with pytest.raises((OSError, http.client.HTTPException)):
        ask(server, token=token)
    for connection in idle:
        connection.close()
    time.sleep(0.3)
    assert ask(server, token=token)[0] == 200


def waiting_stream(server, token):
    connection = http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=10)
    connection.request("POST", "/v1/chat/completions", json.dumps(question(stream=True)),
                       {"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
    answer = connection.getresponse()
    assert b"First" in answer.readline()
    return connection, answer


def test_a_busy_server_says_so_and_a_free_one_answers(make, access, engine):
    release = threading.Event()
    engine.script = ["First", release, ("end", "stop")]
    server = make(answers=1)
    token = access.add("Phone")
    connection, answer = waiting_stream(server, token)
    status, _, headers = chat(server, token)
    assert status == 503 and headers["Retry-After"] == "5"
    assert ask(server, token=token)[0] == 200, "a connection test still works"
    release.set()
    assert answer.read().endswith(b"data: [DONE]\n\n")
    connection.close()
    time.sleep(0.2)
    assert chat(server, token)[0] == 200


def test_the_model_stops_when_the_app_goes_away(make, access, engine, monkeypatch):
    monkeypatch.setattr(server_module, "SILENCE_SECONDS", 0.1)
    engine.script = ["First", threading.Event()]
    server = make(answers=1)
    token = access.add("Phone")
    connection, answer = waiting_stream(server, token)
    while answer.readline() != b": waiting\n":
        pass
    answer.close()
    connection.close()
    assert engine.stopped.wait(5)
    engine.script = ["Hello", ("end", "stop")]
    time.sleep(0.3)
    assert chat(server, token)[0] == 200, "its place is free again"


def test_removing_an_app_ends_the_answer_it_is_reading(make, access, engine, monkeypatch):
    monkeypatch.setattr(server_module, "SILENCE_SECONDS", 0.1)
    engine.script = ["First", threading.Event()]
    server = make()
    connection, answer = waiting_stream(server, access.add("Phone"))
    access.remove("Phone")
    rest = answer.read()
    connection.close()
    assert json.loads(events(rest)[-1])["error"]["code"] == 401 and b"[DONE]" not in rest
    assert engine.stopped.wait(5)


# Encryption and starting

@pytest.fixture
def certificate(tmp_path):
    files = tmp_path / "cert.pem", tmp_path / "key.pem"
    subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "1",
                    "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost", "-out", files[0], "-keyout", files[1]],
                   check=True, capture_output=True)
    return files


def test_an_encrypted_connection(make, access, certificate):
    server = make(tls=tls_context(*certificate))
    token = access.add("Phone")
    trusted = ssl.create_default_context(cafile=certificate[0])
    assert ask(server, token=token, tls=trusted)[0] == 200
    assert events(chat(server, token, question(stream=True), tls=trusted)[1])[-1] == "[DONE]"
    assert chat(server, "gcai_wrong", b"x" * MAX_BODY, tls=trusted)[0] == 401
    with pytest.raises(ssl.SSLCertVerificationError):
        ask(server, token=token, tls=ssl.create_default_context())
    with pytest.raises((OSError, http.client.HTTPException)):
        ask(server, token=token)  # Not encrypted.
    old = ssl.create_default_context(cafile=certificate[0])
    old.set_ciphers("ALL:@SECLEVEL=0")
    with pytest.warns(DeprecationWarning):
        old.minimum_version = old.maximum_version = ssl.TLSVersion.TLSv1_1
    with pytest.raises(OSError):
        ask(server, token=token, tls=old)
    assert ask(server, token=token, tls=trusted)[0] == 200


def test_other_devices_need_encryption(access):
    settings = dict(access=access, engine="http://127.0.0.1:1", engine_token="x", models=["small"])
    for address in ("0.0.0.0", "192.168.1.5", "::"):
        with pytest.raises(AccessError, match="encryption"):
            Server((address, 0), **settings)
    for change in ({"models": []}, {"models": ["a", "a"]}, {"models": ["a\n"]}, {"answers": 0}):
        with pytest.raises(AccessError):
            Server(("127.0.0.1", 0), **settings | change)
    for change in ({"engine_token": ""}, {"engine": "https://ai.example"}, {"engine": "http://192.168.1.5:80"}):
        with pytest.raises(GatewayError):
            Server(("127.0.0.1", 0), **settings | change)


def test_a_certificate_that_cannot_be_used_is_refused_without_asking(tmp_path, certificate):
    locked = tmp_path / "locked.pem"
    subprocess.run(["openssl", "ec", "-aes256", "-passout", "pass:made-up", "-in", certificate[1], "-out", locked],
                   check=True, capture_output=True)
    for pair in ((certificate[0], locked), (certificate[1], certificate[0]), (tmp_path / "none", certificate[1])):
        with pytest.raises(AccessError):
            tls_context(*pair)


def test_the_commands_for_apps(tmp_path, capsys):
    folder = ["--state-dir", str(tmp_path / "state")]
    assert main(folder + ["add-app", "Phone", "--days", "30"]) == 0
    shown = capsys.readouterr()
    token = shown.out.strip()
    assert AppAccess(tmp_path / "state").find(token) and token not in shown.err
    assert main(folder + ["apps"]) == 0
    listed = capsys.readouterr().out
    assert "Phone" in listed and token not in listed
    assert main(folder + ["remove-app", "Phone"]) == 0
    assert main(folder + ["remove-app", "Phone"]) == 1
    assert AppAccess(tmp_path / "state").find(token) is None
    assert main(["--state-dir", "relative", "apps"]) == 1


def test_the_real_program_starts_answers_and_stops(tmp_path, engine):
    program = [sys.executable, "-m", "goreecloud_ai", "server", "--state-dir", str(tmp_path / "state")]
    home = Path(__file__).resolve().parent.parent
    env = os.environ | {"GCAI_ENGINE_TOKEN": ENGINE_TOKEN, "PYTHONPATH": str(home)}
    token = subprocess.run(program + ["add-app", "Phone"], env=env, check=True, capture_output=True, text=True).stdout.strip()
    run = program + ["run", "--listen", "127.0.0.1:0", "--engine", f"http://127.0.0.1:{engine.server_port}", "--model", "small"]
    missing = subprocess.run(run, env=env | {"GCAI_ENGINE_TOKEN": ""}, capture_output=True, text=True, timeout=20)
    assert missing.returncode == 1 and "token" in missing.stderr
    process = subprocess.Popen(run, env=env, stderr=subprocess.PIPE, text=True)
    try:
        port = int(process.stderr.readline().strip().rpartition(":")[2])
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        connection.request("POST", "/v1/chat/completions", json.dumps(question()),
                           {"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
        assert json.loads(connection.getresponse().read())["choices"][0]["message"]["content"] == "Hello"
        connection.close()
        process.send_signal(signal.SIGTERM)
        assert process.wait(10) == 0
    finally:
        process.kill()
        process.stderr.close()
