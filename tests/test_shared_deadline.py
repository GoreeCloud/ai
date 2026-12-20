"""Prototype integration: one absolute deadline, actual synthetic loopback I/O."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Event, Thread
import json
import time

import pytest

from goreecloud_ai.execution import ExecutionController
from goreecloud_ai.gateway import GatewayError, ModelGateway, TransportDeadlineExceeded
from goreecloud_ai.reasoning import ReasoningLimits, reason


class RecordingGateway:
    def __init__(self):
        self.deadlines = []
    def chat_until(self, model, prompt, *, deadline):
        self.deadlines.append(deadline)
        return "12"
    def chat(self, *args):
        pytest.fail("Unexpected unbounded fallback")


def run(gateway, **kwargs):
    return reason(gateway, "fixture-model", "What is 7 + 5?", effort="high",
                  check_scope=lambda: None, limits=ReasoningLimits(prompt_bytes=512),
                  acceptance_seconds=1, include_receipt=True, shared_transport=True, **kwargs)


def test_same_absolute_deadline_for_all_stages():
    gateway = RecordingGateway()
    report = run(gateway)
    assert len(gateway.deadlines) == 3 and len(set(gateway.deadlines)) == 1
    receipt = report["execution_receipt"]
    assert receipt["deadline_semantics"] == "shared-transport"
    assert receipt["steps_attempted"] == receipt["steps_accepted"] == 3


def test_expiration_classification_is_sticky():
    control = ExecutionController(request_limit=3, acceptance_seconds=1, shared_transport=True)
    def fail():
        raise TransportDeadlineExceeded("Local model transport deadline exceeded")
    with pytest.raises(TransportDeadlineExceeded):
        control.step(fail)
    receipt = control.receipt()
    assert receipt["status"] == "deadline-exceeded" and receipt["steps_attempted"] == 1
    assert receipt["steps_accepted"] == 0
    with pytest.raises(GatewayError, match="no longer active"):
        control.transport_deadline()
    assert control.receipt() == receipt


def test_missing_budget_and_unsupported_gateway_fail_closed():
    g = RecordingGateway()
    with pytest.raises(GatewayError, match="requires"):
        reason(g, "fixture-model", "Question", effort="low", check_scope=lambda: None,
               shared_transport=True)
    assert not g.deadlines
    with pytest.raises(GatewayError, match="does not support"):
        run(object())


@pytest.mark.parametrize("deadline", [float("nan"), float("inf"), float("-inf"), True, "1", 10**1000])
def test_invalid_absolute_deadline(deadline):
    g = ModelGateway("http://127.0.0.1:80", "fixture-token")
    with pytest.raises(GatewayError, match="Invalid local transport deadline"):
        g.chat_until("fixture-model", "Question", deadline=deadline)


def test_expired_absolute_deadline_before_connection():
    g = ModelGateway("http://127.0.0.1:80", "fixture-token")
    with pytest.raises(TransportDeadlineExceeded):
        g.chat_until("fixture-model", "Question", deadline=time.monotonic()-1)


def test_too_distant_absolute_deadline():
    g = ModelGateway("http://127.0.0.1:80", "fixture-token")
    with pytest.raises(GatewayError, match="Invalid"):
        g.chat_until("fixture-model", "Question", deadline=time.monotonic()+301)


@contextmanager
def fixture(delays):
    seen = []
    stop = Event()
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args): pass
        def do_POST(self):
            data = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            assert self.headers.get("Authorization") == "Bearer fixture-token"
            assert len(data["messages"][0]["content"].encode()) <= 512
            index = len(seen)
            seen.append(index)
            if stop.wait(delays[index]):
                return
            body = b'{"choices":[{"message":{"content":"12"}}]}'
            try:
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            except OSError:
                pass
    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield ModelGateway(f"http://127.0.0.1:{server.server_port}", "fixture-token"), seen
        finally:
            stop.set()
            server.shutdown()
            thread.join(timeout=5)
            assert not thread.is_alive()


def test_actual_loopback_cumulative_budget():
    with fixture([.2, 1.2, .01]) as (g, seen):
        start = time.monotonic()
        with pytest.raises(TransportDeadlineExceeded):
            run(g)
        elapsed = time.monotonic()-start
        assert .8 <= elapsed < 1.6 and seen == [0, 1]


def test_actual_loopback_success():
    with fixture([.01, .01, .01]) as (g, seen):
        report = run(g)
        assert report["answer"] == "12" and seen == [0, 1, 2]


def test_cancelled_before_first_request():
    event = Event()
    event.set()
    g = RecordingGateway()
    with pytest.raises(GatewayError, match="cancelled"):
        run(g, cancel_event=event)
    assert not g.deadlines
