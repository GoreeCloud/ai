"""Bounded, operator-configured local chat transport; no cloud fallback.

Limits on the length, time and cost of an answer are for paid models. A model on this
computer costs nothing per word, so it may think and write as long as it needs. A person
ends it with Stop. What stays bounded is memory, and a server that sends nothing useful.
"""
from dataclasses import dataclass
import http.client
import ipaddress
import json
import math
import socket
from threading import Lock
import time
from urllib.parse import urlsplit

MAX_PROMPT_BYTES = 32768
# Memory for one answer: about 250,000 tokens, more than local models write.
MAX_RESPONSE_BYTES = 1048576
MAX_CONTEXT_TURNS = 8
MAX_STREAM_LINE_BYTES = 65536
# Lines in a row without a word of the answer. Every word starts the count again.
MAX_QUIET_LINES = 8192
MAX_TRANSPORT_SECONDS = 300
# Where model programs put a model's thinking: llama.cpp and vLLM. It shows that the model
# is working, but it is not part of the answer, so it is not passed on.
THINKING = {"reasoning_content", "reasoning"}
# Only for connecting and sending. A slow computer can read a question for minutes in silence.
SOCKET_IDLE_SECONDS = 30

class GatewayError(RuntimeError):
    """Sanitized gateway failure."""

class ContextFull(GatewayError):
    """The conversation needs more room than the model has."""
    def __init__(self, used, size):
        super().__init__("The conversation is longer than the model can keep in view")
        self.used, self.size = used, size


class ModelLoading(GatewayError):
    """The model program runs, but has not finished loading its model."""
    def __init__(self):
        super().__init__("The model program is still loading its model")


@dataclass(frozen=True)
class Ending:
    """Why an answer ended, and how much room it used in tokens, when the model program says so."""
    reason: str
    question: int | None = None
    answer: int | None = None


def _count(value):
    return value if type(value) is int and 0 <= value < 1 << 40 else None


def _ending(reason, event):
    usage, timings = event.get("usage"), event.get("timings")
    if isinstance(usage, dict):
        question, answer = _count(usage.get("prompt_tokens")), _count(usage.get("completion_tokens"))
    elif isinstance(timings, dict):  # llama.cpp counts what it still remembered from before separately.
        new, kept = _count(timings.get("prompt_n")), _count(timings.get("cache_n", 0))
        question = None if new is None or kept is None else new + kept
        answer = _count(timings.get("predicted_n"))
    else:
        question = answer = None
    return Ending(reason, question, answer) if question is not None and answer is not None else Ending(reason)


def _refusal(status, body):
    """Tell a full conversation and a loading model apart from every other refusal. The text itself is never passed on."""
    try:
        problem = json.loads(body)["error"]
        if status == 503 and problem["message"] == "Loading model":  # The words of llama.cpp.
            return ModelLoading()
        used, size = _count(problem["n_prompt_tokens"]), _count(problem["n_ctx"])
        if status == 400 and problem["type"] == "exceed_context_size_error" and used and size:
            return ContextFull(used, size)
    except (ValueError, KeyError, TypeError, RecursionError):
        pass
    return GatewayError(f"Local model returned HTTP {status}")


class TransportDeadlineExceeded(GatewayError):
    """The local completion transport exhausted its absolute time budget."""


def _remaining(deadline, idle=None):
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise TransportDeadlineExceeded("Local model transport deadline exceeded")
    return remaining if idle is None else min(idle, remaining)


class _DeadlineSocket(socket.socket):
    """Recompute remaining time on every raw I/O, including buffered reads."""

    def __init__(self, family, deadline):
        super().__init__(family, socket.SOCK_STREAM)
        self.deadline = deadline

    def connect(self, address):
        self.settimeout(_remaining(self.deadline, SOCKET_IDLE_SECONDS))
        return super().connect(address)

    def sendall(self, data, flags=0):
        self.settimeout(_remaining(self.deadline, SOCKET_IDLE_SECONDS))
        return super().sendall(data, flags)

    def recv_into(self, buffer, nbytes=0, flags=0):
        self.settimeout(_remaining(self.deadline))
        return super().recv_into(buffer, nbytes, flags)


class _DeadlineConnection(http.client.HTTPConnection):
    """Use the standard HTTP parser over an explicitly numeric local socket."""

    def __init__(self, host, port, deadline):
        super().__init__(host, port, timeout=SOCKET_IDLE_SECONDS)
        self.deadline = deadline

    def connect(self):
        # LocalEndpoint has already validated the address and port.
        family = socket.AF_INET6 if ipaddress.ip_address(self.host).version == 6 else socket.AF_INET
        sock = _DeadlineSocket(family, self.deadline)
        try:
            sock.connect((self.host, self.port))
        except BaseException:
            sock.close()
            raise
        self.sock = sock


@dataclass(frozen=True)
class LocalEndpoint:
    host: str
    port: int
    @classmethod
    def parse(cls, endpoint: str):
        try:
            u = urlsplit(endpoint)
            ip = ipaddress.ip_address(u.hostname or "")
            port = u.port
            if (u.scheme != "http" or not ip.is_loopback or port is None
                    or not 1 <= port <= 65535 or u.username is not None
                    or u.password is not None or u.path not in ("", "/")
                    or u.query or u.fragment):
                raise ValueError
            return cls(str(ip), port)
        except (ValueError, TypeError):
            raise GatewayError("An explicit numeric loopback HTTP endpoint and port are required") from None

class ModelGateway:
    def __init__(self, endpoint: str, token: str):
        self._endpoint = LocalEndpoint.parse(endpoint)
        if not isinstance(token, str) or not token or len(token) > 4096 or not token.isascii() or any(ord(c) < 33 or ord(c) > 126 for c in token):
            raise GatewayError("A valid operator-configured local token is required")
        self._token = token
        self._lock = Lock()
        self._socket = None
        self._stopped = False

    def stop(self):
        """End the current request now, from any thread, and refuse further ones.

        This only closes the connection. Whether the model stops working is up to its server.
        """
        with self._lock:
            self._stopped = True
            if self._socket is not None:
                try:
                    self._socket.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass  # The server was faster.

    def _sent(self, connection, *, patient):
        """The question is out. From here on only the person decides how long to wait."""
        with self._lock:
            if self._stopped:
                raise GatewayError("Local model request stopped")
            self._socket = connection.sock
            if patient:
                self._socket.settimeout(None)

    def _ended(self):
        with self._lock:
            self._socket = None

    def chat(self, model: str, prompt: str) -> str:
        return self.chat_with_history(model, prompt, ())

    def chat_with_deadline(self, model: str, prompt: str, *, seconds) -> str:
        """Opt-in direct completion with one absolute monotonic I/O budget.

        Reject late results and close client resources; no claim of provider
        cancellation, real-time scheduling, streaming or workflow-wide limits.
        """
        if (type(seconds) not in (int, float) or not 0 < seconds <= MAX_TRANSPORT_SECONDS
                or not math.isfinite(seconds)):
            raise GatewayError("Invalid local transport deadline")
        return self.chat_until(model, prompt, deadline=time.monotonic() + seconds)

    def chat_until(self, model: str, prompt: str, *, deadline) -> str:
        """Use a trusted caller's absolute monotonic deadline, never reset it."""
        now = time.monotonic()
        if (type(deadline) not in (int, float)
                or not deadline <= now + MAX_TRANSPORT_SECONDS
                or (type(deadline) is float and not math.isfinite(deadline))):
            raise GatewayError("Invalid local transport deadline")
        if deadline <= now:
            raise TransportDeadlineExceeded("Local model transport deadline exceeded")
        payload = self._payload(model, prompt, (), stream=False)
        return self._complete(payload, deadline=deadline)

    def chat_with_history(self, model: str, prompt: str, turns) -> str:
        """Replay a bounded contiguous suffix of complete user/assistant turns."""
        payload = self._payload(model, prompt, turns, stream=False)
        return self._complete(payload)

    def _payload(self, model, prompt, turns, *, stream):

        if not isinstance(model, str) or not model.strip() or len(model) > 256 or any(ord(c) < 32 for c in model):
            raise GatewayError("A valid model ID is required")
        if not isinstance(prompt, str) or not prompt.strip():
            raise GatewayError("A nonempty prompt is required")
        if not isinstance(turns, (list, tuple)) or len(turns) > MAX_CONTEXT_TURNS:
            raise GatewayError("Invalid conversation context")
        try:
            remaining = MAX_PROMPT_BYTES - len(prompt.encode("utf-8"))
            if remaining < 0:
                raise GatewayError("Prompt exceeds size limit")
            validated = []
            for pair in turns:
                if not isinstance(pair, (list, tuple)) or len(pair) != 2:
                    raise GatewayError("Invalid conversation context")
                user, assistant = pair
                if not isinstance(user, str) or not user.strip() or not isinstance(assistant, str):
                    raise GatewayError("Invalid conversation context")
                size = len(user.encode("utf-8")) + len(assistant.encode("utf-8"))
                validated.append((user, assistant, size))
            selected = []
            for user, assistant, size in reversed(validated):
                if size > remaining:
                    break
                remaining -= size
                selected.append((user, assistant))
            messages = []
            for user, assistant in reversed(selected):
                messages.extend([{"role": "user", "content": user}, {"role": "assistant", "content": assistant}])
            messages.append({"role": "user", "content": prompt})
            return json.dumps({"model": model, "messages": messages, "stream": stream}).encode("utf-8")
        except UnicodeError:
            raise GatewayError("Prompt encoding is invalid") from None
    def _complete(self, payload, *, deadline=None):
        c = (http.client.HTTPConnection(self._endpoint.host, self._endpoint.port, timeout=SOCKET_IDLE_SECONDS)
             if deadline is None else
             _DeadlineConnection(self._endpoint.host, self._endpoint.port, deadline))
        r = None
        try:
            if deadline is not None:
                _remaining(deadline)
            c.request("POST", "/v1/chat/completions", body=payload,
                      headers={"Content-Type": "application/json", "Authorization": "Bearer " + self._token})
            self._sent(c, patient=deadline is None)
            r = c.getresponse()
            if r.status != 200:
                raise GatewayError(f"Local model returned HTTP {r.status}")
            data = r.read(MAX_RESPONSE_BYTES + 1)
            if deadline is not None and r.length not in (None, 0):
                raise GatewayError("Incomplete local model response")
            if len(data) > MAX_RESPONSE_BYTES:
                raise GatewayError("Local model response exceeds size limit")
            result = json.loads(data)
            content = result["choices"][0]["message"]["content"]
            if not isinstance(content, str):
                raise GatewayError("Invalid model response")
            if deadline is not None:
                _remaining(deadline)
            return content
        except GatewayError:
            raise
        except (OSError, http.client.HTTPException, ValueError, KeyError, IndexError, TypeError, UnicodeError):
            if deadline is not None and time.monotonic() >= deadline:
                raise TransportDeadlineExceeded("Local model transport deadline exceeded") from None
            raise GatewayError("Local model request or response failed") from None
        finally:
            self._ended()
            try:
                if r is not None:
                    r.close()
            finally:
                c.close()

    def stream_chat(self, model, prompt):
        return self.stream_chat_with_history(model,prompt,())

    def stream_chat_with_deadline(self, model, prompt, *, seconds):
        return self.stream_chat_with_history_and_deadline(model, prompt, (), seconds=seconds)

    def stream_chat_with_history_and_deadline(self, model, prompt, turns, *, seconds):
        """Opt-in bounded SSE stream with a monotonic deadline starting at creation.

        The caller must close the iterator on abandonment. Paused consumer time
        counts toward the budget; no background interruption is implied.
        """
        if (type(seconds) not in (int, float) or not 0 < seconds <= MAX_TRANSPORT_SECONDS
                or not math.isfinite(seconds)):
            raise GatewayError("Invalid local transport deadline")
        deadline = time.monotonic() + seconds
        payload = self._payload(model, prompt, turns, stream=True)
        return self._stream(payload, deadline=deadline)

    def stream_chat_with_history(self, model, prompt, turns):
        """Yield text-only SSE deltas; normal exhaustion requires explicit completion.

        Close the generator when abandoning it. Already yielded text is provisional
        until the iterator finishes normally; a failure never falls back or retries.
        """
        payload = self._payload(model,prompt,turns,stream=True)
        yield from self._stream(payload)

    def stream_messages(self, model, messages, *, max_tokens=None):
        """Stream an answer to messages that the caller has already checked, such as the server.

        The generator returns an Ending: "stop", or "length" when the model reached its limit.
        """
        if not isinstance(model, str) or not model.strip():
            raise GatewayError("A valid model ID is required")
        question = {"model": model, "messages": messages, "stream": True}
        if max_tokens is not None:
            question["max_tokens"] = max_tokens
        return (yield from self._stream(json.dumps(question).encode("utf-8")))

    def context_sizes(self, names):
        """How many tokens each of these models can keep in view, for those that the model program describes.

        A program with a single model, such as llama.cpp, answers under any name but calls the model
        by its file name. When one name is asked for and one model is there, they are the same.
        """
        c = _DeadlineConnection(self._endpoint.host, self._endpoint.port, time.monotonic() + 5)
        try:
            c.request("GET", "/v1/models", headers={"Authorization": "Bearer " + self._token})
            r = c.getresponse()
            data = r.read(MAX_RESPONSE_BYTES + 1)
            if r.status == 503 and isinstance(_refusal(r.status, data), ModelLoading):
                raise ModelLoading()
            if r.status != 200 or len(data) > MAX_RESPONSE_BYTES:
                raise GatewayError("The model program did not describe its models")
            sizes = {}
            models = json.loads(data)["data"]
            for model in models:
                about = model.get("meta")
                size = _count(about.get("n_ctx") if isinstance(about, dict) else model.get("max_model_len"))
                if not size or not isinstance(model["id"], str):
                    continue
                if len(models) == len(names) == 1:
                    return {names[0]: size}
                also = model.get("aliases")
                for name in (model["id"], *(also if isinstance(also, list) else ())):
                    if name in names:
                        sizes[name] = size
            return sizes
        except GatewayError:
            raise
        except (OSError, http.client.HTTPException, ValueError, KeyError, TypeError, AttributeError, RecursionError):
            raise GatewayError("The model program did not describe its models") from None
        finally:
            c.close()

    def _stream(self, payload, *, deadline=None):
        c = (http.client.HTTPConnection(self._endpoint.host,self._endpoint.port,timeout=SOCKET_IDLE_SECONDS)
             if deadline is None else
             _DeadlineConnection(self._endpoint.host,self._endpoint.port,deadline))
        r = None
        try:
            if deadline is not None:
                _remaining(deadline)
            c.request("POST","/v1/chat/completions",body=payload,
                      headers={"Content-Type":"application/json","Authorization":"Bearer "+self._token,
                               "Accept":"text/event-stream"})
            self._sent(c, patient=deadline is None)
            r = c.getresponse()
            if r.status != 200:
                raise _refusal(r.status, r.read(MAX_STREAM_LINE_BYTES))
            if (r.getheader("Content-Type") or "").split(";",1)[0].strip().lower() != "text/event-stream":
                raise GatewayError("Invalid model stream content type")
            total=quiet=0
            data=[]
            finished=False
            while True:
                if deadline is not None:
                    _remaining(deadline)
                line=r.readline(MAX_STREAM_LINE_BYTES+1)
                if deadline is not None:
                    _remaining(deadline)
                if not line:
                    raise GatewayError("Local model stream ended without completion")
                quiet+=1
                if quiet>MAX_QUIET_LINES:
                    raise GatewayError("Local model stream sends no text")
                if len(line)>MAX_STREAM_LINE_BYTES:
                    raise GatewayError("Local model stream exceeds size limit")
                if not line.endswith(b"\n"):
                    raise GatewayError("Incomplete model stream line")
                line=line.rstrip(b"\r\n")
                if line.startswith(b":"):
                    continue
                if line.startswith(b"data:"):
                    field=line[5:]
                    data.append(field[1:] if field.startswith(b" ") else field)
                    continue
                if line:
                    raise GatewayError("Unsupported model stream field")
                if not data:
                    continue
                event=b"\n".join(data)
                data=[]
                if event==b"[DONE]":
                    if not finished:
                        raise GatewayError("Local model stream missing finish reason")
                    if deadline is not None:
                        _remaining(deadline)
                    return finished
                obj=json.loads(event.decode("utf-8"))
                choices=obj["choices"]
                if not isinstance(choices,list) or len(choices)!=1 or finished:
                    raise GatewayError("Invalid model stream choices")
                choice=choices[0]
                if type(choice.get("index")) is not int or choice["index"]!=0:
                    raise GatewayError("Invalid model stream choice index")
                delta=choice["delta"]
                if not isinstance(delta,dict) or set(delta)-{"content","role"}-THINKING:
                    raise GatewayError("Unsupported model stream delta")
                if "role" in delta and delta["role"]!="assistant":
                    raise GatewayError("Invalid model stream role")
                content=delta.get("content")
                thoughts=[delta[key] for key in THINKING & set(delta) if delta[key] is not None]
                if not all(isinstance(thought,str) for thought in thoughts):
                    raise GatewayError("Invalid model stream text")
                if any(thoughts):
                    quiet=0
                reason=choice.get("finish_reason")
                if content is not None and not isinstance(content,str):
                    raise GatewayError("Invalid model stream text")
                if reason is not None and reason not in ("stop","length"):
                    raise GatewayError("Unsupported model stream finish reason")
                if content:
                    # Only the text itself counts, not the many bytes that wrap each word.
                    total+=len(content.encode("utf-8"))
                    if total>MAX_RESPONSE_BYTES:
                        raise GatewayError("Local model stream exceeds size limit")
                    quiet=0
                    if deadline is not None:
                        _remaining(deadline)
                    yield content
                if reason is not None:
                    finished=_ending(reason,obj)
        except GatewayError:
            raise
        except (OSError,http.client.HTTPException,ValueError,KeyError,IndexError,TypeError,AttributeError,UnicodeError,RecursionError):
            if deadline is not None and time.monotonic() >= deadline:
                raise TransportDeadlineExceeded("Local model transport deadline exceeded") from None
            raise GatewayError("Local model stream failed") from None
        finally:
            self._ended()
            try:
                if r is not None:
                    r.close()
            finally:
                c.close()
