import json
import threading
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer

import pytest

from goreecloud_ai.qualification import main, PROMPT


@contextmanager
def fixture(answer="4", stream_answer="4", *, complete=True, status=200):
    observed = []
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            observed.append((self.path, self.headers["Authorization"], payload))
            if payload["stream"]:
                event = {"choices": [{"index": 0, "delta": {"content": stream_answer}, "finish_reason": None}]}
                stop = {"choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}]}
                body = ("data: " + json.dumps(event) + "\n\n").encode()
                if complete:
                    body += ("data: " + json.dumps(stop) + "\n\ndata: [DONE]\n\n").encode()
                content_type = "text/event-stream"
            else:
                body = json.dumps({"choices": [{"message": {"content": answer}}]}).encode()
                content_type = "application/json"
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}", observed
        finally:
            server.shutdown()
            thread.join()


def invoke(url):
    return main(["--endpoint", url, "--model", "fixture-model", "--confirm-local"])


def test_real_loopback_probe(monkeypatch, capsys):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "synthetic-test-token")
    with fixture() as (url, seen):
        assert invoke(url) == 0
    output = capsys.readouterr().out
    report = json.loads(output)
    assert report["status"] == "pass"
    assert report["stream_chunks"] == 1
    assert report["completion_bytes"] == report["stream_bytes"] == 1
    assert 0 <= report["stream_first_text_ms"] <= report["stream_total_ms"]
    assert report["completion_ms"] >= 0
    assert len(seen) == 2
    for record, stream in zip(seen, (False, True)):
        assert record == ("/v1/chat/completions", "Bearer synthetic-test-token", {
            "model": "fixture-model", "messages": [{"role": "user", "content": PROMPT}], "stream": stream})
    assert "synthetic-test-token" not in output and PROMPT not in output and url not in output


@pytest.mark.parametrize("settings,expected,code,requests", [
    ({"answer": "private-fixture"}, "answer-mismatch", 2, 2),
    ({"stream_answer": "private-fixture"}, "answer-mismatch", 2, 2),
    ({"answer": " "}, "request-failed", 1, 1),
    ({"stream_answer": ""}, "request-failed", 1, 2),
    ({"complete": False}, "request-failed", 1, 2),
    ({"status": 401}, "request-failed", 1, 1),
    ({"status": 302}, "request-failed", 1, 1),
])
def test_failure_or_mismatch(monkeypatch, capsys, settings, expected, code, requests):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "synthetic-test-token")
    with fixture(**settings) as (url, seen):
        assert invoke(url) == code
    output = capsys.readouterr().out
    assert json.loads(output)["status"] == expected
    assert len(seen) == requests
    assert "private-fixture" not in output and "synthetic-test-token" not in output


def test_confirmation_and_invalid_configuration(monkeypatch, capsys):
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "synthetic-test-token")
    with fixture() as (url, seen):
        with pytest.raises(SystemExit) as error:
            main(["--endpoint", url, "--model", "fixture-model"])
        assert error.value.code == 2 and not seen
        monkeypatch.delenv("GCAI_LOCAL_TOKEN")
        assert invoke(url) == 1 and not seen
    monkeypatch.setenv("GCAI_LOCAL_TOKEN", "synthetic-test-token")
    assert invoke("http://example.invalid:8080") == 1
    assert "synthetic-test-token" not in capsys.readouterr().out
