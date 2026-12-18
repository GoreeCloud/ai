"""Ephemeral, operator-selected single-prompt qualification, not an application server."""
import codecs
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import os
import secrets
import selectors
import subprocess
import threading
import time

from .gateway import ModelGateway
from .qualification import PROMPT, probe

MODEL = "qualification-qwen"
MAX_BODY = 2048
MAX_PROMPT = 512
MAX_OUTPUT = 4096
WORKER_SECONDS = 20
CANCEL_POLL_SECONDS = 0.05


class QualificationCancelled(RuntimeError):
    """Operator cancelled a development qualification session."""


def check_cancelled(event):
    if event is not None and event.is_set():
        raise QualificationCancelled("Qualification cancelled")


def prompt_bytes(prompt):
    if not isinstance(prompt, str) or not prompt.strip():
        raise ValueError("A nonempty qualification prompt is required")
    if any((ord(c) < 32 and c not in "\n\t") or ord(c) == 127 for c in prompt):
        raise ValueError("Unsupported prompt control character")
    data = prompt.encode("utf-8")
    if len(data) > MAX_PROMPT:
        raise ValueError("Qualification prompt exceeds byte limit")
    return data


def worker_chunks(command, *, prompt=None, cancel_event=None):
    """Read bounded, real UTF-8 output from an explicitly supplied operator process."""
    check_cancelled(cancel_event)
    data = None if prompt is None else prompt_bytes(prompt)
    deadline = time.monotonic() + WORKER_SECONDS
    process = subprocess.Popen(command, stdin=subprocess.DEVNULL if data is None else subprocess.PIPE,
                               stdout=subprocess.PIPE,
                               stderr=subprocess.DEVNULL, env={}, close_fds=True)
    decoder = codecs.getincrementaldecoder("utf-8")("strict")
    total = 0
    try:
        if data is not None:
            # At most 512 bytes, below the minimum Linux pipe capacity; close to signal EOF.
            process.stdin.write(data)
            process.stdin.close()
        with selectors.DefaultSelector() as selector:
            selector.register(process.stdout, selectors.EVENT_READ)
            while True:
                check_cancelled(cancel_event)
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise RuntimeError("Qualification worker timed out")
                wait = min(remaining, CANCEL_POLL_SECONDS) if cancel_event is not None else remaining
                if not selector.select(wait):
                    continue
                check_cancelled(cancel_event)
                data = os.read(process.stdout.fileno(), 256)
                if not data:
                    break
                total += len(data)
                if total > MAX_OUTPUT:
                    raise RuntimeError("Qualification worker output limit")
                text = decoder.decode(data)
                if text:
                    yield text
            tail = decoder.decode(b"", final=True)
            if tail:
                yield tail
            while process.poll() is None:
                check_cancelled(cancel_event)
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise RuntimeError("Qualification worker timed out")
                if cancel_event is None:
                    process.wait(timeout=remaining)
                else:
                    cancel_event.wait(min(remaining, CANCEL_POLL_SECONDS))
            check_cancelled(cancel_event)
            if process.returncode != 0 or not total:
                raise RuntimeError("Qualification worker did not complete")
    finally:
        if process.poll() is None:
            process.kill()
            process.wait()
        if process.stdin is not None and not process.stdin.closed:
            process.stdin.close()
        process.stdout.close()


@contextmanager
def qualification_endpoint(worker, *, prompt=PROMPT, cancel_event=None):
    """One operator-selected prompt per temporary session; no arbitrary request input."""
    prompt_bytes(prompt)
    token = secrets.token_urlsafe(32)

    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(2)

        def log_message(self, *args):
            pass

        def reject(self, code):
            self.close_connection = True
            self.send_response(code)
            self.send_header("Content-Length", "0")
            self.end_headers()

        def do_POST(self):
            self.close_connection = True
            if self.path != "/v1/chat/completions":
                return self.reject(404)
            auth = self.headers.get_all("Authorization", [])
            if len(auth) != 1 or not secrets.compare_digest(
                    auth[0].encode("utf-8"), ("Bearer " + token).encode("utf-8")):
                return self.reject(401)
            lengths = self.headers.get_all("Content-Length", [])
            if (len(lengths) != 1 or not lengths[0].isascii() or not lengths[0].isdigit()
                    or len(lengths[0]) > 4 or self.headers.get("Transfer-Encoding") is not None):
                return self.reject(400)
            size = int(lengths[0])
            if not 0 < size <= MAX_BODY:
                return self.reject(413)
            if self.headers.get("Content-Type") != "application/json":
                return self.reject(415)
            try:
                raw = self.rfile.read(size)
                if len(raw) != size:
                    return self.reject(400)
                payload = json.loads(raw)
            except (ValueError, UnicodeError, RecursionError, OSError):
                return self.reject(400)
            if not isinstance(payload, dict) or type(payload.get("stream")) is not bool:
                return self.reject(400)
            stream = payload["stream"]
            if payload != {"model": MODEL, "messages": [{"role": "user", "content": prompt}],
                           "stream": stream}:
                return self.reject(400)

            if cancel_event is not None and cancel_event.is_set():
                return self.reject(409)
            started = False
            chunks = []
            total = 0
            try:
                iterator = iter(worker())
                try:
                    for chunk in iterator:
                        check_cancelled(cancel_event)
                        if not isinstance(chunk, str) or not chunk:
                            raise ValueError("Invalid qualification text")
                        total += len(chunk.encode("utf-8"))
                        if total > MAX_OUTPUT:
                            raise ValueError("Qualification text limit")
                        if stream:
                            if not started:
                                self.send_response(200)
                                self.send_header("Content-Type", "text/event-stream")
                                self.end_headers()
                                started = True
                            self.event({"content": chunk}, None)
                        else:
                            chunks.append(chunk)
                    if not total:
                        raise ValueError("Empty qualification response")
                finally:
                    close = getattr(iterator, "close", None)
                    if close is not None:
                        close()
                check_cancelled(cancel_event)
                if stream:
                    self.event({}, "stop")
                    self.wfile.write(b"data: [DONE]\n\n")
                    self.wfile.flush()
                else:
                    body = json.dumps({"choices": [{"message": {"content": "".join(chunks)}}]}).encode()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    started = True
                    self.wfile.write(body)
            except QualificationCancelled:
                if not started:
                    try:
                        self.reject(409)
                    except OSError:
                        pass
            except (OSError, RuntimeError, ValueError, subprocess.SubprocessError):
                # Once a stream has begun, EOF without finish/DONE is failure.
                if not started:
                    try:
                        self.reject(502)
                    except OSError:
                        pass

        def event(self, delta, reason):
            body = {"choices": [{"index": 0, "delta": delta, "finish_reason": reason}]}
            self.wfile.write(b"data: " + json.dumps(body).encode() + b"\n\n")
            self.wfile.flush()

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}", token
        finally:
            server.shutdown()
            thread.join()


def qualify_worker(command):
    with qualification_endpoint(lambda: worker_chunks(command)) as (endpoint, token):
        return probe(ModelGateway(endpoint, token), MODEL)


@contextmanager
def prompt_endpoint(command, prompt, *, cancel_event=None):
    """Bind a reviewed prompt and optional operator-owned session cancellation."""
    prompt_bytes(prompt)
    worker = lambda: worker_chunks(command, prompt=prompt, cancel_event=cancel_event)
    with qualification_endpoint(worker, prompt=prompt, cancel_event=cancel_event) as session:
        yield session
