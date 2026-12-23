"""Bounded, operator-configured local chat transport; no cloud fallback."""
from dataclasses import dataclass
import http.client
import ipaddress
import json
import math
import socket
import time
from urllib.parse import urlsplit

MAX_PROMPT_BYTES = 32768
MAX_RESPONSE_BYTES = 1048576
MAX_CONTEXT_TURNS = 8
MAX_STREAM_LINE_BYTES = 65536
MAX_STREAM_EVENTS = 8192
MAX_TRANSPORT_SECONDS = 300
SOCKET_IDLE_SECONDS = 30

class GatewayError(RuntimeError):
    """Sanitized gateway failure."""

class TransportDeadlineExceeded(GatewayError):
    """The local completion transport exhausted its absolute time budget."""


def _remaining(deadline, idle=SOCKET_IDLE_SECONDS):
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise TransportDeadlineExceeded("Local model transport deadline exceeded")
    return min(idle, remaining)


class _DeadlineSocket(socket.socket):
    """Recompute remaining time on every raw I/O, including buffered reads."""

    def __init__(self, family, deadline, idle=SOCKET_IDLE_SECONDS):
        super().__init__(family, socket.SOCK_STREAM)
        self.deadline = deadline
        self.idle = idle

    def connect(self, address):
        self.settimeout(_remaining(self.deadline))
        return super().connect(address)

    def sendall(self, data, flags=0):
        self.settimeout(_remaining(self.deadline))
        return super().sendall(data, flags)

    def recv_into(self, buffer, nbytes=0, flags=0):
        self.settimeout(_remaining(self.deadline, self.idle))
        return super().recv_into(buffer, nbytes, flags)


class _DeadlineConnection(http.client.HTTPConnection):
    """Use the standard HTTP parser over an explicitly numeric local socket."""

    def __init__(self, host, port, deadline, idle=SOCKET_IDLE_SECONDS):
        super().__init__(host, port, timeout=SOCKET_IDLE_SECONDS)
        self.deadline = deadline
        self.idle = idle

    def connect(self):
        # LocalEndpoint has already validated the address and port.
        family = socket.AF_INET6 if ipaddress.ip_address(self.host).version == 6 else socket.AF_INET
        sock = _DeadlineSocket(family, self.deadline, self.idle)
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

    def chat_patiently(self, model: str, prompt: str) -> str:
        """Wait up to the transport limit for a server that is silent while it works.

        Without streaming, a slow machine sends nothing until the whole answer is
        ready. Only waiting for the answer is longer; connecting and sending are not.
        """
        return self.chat_until(model, prompt, deadline=time.monotonic() + MAX_TRANSPORT_SECONDS,
                               idle=MAX_TRANSPORT_SECONDS)

    def chat_until(self, model: str, prompt: str, *, deadline, idle=SOCKET_IDLE_SECONDS) -> str:
        """Use a trusted caller's absolute monotonic deadline, never reset it."""
        now = time.monotonic()
        if (type(deadline) not in (int, float)
                or not deadline <= now + MAX_TRANSPORT_SECONDS
                or (type(deadline) is float and not math.isfinite(deadline))):
            raise GatewayError("Invalid local transport deadline")
        if deadline <= now:
            raise TransportDeadlineExceeded("Local model transport deadline exceeded")
        payload = self._payload(model, prompt, (), stream=False)
        return self._complete(payload, deadline=deadline, idle=idle)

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
    def _complete(self, payload, *, deadline=None, idle=SOCKET_IDLE_SECONDS):
        c = (http.client.HTTPConnection(self._endpoint.host, self._endpoint.port, timeout=30)
             if deadline is None else
             _DeadlineConnection(self._endpoint.host, self._endpoint.port, deadline, idle))
        r = None
        try:
            if deadline is not None:
                _remaining(deadline)
            c.request("POST", "/v1/chat/completions", body=payload,
                      headers={"Content-Type": "application/json", "Authorization": "Bearer " + self._token})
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

    def _stream(self, payload, *, deadline=None):
        c = (http.client.HTTPConnection(self._endpoint.host,self._endpoint.port,timeout=30)
             if deadline is None else
             _DeadlineConnection(self._endpoint.host,self._endpoint.port,deadline))
        r = None
        try:
            if deadline is not None:
                _remaining(deadline)
            c.request("POST","/v1/chat/completions",body=payload,
                      headers={"Content-Type":"application/json","Authorization":"Bearer "+self._token,
                               "Accept":"text/event-stream"})
            r = c.getresponse()
            if r.status != 200:
                raise GatewayError(f"Local model returned HTTP {r.status}")
            if (r.getheader("Content-Type") or "").split(";",1)[0].strip().lower() != "text/event-stream":
                raise GatewayError("Invalid model stream content type")
            total=events=0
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
                total+=len(line)
                if len(line)>MAX_STREAM_LINE_BYTES or total>MAX_RESPONSE_BYTES:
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
                events+=1
                if events>MAX_STREAM_EVENTS:
                    raise GatewayError("Local model stream exceeds event limit")
                event=b"\n".join(data)
                data=[]
                if event==b"[DONE]":
                    if not finished:
                        raise GatewayError("Local model stream missing finish reason")
                    if deadline is not None:
                        _remaining(deadline)
                    return
                obj=json.loads(event.decode("utf-8"))
                choices=obj["choices"]
                if not isinstance(choices,list) or len(choices)!=1 or finished:
                    raise GatewayError("Invalid model stream choices")
                choice=choices[0]
                if type(choice.get("index")) is not int or choice["index"]!=0:
                    raise GatewayError("Invalid model stream choice index")
                delta=choice["delta"]
                if not isinstance(delta,dict) or set(delta)-{"content","role"}:
                    raise GatewayError("Unsupported model stream delta")
                if "role" in delta and delta["role"]!="assistant":
                    raise GatewayError("Invalid model stream role")
                content=delta.get("content")
                reason=choice.get("finish_reason")
                if content is not None and not isinstance(content,str):
                    raise GatewayError("Invalid model stream text")
                if reason is not None and reason not in ("stop","length"):
                    raise GatewayError("Unsupported model stream finish reason")
                if content:
                    content.encode("utf-8")
                    if deadline is not None:
                        _remaining(deadline)
                    yield content
                if reason is not None:
                    finished=True
        except GatewayError:
            raise
        except (OSError,http.client.HTTPException,ValueError,KeyError,IndexError,TypeError,AttributeError,UnicodeError,RecursionError):
            if deadline is not None and time.monotonic() >= deadline:
                raise TransportDeadlineExceeded("Local model transport deadline exceeded") from None
            raise GatewayError("Local model stream failed") from None
        finally:
            try:
                if r is not None:
                    r.close()
            finally:
                c.close()
