"""Local tools over the Model Context Protocol, revision 2026-07-28.

One operator-chosen program is started for one session and spoken to over its
standard streams. Everything it sends is untrusted data. This module makes no
decision about consent; a caller must have it before opening a session.
"""
import json
import os
import re
import selectors
import signal
import subprocess
import time
from dataclasses import dataclass

VERSION = "2026-07-28"
_META = "io.modelcontextprotocol/"
_MAX_LINE = 1024 * 1024
_MAX_TOOLS = 32
_NAME = re.compile(r"[A-Za-z0-9_.-]{1,128}\Z")


class McpError(RuntimeError):
    """The server is missing, incompatible or misbehaving."""


@dataclass(frozen=True)
class Tool:
    name: str
    title: str
    description: str
    input_schema: dict


@dataclass(frozen=True)
class ToolResult:
    text: str
    structured: object
    is_error: bool


def _unique(pairs):
    out = {}
    for key, value in pairs:
        if key in out:
            raise ValueError("duplicate name")
        out[key] = value
    return out


def _text(value, limit):
    if not isinstance(value, str) or len(value) > limit:
        raise McpError("The tool server sent an unusable description")
    return value


class McpSession:
    """Use as a context manager. Requests are sent one at a time."""

    def __init__(self, command, *, timeout=30.0, client=("goreecloud-ai", "0"), environment=None):
        if (not isinstance(command, (list, tuple)) or not command or len(command) > 64
                or not all(isinstance(x, str) and x and "\0" not in x for x in command)
                or not os.path.isabs(command[0])):
            raise McpError("A tool server needs an absolute program path and plain arguments")
        if not isinstance(timeout, (int, float)) or not 0 < timeout <= 300:
            raise McpError("Invalid timeout")
        self._timeout = timeout
        self._next = 0
        self._buffer = b""
        self._closed = False
        self._meta = {_META + "protocolVersion": VERSION, _META + "clientCapabilities": {},
                      _META + "clientInfo": {"name": client[0], "version": client[1]}}
        try:
            # No shell, and none of this process's environment, which may hold tokens.
            self._process = subprocess.Popen(
                list(command), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                env=dict(environment or {}), cwd="/", close_fds=True, start_new_session=True)
        except OSError:
            raise McpError("The tool server could not be started") from None
        os.set_blocking(self._process.stdout.fileno(), False)
        os.set_blocking(self._process.stdin.fileno(), False)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        if self._closed:
            return
        self._closed = True
        process = self._process
        for stream in (process.stdin, process.stdout):
            try:
                stream.close()
            except OSError:
                pass
        if self._ended(2) is False:
            self._signal(signal.SIGTERM)
        # Then force an end to the server, and to anything it started and left
        # running. The server is not collected until after this, so its group
        # number is still its own.
        if self._ended(2) is not None:
            self._signal(signal.SIGKILL)
        try:
            process.wait(2)
        except subprocess.TimeoutExpired:
            pass

    def _ended(self, seconds):
        """Wait for the server to end without collecting it. None if already collected."""
        until = time.monotonic() + seconds
        while True:
            try:
                if os.waitid(os.P_PID, self._process.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT):
                    return True
            except ChildProcessError:
                return None
            if time.monotonic() >= until:
                return False
            time.sleep(0.01)

    def _signal(self, number):
        try:
            os.killpg(self._process.pid, number)
        except OSError:
            pass

    def _send(self, message, deadline):
        data = json.dumps(message, separators=(",", ":"), allow_nan=False).encode() + b"\n"
        with selectors.DefaultSelector() as ready:
            ready.register(self._process.stdin, selectors.EVENT_WRITE)
            while data:
                left = deadline - time.monotonic()
                if left <= 0 or not ready.select(left):
                    raise McpError("The tool server did not respond in time")
                try:
                    data = data[os.write(self._process.stdin.fileno(), data):]
                except BlockingIOError:
                    continue
                except OSError:
                    raise McpError("The tool server stopped") from None

    def _line(self, deadline):
        with selectors.DefaultSelector() as ready:
            ready.register(self._process.stdout, selectors.EVENT_READ)
            while b"\n" not in self._buffer:
                if len(self._buffer) > _MAX_LINE:
                    raise McpError("The tool server sent too much")
                left = deadline - time.monotonic()
                if left <= 0 or not ready.select(left):
                    raise McpError("The tool server did not respond in time")
                try:
                    part = os.read(self._process.stdout.fileno(), 65536)
                except BlockingIOError:
                    continue
                if not part:
                    raise McpError("The tool server stopped")
                self._buffer += part
        line, self._buffer = self._buffer.split(b"\n", 1)
        if len(line) > _MAX_LINE:
            raise McpError("The tool server sent too much")
        return line

    def _request(self, method, **params):
        if self._closed:
            raise McpError("The tool session has ended")
        self._next += 1
        number, deadline = self._next, time.monotonic() + self._timeout
        params["_meta"] = self._meta
        try:
            self._send({"jsonrpc": "2.0", "id": number, "method": method, "params": params}, deadline)
            while True:
                try:
                    reply = json.loads(self._line(deadline).decode("utf-8", "strict"), object_pairs_hook=_unique)
                    # Refuse what cannot be stored or sent on: NaN, infinity,
                    # half characters and nesting that is too deep.
                    json.dumps(reply, ensure_ascii=False, allow_nan=False).encode()
                except (ValueError, RecursionError):
                    raise McpError("The tool server sent an invalid message") from None
                if not isinstance(reply, dict) or reply.get("jsonrpc") != "2.0":
                    raise McpError("The tool server sent an invalid message")
                if "method" in reply:
                    if "id" in reply:
                        raise McpError("The tool server tried to make a request")
                    continue  # A notification we did not ask for.
                if type(reply.get("id")) is not int or reply["id"] != number or ("result" in reply) == ("error" in reply):
                    raise McpError("The tool server sent an unexpected answer")
                break
        except McpError:
            self.close()  # The stream can no longer be trusted.
            raise
        if "error" in reply:
            code = reply["error"].get("code") if isinstance(reply["error"], dict) else None
            if code == -32022:
                raise McpError("The tool server does not support MCP " + VERSION)
            raise McpError("The tool server refused the request")
        result = reply["result"]
        # Older revisions leave resultType out. This client speaks only one.
        if not isinstance(result, dict) or result.get("resultType") != "complete":
            raise McpError("The tool server needs something this client does not offer")
        return result

    def discover(self):
        """Return the server's own usage note. It is untrusted text."""
        result = self._request("server/discover")
        versions = result.get("supportedVersions")
        if not isinstance(versions, list) or VERSION not in versions:
            raise McpError("The tool server does not support MCP " + VERSION)
        if not isinstance(result.get("capabilities"), dict) or not isinstance(result["capabilities"].get("tools"), dict):
            raise McpError("The tool server offers no tools")
        return _text(result.get("instructions", ""), 4096)

    def tools(self):
        result = self._request("tools/list")
        rows = result.get("tools")
        if not isinstance(rows, list) or len(rows) > _MAX_TOOLS or result.get("nextCursor") is not None:
            raise McpError("The tool server offers too many tools")
        out, seen = [], set()
        for row in rows:
            if (not isinstance(row, dict) or not isinstance(row.get("name"), str) or not _NAME.match(row["name"])
                    or row["name"] in seen or not isinstance(row.get("inputSchema"), dict)
                    or row["inputSchema"].get("type") != "object" or len(json.dumps(row["inputSchema"])) > 16384):
                raise McpError("The tool server sent an unusable tool")
            seen.add(row["name"])
            out.append(Tool(row["name"], _text(row.get("title", row["name"]), 256),
                            _text(row.get("description", ""), 4096), row["inputSchema"]))
        return out

    def call(self, name, arguments):
        if not isinstance(name, str) or not _NAME.match(name) or not isinstance(arguments, dict):
            raise McpError("Invalid tool call")
        result = self._request("tools/call", name=name, arguments=arguments)
        content = result.get("content")
        if not isinstance(content, list) or not isinstance(result.get("isError", False), bool):
            raise McpError("The tool server sent an invalid result")
        parts = []
        for item in content:
            if not isinstance(item, dict) or item.get("type") != "text" or not isinstance(item.get("text"), str):
                raise McpError("The tool server sent something other than text")
            parts.append(item["text"])
        return ToolResult("\n".join(parts), result.get("structuredContent"), result.get("isError", False))
