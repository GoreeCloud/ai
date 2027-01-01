"""Limits on length, time and cost are for paid models. A local model may take as long as it needs."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from threading import Event, Thread, Timer
import time

import pytest

from goreecloud_ai import gateway as transport
from goreecloud_ai.conversation_composer import RequestControl, RequestStopped
from goreecloud_ai.gateway import GatewayError, ModelGateway


def event(text=None, reason=None):
    delta = {} if text is None else {"content": text}
    return b"data: " + json.dumps({"id": "x" * 40, "choices": [{"index": 0, "delta": delta, "finish_reason": reason}]}).encode() + b"\n\n"


END = event(reason="stop") + b"data: [DONE]\n\n"


@contextmanager
def server(body, silence=0.0, kind="text/event-stream"):
    """Answers after a silence, like a slow computer that first reads the question."""
    over = Event()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            self.rfile.read(int(self.headers["Content-Length"]))
            over.wait(silence)
            try:
                self.send_response(200)
                self.send_header("Content-Type", kind)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            except OSError:
                pass

    with HTTPServer(("127.0.0.1", 0), Handler) as running:
        worker = Thread(target=running.serve_forever, daemon=True)
        worker.start()
        try:
            yield ModelGateway(f"http://127.0.0.1:{running.server_port}", "fixture")
        finally:
            over.set()
            running.shutdown()
            worker.join()


def test_a_long_answer_is_not_cut_off():
    words = 20_000
    body = event("word ") * words + END
    assert len(body) > 2 * transport.MAX_RESPONSE_BYTES  # The wrapping does not count, only the text.
    with server(body) as gateway:
        assert "".join(gateway.stream_chat("local", "question")) == "word " * words


@pytest.mark.parametrize("streamed", [True, False])
def test_silence_does_not_end_an_answer(streamed, monkeypatch):
    monkeypatch.setattr(transport, "SOCKET_IDLE_SECONDS", 0.2)
    body = event("ready") + END if streamed else json.dumps({"choices": [{"message": {"content": "ready"}}]}).encode()
    with server(body, silence=1) as gateway:
        answer = "".join(gateway.stream_chat("local", "question")) if streamed else gateway.chat("local", "question")
        assert answer == "ready"


@pytest.mark.parametrize("streamed", [True, False])
def test_stop_works_while_the_model_is_silent(streamed):
    with server(END, silence=30) as gateway:
        control = RequestControl()
        control.watch(gateway)
        began = time.monotonic()
        Timer(0.3, control.stop).start()
        with pytest.raises(GatewayError):
            list(gateway.stream_chat("local", "question")) if streamed else gateway.chat("local", "question")
        assert time.monotonic() - began < 5
        with pytest.raises(RequestStopped):
            control.check()
        with pytest.raises(GatewayError):
            gateway.chat("local", "again")


def test_a_request_stopped_early_is_never_watched():
    control = RequestControl()
    assert control.stop()
    with pytest.raises(RequestStopped):
        control.watch(ModelGateway("http://127.0.0.1:9", "fixture"))


@pytest.mark.parametrize("junk", [b": waiting\n\n", event(), event("")])
def test_a_server_that_never_says_anything_is_refused(junk):
    with server(junk * transport.MAX_QUIET_LINES + event("late") + END) as gateway:
        with pytest.raises(GatewayError, match="sends no text"):
            list(gateway.stream_chat("local", "question"))


def test_memory_stays_bounded(monkeypatch):
    monkeypatch.setattr(transport, "MAX_RESPONSE_BYTES", 9)
    with server(event("12345") * 2 + END) as gateway:
        with pytest.raises(GatewayError, match="size limit"):
            list(gateway.stream_chat("local", "question"))
