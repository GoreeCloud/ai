"""Fixed evaluation cases; real loopback HTTP uses only synthetic responses."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
import json

import pytest

from goreecloud_ai.evaluation import CASES, SUITE_ID, evaluate, main, suite_digest
from goreecloud_ai.gateway import GatewayError


@contextmanager
def fixture(replies):
    observed = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            observed.append((self.path, self.headers.get("Authorization"), payload))
            reply = replies[len(observed)-1] if len(observed) <= len(replies) else 500
            if isinstance(reply, int):
                self.send_response(reply)
                self.end_headers()
                return
            data = json.dumps({"choices": [{"message": {"content": reply}}]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}", observed
        finally:
            server.shutdown()
            thread.join(timeout=5)


def invoke(endpoint):
    return main(["--endpoint", endpoint, "--model", "fixture-model",
                 "--confirm-local"])


def test_fixed_suite_version_and_native_byte_boundary():
    assert SUITE_ID == "local-exact-answer-v1"
    assert len(CASES) == len({c.id for c in CASES}) == 6
    assert [c.id for c in CASES] == [
        "arithmetic", "logic", "ordering", "instruction", "correction", "uncertainty"]
    assert all(0 < len(c.prompt.encode("utf-8")) <= 512 for c in CASES)
    assert suite_digest() == "2f00a64f5ba87f7479302171cd6e1c0aad1d58d9c453a2ccdabda54ff014a986"


def test_real_loopback_all_pass_and_minimized_report(monkeypatch, capsys):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "fixture-token")
    with fixture([c.expected for c in CASES]) as (endpoint, requests):
        assert invoke(endpoint) == 0
    output = capsys.readouterr().out
    report = json.loads(output)
    assert report["status"] == "pass" and report["matches"] == 6
    assert report["cases_total"] == report["cases_attempted"] == report["cases_completed"] == 6
    assert report["mismatches"] == report["request_failures"] == 0
    assert report["suite_sha256"] == suite_digest()
    assert len(requests) == 6
    for (path, auth, payload), case, result in zip(requests, CASES, report["results"]):
        assert path == "/v1/chat/completions" and auth == "Bearer fixture-token"
        assert payload == {"model": "fixture-model", "stream": False,
                           "messages": [{"role": "user", "content": case.prompt}]}
        assert result["case"] == case.id and result["status"] == "match"
        assert result["response_bytes"] == len(case.expected.encode("utf-8"))
        assert result["elapsed_ms"] >= 0
        assert case.prompt not in output
    assert endpoint not in output and "fixture-token" not in output and "fixture-model" not in output


def test_mismatch_counts_without_output_leak(monkeypatch, capsys):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "fixture-token")
    replies = ["12", "YES", "2, 5, 8", "BLUE", "5", "private-fixture-output"]
    with fixture(replies) as (endpoint, requests):
        assert invoke(endpoint) == 2
    output = capsys.readouterr().out
    report = json.loads(output)
    assert report["status"] == "answer-mismatch"
    assert report["matches"] == 3 and report["mismatches"] == 3
    assert len(requests) == report["cases_completed"] == 6
    assert "private-fixture-output" not in output


@pytest.mark.parametrize("bad", [401, 302, 500, "", " ", 42, chr(0xD800)])
def test_failure_stops_remaining_requests(monkeypatch, capsys, bad):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "fixture-token")
    with fixture(["12", bad]) as (endpoint, requests):
        assert invoke(endpoint) == 1
    output = capsys.readouterr().out
    report = json.loads(output)
    assert report["status"] == "request-failed"
    assert report["matches"] == report["cases_completed"] == report["request_failures"] == 1
    assert report["cases_attempted"] == len(requests) == 2
    assert report["results"][-1]["case"] == "logic"
    assert report["results"][-1]["status"] == "request-failed"
    assert "response_bytes" not in report["results"][-1]
    assert "fixture-token" not in output


def test_explicit_local_confirmation_and_no_fallback(monkeypatch, capsys):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "fixture-token")
    with fixture([]) as (endpoint, requests):
        with pytest.raises(SystemExit) as exc:
            main(["--endpoint", endpoint, "--model", "fixture-model"])
        assert exc.value.code == 2
        monkeypatch.delenv("GCAI_LOCAL_TOKEN")
        assert invoke(endpoint) == 1
        assert not requests
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "fixture-token")
    assert invoke("http://example.invalid:80") == 1
    assert "fixture-token" not in capsys.readouterr().out


def test_adapter_uses_same_fixed_cases_and_strict_whitespace():
    received = []
    expected = {c.prompt: c.expected for c in CASES}

    def complete(prompt):
        received.append(prompt)
        return " " + expected[prompt] + chr(10)

    report = evaluate(complete)
    assert received == [c.prompt for c in CASES]
    assert report["status"] == "pass"


def test_adapter_failure_is_sanitized():
    def fail(prompt):
        raise GatewayError("private-fixture-detail")

    report = evaluate(fail)
    assert report["status"] == "request-failed"
    assert report["cases_attempted"] == 1 and report["cases_completed"] == 0
    assert "private-fixture-detail" not in json.dumps(report)
