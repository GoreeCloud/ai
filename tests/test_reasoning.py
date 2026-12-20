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
from goreecloud_ai.gateway import GatewayError, ModelGateway, MAX_PROMPT_BYTES
from goreecloud_ai.reasoning import (
    MAX_INTERMEDIATE_BYTES, MAX_QUESTION_BYTES, MAX_FINAL_BYTES, ReasoningLimits, reason, _stage_prompt,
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


@pytest.mark.parametrize("kwargs", [
    {"prompt_bytes": 0}, {"prompt_bytes": MAX_PROMPT_BYTES + 1},
    {"prompt_bytes": True}, {"intermediate_bytes": -1},
    {"intermediate_bytes": MAX_INTERMEDIATE_BYTES + 1},
    {"final_bytes": 1.5}, {"final_bytes": MAX_FINAL_BYTES + 1},
])
def test_invalid_reasoning_budgets(kwargs):
    with pytest.raises(GatewayError, match="byte budget"):
        ReasoningLimits(**kwargs)


def test_impossible_later_stage_rejected_before_first_request():
    q = "What is 7 + 5? Answer with a number."
    cap = len(_stage_prompt("draft", q).encode("utf-8"))
    with fixture_model([]) as (endpoint, requests):
        with pytest.raises(GatewayError, match="Reasoning stage prompt"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                   q, effort="high", check_scope=lambda: None,
                   limits=ReasoningLimits(prompt_bytes=cap))
        assert requests == []


@pytest.mark.parametrize("candidate", ["x" * 300, "\x01" * 32, "é" * 100])
def test_actual_json_utf8_stage_cap_stops_before_next_request(candidate):
    q = "What is 7 + 5? Answer with a number."
    cap = len(_stage_prompt("revise", q, candidate="x").encode("utf-8"))
    with fixture_model([candidate]) as (endpoint, requests):
        with pytest.raises(GatewayError, match="Reasoning stage prompt"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                   q, effort="medium", check_scope=lambda: None,
                   limits=ReasoningLimits(prompt_bytes=cap))
        assert len(requests) == 1


def test_exact_prompt_budget_is_accepted():
    q = "What is 7 + 5?"
    cap = len(_stage_prompt("answer", q).encode("utf-8"))
    with fixture_model(["12"]) as (endpoint, requests):
        result = reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                        q, effort="low", check_scope=lambda: None,
                        limits=ReasoningLimits(prompt_bytes=cap))
        assert result["answer"] == "12"
        assert len(requests) == 1


def test_native_byte_cap_allows_short_high_effort_fixture():
    q = "What is 7 + 5? Answer with a number."
    with fixture_model(["12", "Correct.", "12"]) as (endpoint, requests):
        result = reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                        q, effort="high", check_scope=lambda: None,
                        limits=ReasoningLimits(prompt_bytes=512))
        assert result["passes_completed"] == 3
        assert all(len(r[2]["messages"][0]["content"].encode("utf-8")) <= 512
                   for r in requests)


@pytest.mark.parametrize("effort,replies,limits", [
    ("medium", ["éé"], ReasoningLimits(intermediate_bytes=3)),
    ("low", ["éé"], ReasoningLimits(final_bytes=3)),
])
def test_response_budget_counts_utf8_bytes(effort, replies, limits):
    with fixture_model(replies) as (endpoint, requests):
        with pytest.raises(GatewayError, match="Model response"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                   "Question", effort=effort, check_scope=lambda: None, limits=limits)
        assert len(requests) == 1


def test_cli_prompt_budget_rejects_before_model_request(tmp_path):
    with fixture_model([]) as (endpoint, requests):
        store = AccountStore(tmp_path / "profiles")
        store.add(Account("personal", "Personal", endpoint, "selected"))
        env = dict(os.environ, GCAI_ACCOUNT_TOKEN_PERSONAL="fixture-token")
        result = subprocess.run(
            [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir",
             str(store.root), "reason", "--id", "personal", "--effort", "high",
             "--prompt-budget-bytes", "300"],
            input=b"Question", env=env, capture_output=True, timeout=15,
        )
        assert result.returncode == 1 and not result.stdout
        assert b"Reasoning stage prompt" in result.stderr
        assert not requests


def test_cli_budget_success_and_response_shape(tmp_path):
    with fixture_model(["12", "Correct.", "12"]) as (endpoint, requests):
        store = AccountStore(tmp_path / "profiles")
        store.add(Account("personal", "Personal", endpoint, "selected"))
        env = dict(os.environ, GCAI_ACCOUNT_TOKEN_PERSONAL="fixture-token")
        result = subprocess.run(
            [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir",
             str(store.root), "reason", "--id", "personal", "--effort", "high",
             "--prompt-budget-bytes", "512", "--intermediate-budget-bytes", "32",
             "--final-budget-bytes", "8"],
            input=b"What is 7 + 5?", env=env, capture_output=True, timeout=15,
        )
        assert result.returncode == 0, result.stderr
        assert json.loads(result.stdout) == {
            "effort": "high", "passes_completed": 3, "requested_model": "selected",
            "answer": "12", "verification": "model-assisted-only",
        }
        assert len(requests) == 3


def test_reasoning_cancel_after_local_response():
    from threading import Event
    event = Event()
    checks = []
    def scope():
        checks.append(True)
        if len(checks) == 2:
            event.set()
    with fixture_model(["draft", "unused"]) as (endpoint, requests):
        with pytest.raises(GatewayError, match="cancelled"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                   "Question", effort="medium", check_scope=scope, cancel_event=event)
        assert len(requests) == 1


def test_reasoning_deadline_rejects_late_local_response(monkeypatch):
    from goreecloud_ai import execution
    now = [100.0]
    monkeypatch.setattr(execution.time, "monotonic", lambda: now[0])
    checks = []
    def scope():
        checks.append(True)
        if len(checks) == 2:
            now[0] += 2
    with fixture_model(["draft", "unused"]) as (endpoint, requests):
        with pytest.raises(GatewayError, match="deadline exceeded"):
            reason(ModelGateway(endpoint, "fixture-token"), "fixture-model",
                   "Question", effort="medium", check_scope=scope,
                   acceptance_seconds=1)
        assert len(requests) == 1


def test_reasoning_cli_receipt_opt_in(tmp_path):
    with fixture_model(["12"]) as (endpoint, requests):
        store = AccountStore(tmp_path / "profiles")
        store.add(Account("personal", "Personal", endpoint, "selected"))
        env = dict(os.environ, GCAI_ACCOUNT_TOKEN_PERSONAL="fixture-token")
        result = subprocess.run(
            [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir",
             str(store.root), "reason", "--id", "personal", "--effort", "low",
             "--acceptance-deadline-seconds", "10", "--execution-receipt"],
            input=b"What is 7 + 5?", env=env, capture_output=True, timeout=15,
        )
        assert result.returncode == 0, result.stderr
        report = json.loads(result.stdout)
        receipt = report["execution_receipt"]
        assert report["answer"] == "12" and len(requests) == 1
        assert receipt["status"] == "completed"
        assert receipt["steps_attempted"] == receipt["steps_accepted"] == 1
        assert receipt["acceptance_seconds"] == 10
        assert receipt["deadline_semantics"] == "cooperative-checkpoints"
        assert "fixture-token" not in result.stdout.decode()
        assert endpoint not in result.stdout.decode()


@pytest.mark.parametrize("with_budget", [True, False])
def test_shared_transport_cli_explicit_opt_in(tmp_path, with_budget):
    with fixture_model(["12"]) as (endpoint, requests):
        store = AccountStore(tmp_path / "profiles")
        store.add(Account("personal", "Personal", endpoint, "selected"))
        env = dict(os.environ, GCAI_ACCOUNT_TOKEN_PERSONAL="fixture-token")
        args = [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir",
                str(store.root), "reason", "--id", "personal", "--effort", "low",
                "--shared-transport-deadline", "--execution-receipt"]
        if with_budget:
            args.extend(["--acceptance-deadline-seconds", "10"])
        result = subprocess.run(args, input=b"What is 7 + 5?", env=env,
                                capture_output=True, timeout=15)
        if with_budget:
            assert result.returncode == 0, result.stderr
            report = json.loads(result.stdout)
            assert report["answer"] == "12" and len(requests) == 1
            assert report["execution_receipt"]["deadline_semantics"] == "shared-transport"
        else:
            assert result.returncode != 0 and not result.stdout and not requests
