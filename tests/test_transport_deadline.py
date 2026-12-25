"""Opt-in absolute transport deadline: exercise actual numeric-loopback sockets."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Event, Thread
import json
import time
from unittest.mock import patch

import pytest

from goreecloud_ai.gateway import (
    GatewayError, ModelGateway, TransportDeadlineExceeded,
    MAX_RESPONSE_BYTES,
)

BODY = b'{"choices":[{"message":{"content":"fixture"}}]}'


@contextmanager
def fixture(mode="normal"):
    observed = []
    stop = Event()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, *args):
            pass

        def do_POST(self):
            observed.append((self.path, self.headers.get("Authorization"),
                             json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
            try:
                if mode == "stall":
                    stop.wait(3)
                    return
                if mode == "headers":
                    self.wfile.write(b"HTTP/1.0 200 OK\r\nX-Slow: ")
                    for _ in range(100):
                        if stop.wait(.04):
                            return
                        self.wfile.write(b"x")
                    return
                self.send_response(302 if mode == "redirect" else 200)
                self.send_header("Content-Type", "application/json")
                if mode == "redirect":
                    self.send_header("Location", "http://example.invalid/")
                length = len(BODY) + (20 if mode == "truncated" else 0)
                if mode == "oversize":
                    length = MAX_RESPONSE_BYTES + 1
                self.send_header("Content-Length", str(length))
                self.end_headers()
                if mode == "body":
                    for byte in BODY:
                        if stop.wait(.04):
                            return
                        self.wfile.write(bytes([byte]))
                elif mode == "oversize":
                    self.wfile.write(b"x" * length)
                else:
                    self.wfile.write(BODY)
            except OSError:
                pass

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield ModelGateway(f"http://127.0.0.1:{server.server_port}", "fixture-token"), observed
        finally:
            stop.set()
            server.shutdown()
            thread.join(timeout=5)
            assert not thread.is_alive()


@pytest.mark.parametrize("seconds", [0, -1, 301, True, "1", float("nan"), float("inf"), None, 10**1000])
def test_invalid_deadline_rejects_before_connection(seconds):
    with patch("goreecloud_ai.gateway._DeadlineConnection") as connection:
        with pytest.raises(GatewayError, match="Invalid local transport deadline"):
            ModelGateway("http://127.0.0.1:80", "fixture-token").chat_with_deadline(
                "fixture-model", "question", seconds=seconds)
        connection.assert_not_called()


def test_successful_completion_and_exact_request():
    with fixture() as (gateway, requests):
        assert gateway.chat_with_deadline("fixture-model", "question", seconds=2) == "fixture"
        assert requests == [("/v1/chat/completions", "Bearer fixture-token", {
            "model": "fixture-model", "messages": [{"role": "user", "content": "question"}],
            "stream": False,
        })]


@pytest.mark.parametrize("mode", ["stall", "headers", "body"])
def test_absolute_deadline_not_reset_by_network_progress(mode):
    with fixture(mode) as (gateway, requests):
        start = time.monotonic()
        with pytest.raises(TransportDeadlineExceeded, match="transport deadline exceeded"):
            gateway.chat_with_deadline("fixture-model", "question", seconds=.25)
        elapsed = time.monotonic() - start
        assert .18 <= elapsed < 1.5
        assert len(requests) == 1


@pytest.mark.parametrize("mode", ["redirect", "truncated", "oversize"])
def test_fail_closed_and_no_retry(mode):
    with fixture(mode) as (gateway, requests):
        with pytest.raises(GatewayError):
            gateway.chat_with_deadline("fixture-model", "question", seconds=2)
        assert len(requests) == 1


def test_payload_validation_precedes_transport():
    with patch("goreecloud_ai.gateway._DeadlineConnection") as connection:
        with pytest.raises(GatewayError, match="Prompt exceeds"):
            ModelGateway("http://127.0.0.1:80", "fixture-token").chat_with_deadline(
                "fixture-model", "x" * 32769, seconds=2)
        connection.assert_not_called()
