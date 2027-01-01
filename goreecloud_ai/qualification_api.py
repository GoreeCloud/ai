"""Bounded ephemeral local inference sessions; not a production application server."""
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
MAX_HISTORY_MESSAGES = 5
MAX_HISTORY_BYTES = 1024
MAX_HISTORY_FRAME = 2048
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


def history_frame(messages):
    """Bounded binary frame; implicit alternating roles, no executable fields."""
    if not isinstance(messages, list) or len(messages) not in (1, 3, 5):
        raise ValueError("Invalid history length")
    parts = []
    for i, message in enumerate(messages):
        role = "assistant" if i % 2 else "user"
        if (not isinstance(message, dict) or set(message) != {"role", "content"}
                or message["role"] != role):
            raise ValueError("Invalid conversation role or shape")
        parts.append(prompt_bytes(message["content"]))
    if sum(map(len, parts)) > MAX_HISTORY_BYTES:
        raise ValueError("Conversation exceeds byte limit")
    frame = bytes([len(parts)]) + b"".join(len(part).to_bytes(2, "big") + part for part in parts)
    if len(frame) > MAX_HISTORY_FRAME:
        raise ValueError("Conversation frame exceeds limit")
    return frame


def worker_chunks(command, *, prompt=None, messages=None, cancel_event=None):
    """Read bounded, real UTF-8 output from an explicitly supplied operator process."""
    check_cancelled(cancel_event)
    if prompt is not None and messages is not None:
        raise ValueError("Conflicting worker inputs")
    data = history_frame(messages) if messages is not None else (
        None if prompt is None else prompt_bytes(prompt))
    deadline = time.monotonic() + WORKER_SECONDS
    process = subprocess.Popen(command, stdin=subprocess.DEVNULL if data is None else subprocess.PIPE,
                               stdout=subprocess.PIPE,
                               stderr=subprocess.DEVNULL, env={}, close_fds=True)
    decoder = codecs.getincrementaldecoder("utf-8")("strict")
    total = 0
    try:
        if data is not None:
            # At most 2048 bytes, below Linux PIPE_BUF; close to signal EOF.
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


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON key")
        result[key] = value
    return result


@contextmanager
def _session_endpoint(worker, *, prompt, cancel_event, request_limit=None,
                      admission_seconds=None, cancel_on_exit=False, allow_history=False):
    """Shared serial listener; prompt=None requires an explicit bounded session."""
    if prompt is not None:
        prompt_bytes(prompt)
    else:
        if type(request_limit) is not int or not 1 <= request_limit <= 32:
            raise ValueError("Request budget must be between 1 and 32")
        if type(admission_seconds) is not int or not 1 <= admission_seconds <= 300:
            raise ValueError("Admission window must be between 1 and 300 seconds")
    token = secrets.token_urlsafe(32)
    admitted = 0
    deadline = (time.monotonic() + admission_seconds
                if admission_seconds is not None else None)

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
            nonlocal admitted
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
                payload = json.loads(raw, object_pairs_hook=_unique_object)
            except (ValueError, UnicodeError, RecursionError, OSError):
                return self.reject(400)
            if not isinstance(payload, dict) or type(payload.get("stream")) is not bool:
                return self.reject(400)
            stream = payload["stream"]
            try:
                messages = payload["messages"]
                if allow_history:
                    history_frame(messages)
                    request_prompt = messages[-1]["content"]
                    expected_messages = messages
                    worker_input = messages
                else:
                    if not isinstance(messages, list) or len(messages) != 1:
                        return self.reject(400)
                    message = messages[0]
                    if not isinstance(message, dict):
                        return self.reject(400)
                    request_prompt = message["content"]
                    prompt_bytes(request_prompt)
                    expected_messages = [{"role": "user", "content": request_prompt}]
                    worker_input = request_prompt
            except (KeyError, TypeError, ValueError, UnicodeError):
                return self.reject(400)
            if payload != {"model": MODEL, "messages": expected_messages,
                           "stream": stream} or (prompt is not None and request_prompt != prompt):
                return self.reject(400)

            if cancel_event is not None and cancel_event.is_set():
                return self.reject(409)
            if deadline is not None and time.monotonic() >= deadline:
                return self.reject(410)
            if request_limit is not None and admitted >= request_limit:
                return self.reject(429)
            admitted += 1
            started = False
            chunks = []
            total = 0
            try:
                iterator = iter(worker(worker_input))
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
            if cancel_on_exit:
                cancel_event.set()
            server.shutdown()
            thread.join()


@contextmanager
def qualification_endpoint(worker, *, prompt=PROMPT, cancel_event=None):
    """Preserve the fixed, operator-selected qualification request contract."""
    prompt_bytes(prompt)
    with _session_endpoint(lambda _: worker(), prompt=prompt,
                           cancel_event=cancel_event) as session:
        yield session


@contextmanager
def local_chat_session(command, *, request_limit, admission_seconds, cancel_event=None, allow_history=False):
    """Explicit serial, stateless chat session with a bounded admission window.

    The operator supplies an already qualified command; the client can supply only
    text to stdin. Each admitted request gets an independent process. Failed or
    cancelled admitted requests still consume budget. Closing the session cancels
    further work. Optional explicit history requires the reviewed framed worker.
    No implicit history, tools, model routing, or remote listener.
    """
    if isinstance(command, (str, bytes)) or not isinstance(command, (tuple, list)) or not command:
        raise ValueError("Explicit operator command vector required")
    if any(not isinstance(part, str) or not part for part in command):
        raise ValueError("Invalid operator command vector")
    if type(allow_history) is not bool:
        raise ValueError("Explicit history mode must be boolean")
    command = tuple(command)
    event = cancel_event if cancel_event is not None else threading.Event()
    def worker(value):
        if allow_history:
            return worker_chunks(command, messages=value, cancel_event=event)
        return worker_chunks(command, prompt=value, cancel_event=event)
    with _session_endpoint(worker, prompt=None, cancel_event=event,
                           request_limit=request_limit, admission_seconds=admission_seconds,
                           cancel_on_exit=True, allow_history=allow_history) as session:
        yield session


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
