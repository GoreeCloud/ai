"""Bounded reasoning; exercise real loopback transport with synthetic replies."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
import json
import os
import subprocess
import sys

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.gateway import GatewayError, ModelGateway
from goreecloud_ai.reasoning import (
    MAX_INTERMEDIATE_BYTES, MAX_QUESTION_BYTES, MAX_FINAL_BYTES, reason,
)


@contextmanager
def fixture_model(replies):
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            requests.append((self.path, self.headers.get("Authorization"), body))
            if self.headers.get("Authorization") != "Bearer fixture-token":
                self.send_response(401)
                self.end_headers()
                return
            reply = replies[len(requests) - 1] if len(requests) <= len(replies) else 500
            if isinstance(reply, int):
                self.send_response(reply)
                self.end_headers()
                return
            data = json.dumps({"choices": [{"message": {"content": reply}}]}).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}", requests
        finally:
            server.shutdown()
            thread.join(timeout=5)


@pytest.mark.parametrize("effort,count", [("low", 1), ("medium", 2), ("high", 3)])
def test_real_local_workflow(effort, count):
    replies = [f"fixture {n}" for n in range(count)]
    checks = []
    with fixture_model(replies) as (endpoint, requests):
        result = reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                        'question "quoted" 雪', effort=effort,
                        check_scope=lambda: checks.append(True))
    assert result == {"effort": effort, "passes_completed": count,
                      "requested_model": "fixture-model", "answer": replies[-1],
                      "verification": "model-assisted-only"}
    assert len(requests) == count and len(checks) == 2 * count
    for path, auth, payload in requests:
        assert path == "/v1/chat/completions"
        assert auth == "Bearer fixture-token"
        assert payload["model"] == "fixture-model" and payload["stream"] is False
        assert len(payload["messages"]) == 1
        assert payload["messages"][0]["role"] == "user"
    data = [json.loads(r[2]["messages"][0]["content"].split("\n", 1)[1])
            for r in requests]
    assert all(d["question"] == 'question "quoted" 雪' for d in data)
    if count > 1:
        assert data[-1]["candidate"] == replies[0]
    if count == 3:
        assert data[1]["candidate"] == replies[0]
        assert data[-1]["critique"] == replies[1]


@pytest.mark.parametrize("question,effort", [
    ("", "low"), (" ", "high"), ("x" * (MAX_QUESTION_BYTES + 1), "low"),
    ("雪" * (MAX_QUESTION_BYTES // 3 + 1), "medium"),
    ("question", "maximum"), ("question", None), ("\ud800", "low"),
])
def test_invalid_request_never_calls_provider(question, effort):
    with fixture_model([]) as (endpoint, requests):
        with pytest.raises(GatewayError):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture", question,
                   effort=effort, check_scope=lambda: None)
        assert not requests


@pytest.mark.parametrize("replies,effort,count", [
    ([503], "high", 1), (["candidate", 401], "high", 2),
    (["candidate", "critique", 503], "high", 3),
    (["x" * (MAX_INTERMEDIATE_BYTES + 1)], "medium", 1),
    (["candidate", ""], "medium", 2),
    (["x" * (MAX_FINAL_BYTES + 1)], "low", 1),
    (["\ud800"], "medium", 1),
    (["\x01" * MAX_INTERMEDIATE_BYTES], "medium", 1),
])
def test_failure_no_retry_or_partial_result(replies, effort, count):
    with fixture_model(replies) as (endpoint, requests):
        with pytest.raises(GatewayError):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture", "question",
                   effort=effort, check_scope=lambda: None)
        assert len(requests) == count


def test_scope_change_stops_next_pass():
    checks = []

    def scope():
        checks.append(True)
        if len(checks) == 3:
            raise GatewayError("Account changed")

    with fixture_model(["candidate", "unused"]) as (endpoint, requests):
        with pytest.raises(GatewayError, match="Account changed"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture", "question",
                   effort="medium", check_scope=scope)
        assert len(requests) == 1


def test_scope_change_after_final_pass_denies_output():
    checks = []

    def scope():
        checks.append(True)
        if len(checks) == 2:
            raise GatewayError("Account changed")

    with fixture_model(["final"]) as (endpoint, requests):
        with pytest.raises(GatewayError, match="Account changed"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture", "question",
                   effort="low", check_scope=scope)
        assert len(requests) == 1


def _cli(store, effort, env, question=b"question", account="personal"):
    return subprocess.run(
        [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir",
         str(store.root), "reason", "--id", account, "--effort", effort],
        input=question, env=env, capture_output=True, timeout=15,
    )


def test_cli_real_transport_no_persistence_and_safe_output(tmp_path):
    with fixture_model(["draft", "final\x1b[31m"]) as (endpoint, requests):
        store = AccountStore(tmp_path / "profiles")
        store.add(Account("personal", "Personal", endpoint, "selected"))
        before = {p.name: p.read_bytes() for p in store.root.iterdir()}
        env = dict(os.environ, GCAI_ACCOUNT_TOKEN_PERSONAL="fixture-token")
        result = _cli(store, "medium", env)
        assert result.returncode == 0, result.stderr
        assert b"\x1b" not in result.stdout
        assert json.loads(result.stdout)["answer"] == "final\x1b[31m"
        assert json.loads(result.stdout)["requested_model"] == "selected"
        assert len(requests) == 2
        assert {p.name: p.read_bytes() for p in store.root.iterdir()} == before


@pytest.mark.parametrize("case", ["missing", "wrong", "unknown"])
def test_cli_denies_without_fallback(tmp_path, case):
    with fixture_model(["unused"]) as (endpoint, requests):
        store = AccountStore(tmp_path / "profiles")
        store.add(Account("personal", "Personal", endpoint, "selected"))
        env = dict(os.environ, GCAI_LOCAL_TOKEN="fixture-token",
                   GCAI_ACCOUNT_TOKEN_OTHER="fixture-token")
        env.pop("GCAI_ACCOUNT_TOKEN_PERSONAL", None)
        if case == "wrong":
            env["GCAI_ACCOUNT_TOKEN_PERSONAL"] = "wrong"
        result = _cli(store, "high", env, account="unknown" if case == "unknown" else "personal")
        assert result.returncode == 1 and not result.stdout
        assert len(requests) == (1 if case == "wrong" else 0)
