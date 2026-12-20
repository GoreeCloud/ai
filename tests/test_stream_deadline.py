"""Absolute SSE deadline tests with bounded synthetic loopback fixtures."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Event, Thread
from unittest.mock import patch
import json
import time

import pytest

from goreecloud_ai.gateway import GatewayError, ModelGateway, TransportDeadlineExceeded


def event(content=None, finish=None):
    delta = {} if content is None else {"content": content}
    return b"data: " + json.dumps({"choices": [{"index": 0, "delta": delta,
                                               "finish_reason": finish}]}).encode() + b"\n\n"


FIRST = event("first")
FINISH = event(finish="stop")
DONE = b"data: [DONE]\n\n"


@contextmanager
def fixture(mode):
    stop = Event()
    seen = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            seen.append((self.path, self.headers.get("Authorization"),
                         json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
            try:
                if mode == "headers":
                    self.wfile.write(b"HTTP/1.0 200 OK\r\nX-Slow: ")
                    for _ in range(100):
                        if stop.wait(.04):
                            return
                        self.wfile.write(b"x")
                    return
                self.send_response(302 if mode == "redirect" else 200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                if mode == "line":
                    for byte in FIRST:
                        if stop.wait(.04):
                            return
                        self.wfile.write(bytes([byte]))
                    return
                self.wfile.write(FIRST)
                if mode == "progress":
                    for _ in range(100):
                        if stop.wait(.04):
                            return
                        self.wfile.write(event("more"))
                    return
                if mode == "incomplete":
                    return
                self.wfile.write(FINISH)
                if mode == "done":
                    stop.wait(3)
                    return
                self.wfile.write(DONE)
            except OSError:
                pass

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield ModelGateway(f"http://127.0.0.1:{server.server_port}", "fixture-token"), seen
        finally:
            stop.set()
            server.shutdown()
            worker.join(timeout=5)
            assert not worker.is_alive()


@pytest.mark.parametrize("seconds", [0, -1, 301, True, None, "1", float("nan"), float("inf")])
def test_invalid_budget_before_transport(seconds):
    with patch("goreecloud_ai.gateway._DeadlineConnection") as factory:
        with pytest.raises(GatewayError, match="Invalid local transport deadline"):
            ModelGateway("http://127.0.0.1:80", "fixture-token").stream_chat_with_deadline(
                "fixture-model", "question", seconds=seconds)
        factory.assert_not_called()


def test_successful_stream_and_exact_request():
    with fixture("normal") as (gateway, seen):
        assert list(gateway.stream_chat_with_deadline("fixture-model", "question", seconds=2)) == ["first"]
        assert seen == [("/v1/chat/completions", "Bearer fixture-token", {
            "model": "fixture-model", "messages": [{"role": "user", "content": "question"}],
            "stream": True})]


@pytest.mark.parametrize("mode", ["headers", "line", "progress", "done"])
def test_absolute_budget_during_stream(mode):
    with fixture(mode) as (gateway, seen):
        start = time.monotonic()
        fragments = []
        with pytest.raises(TransportDeadlineExceeded):
            for fragment in gateway.stream_chat_with_deadline("fixture-model", "question", seconds=.25):
                fragments.append(fragment)
        elapsed = time.monotonic()-start
        assert .18 <= elapsed < 1.5 and len(seen) == 1
        if mode in ("progress", "done"):
            assert fragments and fragments[0] == "first"
        else:
            assert not fragments


def test_budget_starts_before_iteration():
    with fixture("normal") as (gateway, seen):
        stream = gateway.stream_chat_with_deadline("fixture-model", "question", seconds=.05)
        time.sleep(.08)
        with pytest.raises(TransportDeadlineExceeded):
            next(stream)
        assert not seen


def test_consumer_pause_counts_even_with_buffered_done():
    with fixture("normal") as (gateway, seen):
        stream = gateway.stream_chat_with_deadline("fixture-model", "question", seconds=.25)
        assert next(stream) == "first"
        time.sleep(.30)
        with pytest.raises(TransportDeadlineExceeded):
            next(stream)
        assert len(seen) == 1


@pytest.mark.parametrize("mode", ["incomplete", "redirect"])
def test_failure_never_returns_normal_exhaustion(mode):
    with fixture(mode) as (gateway, seen):
        with pytest.raises(GatewayError):
            list(gateway.stream_chat_with_deadline("fixture-model", "question", seconds=2))
        assert len(seen) == 1


@pytest.mark.parametrize("bounded", [False, True])
def test_response_and_connection_closed_on_consumer_close(bounded):
    target = "_DeadlineConnection" if bounded else "http.client.HTTPConnection"
    with patch("goreecloud_ai.gateway." + target) as factory:
        connection = factory.return_value
        response = connection.getresponse.return_value
        response.status = 200
        response.getheader.return_value = "text/event-stream"
        response.readline.side_effect = FIRST.splitlines(keepends=True)
        gateway = ModelGateway("http://127.0.0.1:80", "fixture-token")
        stream = (gateway.stream_chat_with_deadline("fixture-model", "question", seconds=2)
                  if bounded else gateway.stream_chat("fixture-model", "question"))
        assert next(stream) == "first"
        stream.close()
        response.close.assert_called_once()
        connection.close.assert_called_once()


@pytest.mark.parametrize("limit", ["MAX_RESPONSE_BYTES", "MAX_STREAM_EVENTS"])
def test_existing_stream_limits_retained(limit, monkeypatch):
    monkeypatch.setattr("goreecloud_ai.gateway." + limit, 1)
    with fixture("normal") as (gateway, seen):
        with pytest.raises(GatewayError):
            list(gateway.stream_chat_with_deadline("fixture-model", "question", seconds=2))
        assert len(seen) == 1
