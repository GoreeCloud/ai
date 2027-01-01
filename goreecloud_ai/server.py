"""The GoreeCloud AI server that a person hosts for their own apps. See docs/SERVER.md.

It sits between the apps and a model program on the same computer. It never logs or keeps
questions, answers or tokens, and it never sends a question anywhere else. What a signed-in
person saves is kept separately, see server_accounts.py.
"""
import argparse
from http.server import BaseHTTPRequestHandler, HTTPServer
import ipaddress
import json
import os
from pathlib import Path
import queue
import select
import signal
import socket
import ssl
import sys
import threading
import time
from datetime import datetime, timezone

from .account_data import AccountData, DataError, make_data_key, read_data_key
from .gateway import ContextFull, GatewayError, LocalEndpoint, ModelGateway, ModelLoading
from .server_access import AccessError, AppAccess
from .identity import Identity, ServiceKey
from .server_accounts import SIGN_IN, SLOWEST, AccountPlaces, Accounts, is_account

MAX_BODY = 512 * 1024
MAX_MESSAGES = 256
MAX_ANSWER_TOKENS = 131072
MAX_CONNECTIONS = 64
REQUEST_SECONDS = 20
SILENCE_SECONDS = 5
SEND_SECONDS = 30
GOODBYE_SECONDS = 2
ENGINE_TOKEN = "GCAI_ENGINE_TOKEN"


class Refused(Exception):
    def __init__(self, code, message, **details):
        super().__init__(message)
        self.code, self.details = code, details

    def error(self):
        return {"code": self.code, "message": str(self)} | self.details


def memory_state(file="/proc/meminfo"):
    """How much memory this computer has left. A long conversation and a large model both need it."""
    try:
        with open(file, encoding="ascii") as lines:
            found = {name: int(value.split()[0]) for name, _, value in (line.partition(":") for line in lines)}
        available = round(100 * found["MemAvailable"] / found["MemTotal"])
    except (OSError, ValueError, KeyError, IndexError, ZeroDivisionError):
        return {"state": "unknown"}
    return {"state": "critical" if available < 5 else "low" if available < 10 else "ok", "available_percent": available}


def _usage(ending):
    if ending.question is None:
        return {}
    return {"usage": {"prompt_tokens": ending.question, "completion_tokens": ending.answer,
                      "total_tokens": ending.question + ending.answer}}


def _unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("Duplicate key")
    return result


def read_question(body, models):
    """Check a chat request completely. Anything this server does not support is refused, never ignored."""
    try:
        question = json.loads(body.decode("utf-8"), object_pairs_hook=_unique)
    except (ValueError, RecursionError):
        raise Refused(400, "The request is not valid JSON") from None
    if not isinstance(question, dict):
        raise Refused(400, "The request must be a JSON object")
    unknown = sorted(set(question) - {"model", "messages", "stream", "max_tokens"})
    if unknown:
        raise Refused(400, "This server supports only model, messages, stream and max_tokens")
    model = question.get("model", models[0])
    if model not in models:
        raise Refused(404, "This server does not offer that model")
    stream = question.get("stream", False)
    if type(stream) is not bool:
        raise Refused(400, "stream must be true or false")
    limit = question.get("max_tokens")
    if limit is not None and (type(limit) is not int or not 1 <= limit <= MAX_ANSWER_TOKENS):
        raise Refused(400, f"max_tokens must be 1 to {MAX_ANSWER_TOKENS}")
    messages = question.get("messages")
    if not isinstance(messages, list) or not 1 <= len(messages) <= MAX_MESSAGES:
        raise Refused(400, f"Send 1 to {MAX_MESSAGES} messages")
    for place, message in enumerate(messages):
        if (not isinstance(message, dict) or set(message) != {"role", "content"}
                or not isinstance(message["content"], str) or not message["content"].strip()):
            raise Refused(400, "Each message needs a role and text")
        if message["role"] not in ("user", "assistant") and not (message["role"] == "system" and place == 0):
            raise Refused(400, "Roles are user and assistant, and system for the first message only")
    if messages[-1]["role"] != "user":
        raise Refused(400, "The last message must come from the user")
    try:
        json.dumps(messages, ensure_ascii=False).encode("utf-8")
    except UnicodeError:
        raise Refused(400, "The text contains invalid characters") from None
    return model, messages, stream, limit


class Answer:
    """Reads one answer in the background, so the server can notice an app that has gone or lost its access."""

    def __init__(self, gateway, model, messages, limit):
        self._gateway = gateway
        self._parts = queue.SimpleQueue()  # The gateway limits the length of an answer.
        self._thread = threading.Thread(target=self._read, args=(model, messages, limit), daemon=True)
        self._thread.start()

    def _read(self, model, messages, limit):
        try:
            stream = self._gateway.stream_messages(model, messages, max_tokens=limit)
            while True:
                try:
                    self._parts.put(("text", next(stream)))
                except StopIteration as end:
                    self._parts.put(("end", end.value))
                    return
        except ContextFull as full:
            self._parts.put(("full", full))
        except ModelLoading:
            self._parts.put(("loading", None))
        except GatewayError as problem:
            self._parts.put(("failed", str(problem)))
        except Exception as mistake:  # Only its kind. Its text could contain part of a question.
            self._parts.put(("failed", f"internal error ({type(mistake).__name__})"))

    def next(self, seconds):
        """The next part, or None after this many seconds without one."""
        try:
            return self._parts.get(timeout=seconds)
        except queue.Empty:
            return None

    def close(self):
        self._gateway.stop()
        self._thread.join()


class Handler(AccountPlaces, BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def version_string(self):
        return "GoreeCloud AI"

    def log_message(self, *args):
        pass  # Addresses, questions and tokens are nobody's business.

    # A request must arrive completely within REQUEST_SECONDS, however slowly its pieces trickle in.
    def handle(self):
        self._wait_for_request(REQUEST_SECONDS)
        try:
            if isinstance(self.connection, ssl.SSLSocket):
                self.connection.do_handshake()
            self.handle_one_request()
        except (OSError, ValueError):
            pass  # The app has gone, or it did not speak the same language.
        finally:
            self._timer.cancel()

    def _wait_for_request(self, seconds):
        self._timer = threading.Timer(seconds, self._too_slow)
        self._timer.daemon = True
        self._timer.start()

    def _more_time(self, length):
        """Only for a person who is signed in: something large may take longer to arrive."""
        self._timer.cancel()
        self._wait_for_request(REQUEST_SECONDS + length / SLOWEST)

    def _too_slow(self):
        try:
            socket.socket.shutdown(self.connection, socket.SHUT_RDWR)
        except OSError:
            pass

    def _arrived(self):
        self._timer.cancel()
        self.connection.settimeout(SEND_SECONDS)

    def send_error(self, code, message=None, explain=None):
        # Python's own refusals, such as an unknown method or a header that is too long.
        self._refuse(Refused(code, "This request is not supported"))

    def _head(self, code, kind, length=None):
        self.close_connection = True
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Connection", "close")
        if length is not None:
            self.send_header("Content-Length", str(length))
        elif self.request_version != "HTTP/1.0":
            self.send_header("Transfer-Encoding", "chunked")
        if code == 401:
            self.send_header("WWW-Authenticate", "Bearer")
        if code == 503:
            self.send_header("Retry-After", "5")
        self.end_headers()

    def _json(self, code, value):
        body = json.dumps(value).encode("ascii")
        self._head(code, "application/json", len(body))
        if self.command != "HEAD":
            self.wfile.write(body)

    def _refuse(self, refused):
        self._json(refused.code, {"error": refused.error()})

    def _bearer(self):
        sent = self.headers.get_all("Authorization", [])
        scheme, _, token = (sent[0] if len(sent) == 1 else "").partition(" ")
        return token if scheme.lower() == "bearer" else ""

    def _app(self):
        token = self._bearer()
        app = self.server.access.find(token)
        if app is None:
            raise Refused(401, "This access token is wrong, expired or removed")
        self._token = token
        return app

    def do_GET(self):
        if self.path == SIGN_IN and self.server.accounts is not None and self.server.accounts.issuer is not None:
            return self._where_to_sign_in()
        self._answer({"/v1/key": self._key, "/v1/models": self._models, "/v1/status": self._status})

    def do_POST(self):
        self._answer({"/v1/chat/completions": self._chat})

    def do_PUT(self):
        if self.server.accounts is None or not is_account(self.path):
            return self.send_error(501)
        self._answer({})

    def _answer(self, places):
        try:
            if self.server.accounts is not None and is_account(self.path):
                return self._account(Refused)
            # Strangers learn nothing, not even which addresses exist.
            app = self._app()
            action = places.get(self.path)
            if action is None:
                raise Refused(404, "This address does not exist")
            action(app)
        except Refused as refused:
            self._refuse(refused)
        except AccessError as problem:
            print(f"GoreeCloud AI server: {problem}", file=sys.stderr, flush=True)
            self._refuse(Refused(500, "The server cannot check access right now"))

    def _key(self, app):
        self._arrived()
        expires = None if app.expires is None else datetime.fromtimestamp(app.expires, timezone.utc).isoformat()
        self._json(200, {"data": {"service": "goreecloud-ai", "api": 1, "label": app.name, "expires_at": expires}})

    def _models(self, app):
        self._arrived()
        try:
            sizes = self.server.gateway().context_sizes(self.server.models) if self.server.models else {}
        except GatewayError as problem:  # The list itself does not depend on the model program.
            print(f"GoreeCloud AI server: {problem}", file=sys.stderr, flush=True)
            sizes = {}
        self._json(200, {"object": "list", "data": [
            {"id": name, "object": "model", "context_length": sizes.get(name)} for name in self.server.models]})

    def _status(self, app):
        self._arrived()
        self._json(200, {"data": {"memory": memory_state()}})

    def _length(self, limit):
        lengths = self.headers.get_all("Content-Length", [])
        if self.headers.get("Transfer-Encoding") is not None or len(lengths) != 1:
            raise Refused(411, "Send the length of the request")
        if not (lengths[0].isascii() and lengths[0].isdigit()) or len(lengths[0]) > 12:
            raise Refused(400, "The length of the request is not a number")
        if int(lengths[0]) > limit:
            raise Refused(413, f"A request may be {limit // 1024} KB")
        return int(lengths[0])

    def _body(self, limit=MAX_BODY):
        length = self._length(limit)
        if (self.headers.get_content_type() != "application/json"
                or (self.headers.get_content_charset() or "utf-8") != "utf-8"):
            raise Refused(415, "Send JSON")
        body = self.rfile.read(length)
        if len(body) != length:
            raise Refused(400, "The request is incomplete")
        return body

    def _chat(self, app):
        if not self.server.models:
            raise Refused(503, "This server has no AI model", type="no_model")
        model, messages, stream, limit = read_question(self._body(), self.server.models)
        self._arrived()
        if not self.server.answers.acquire(blocking=False):
            raise Refused(503, "The server is busy with other questions")
        try:
            answer = Answer(self.server.gateway(), model, messages, limit)
            try:
                (self._stream if stream else self._whole)(answer, model)
            finally:
                answer.close()
        finally:
            self.server.answers.release()

    def _parts(self, answer):
        """Yield the parts of an answer, and None now and then while the model is silent."""
        checked = time.monotonic()
        while True:
            part = answer.next(SILENCE_SECONDS)
            # After its question an app has nothing more to send, so anything readable means that it has gone.
            if select.select([self.connection], [], [], 0)[0]:
                raise ConnectionError
            if time.monotonic() - checked >= SILENCE_SECONDS:
                if self.server.access.find(self._token) is None:
                    raise Refused(401, "This app's access was removed")
                checked = time.monotonic()
            if part is not None and part[0] == "failed":
                print(f"GoreeCloud AI server: {part[1]}", file=sys.stderr, flush=True)
                raise Refused(502, "The model did not finish its answer")
            if part is not None and part[0] == "loading":
                raise Refused(503, "The model is still loading. Try again in a moment", type="model_loading")
            if part is not None and part[0] == "full":
                raise Refused(400, "This conversation is longer than the model can keep in view",
                              type="context_full", used=part[1].used, size=part[1].size)
            yield part
            if part is not None and part[0] == "end":
                return

    def _whole(self, answer, model):
        text = []
        for part in self._parts(answer):
            if part is None:
                continue
            kind, value = part
            if kind == "end":
                return self._json(200, {"object": "chat.completion", "model": model, "choices": [
                    {"index": 0, "message": {"role": "assistant", "content": "".join(text)},
                     "finish_reason": value.reason}]} | _usage(value))
            text.append(value)

    def _stream(self, answer, model):
        started = False
        try:
            for part in self._parts(answer):
                if not started:
                    self._head(200, "text/event-stream")
                    started = True
                if part is None:
                    self._send(b": waiting\n\n")
                    continue
                kind, value = part
                delta, reason, usage = (({"content": value}, None, {}) if kind == "text" else
                                        ({}, value.reason, _usage(value)))
                self._event({"object": "chat.completion.chunk", "model": model,
                             "choices": [{"index": 0, "delta": delta, "finish_reason": reason}]} | usage)
                if kind == "end":
                    self._send(b"data: [DONE]\n\n")
        except (Refused, AccessError) as problem:
            if not started:
                raise
            # Too late for an error code. Without [DONE], the app knows that the answer is incomplete.
            if not isinstance(problem, Refused):
                problem = Refused(500, "The server cannot check access right now")
            self._event({"error": problem.error()})
        self._send(b"")

    def _event(self, value):
        self._send(b"data: " + json.dumps(value).encode("ascii") + b"\n\n")

    def _send(self, data):
        """One piece of a stream. An empty piece ends it."""
        if self.request_version != "HTTP/1.0":
            data = b"%x\r\n%b\r\n" % (len(data), data)
        self.wfile.write(data)


class Server(HTTPServer):
    request_queue_size = 64

    def __init__(self, address, *, access, engine=None, engine_token="", models=(), tls=None, answers=2, accounts=None,
                 encrypted_in_front=False):
        ip = ipaddress.ip_address(address[0])
        if tls is None and not ip.is_loopback and not encrypted_in_front:
            raise AccessError("Other devices can connect only with encryption. Add a certificate and its private key")
        if engine is None and (models or accounts is None):
            raise AccessError("Name a model program and its models, or set up accounts")
        if engine is not None and (not models or len(set(models)) != len(models)
                or not all(isinstance(m, str) and 1 <= len(m) <= 256 and m == m.strip() and m.isprintable() for m in models)):
            raise AccessError("Name at least one model, each only once")
        if type(answers) is not int or not 1 <= answers <= 32:
            raise AccessError("Choose 1 to 32 answers at the same time")
        if engine is not None:
            LocalEndpoint.parse(engine)
            self.gateway = lambda: ModelGateway(engine, engine_token)
            self.gateway()  # Refuses a missing or invalid token now, not at the first question.
        self.access, self.models, self.tls, self.accounts = access, tuple(models), tls, accounts
        self.encrypted = tls is not None or encrypted_in_front
        self.answers = threading.BoundedSemaphore(answers)
        self._connections = threading.BoundedSemaphore(MAX_CONNECTIONS)
        self.address_family = socket.AF_INET6 if ip.version == 6 else socket.AF_INET
        super().__init__(address, Handler)

    def server_bind(self):
        # HTTPServer would look the computer's name up on the network here.
        self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.socket.bind(self.server_address)
        self.server_address = self.socket.getsockname()
        self.server_name, self.server_port = self.server_address[:2]

    def process_request(self, request, client_address):
        if not self._connections.acquire(blocking=False):
            return self.shutdown_request(request)
        try:
            threading.Thread(target=self._serve, args=(request, client_address), daemon=True).start()
        except BaseException:
            self._connections.release()
            raise

    def _serve(self, request, client_address):
        try:
            request.settimeout(REQUEST_SECONDS)
            if self.tls is not None:
                # The handshake itself happens in the handler, so a slow app cannot hold up the others.
                request = self.tls.wrap_socket(request, server_side=True, do_handshake_on_connect=False)
            self.finish_request(request, client_address)
        except OSError:
            pass
        except Exception as mistake:
            # Only the kind of mistake. Its text could contain part of a question.
            print(f"GoreeCloud AI server: internal error ({type(mistake).__name__})", file=sys.stderr, flush=True)
        finally:
            self._finish(request)
            self._connections.release()

    def _finish(self, request):
        """Say goodbye and take what the app is still sending. Otherwise the network could drop our last answer."""
        try:
            request.shutdown(socket.SHUT_WR)
            end = time.monotonic() + GOODBYE_SECONDS
            while (left := end - time.monotonic()) > 0:
                request.settimeout(left)
                if not request.recv(65536):
                    break
        except (OSError, ValueError):
            pass
        self.close_request(request)


def tls_context(certificate, private_key):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    try:
        # Without a password function, Python would stop and ask for one on the terminal.
        context.load_cert_chain(certificate, private_key, password=lambda: "")
    except (OSError, ValueError):
        raise AccessError("The certificate or its private key cannot be used") from None
    return context


def _address(value):
    try:
        host, _, port = value.rpartition(":")
        if not (port.isascii() and port.isdigit() and int(port) <= 65535):
            raise ValueError
        return str(ipaddress.ip_address(host.removeprefix("[").removesuffix("]"))), int(port)
    except ValueError:
        raise argparse.ArgumentTypeError("use a numeric address and port, such as 127.0.0.1:8480") from None


def _day(value):
    return "never" if value is None else datetime.fromtimestamp(value, timezone.utc).date().isoformat()


def _accounts(a):
    """The accounts, when the person who runs the server asked for them completely. Half a setting stops the start."""
    given = [a.data_key, a.identity, a.identity_key]
    if all(one is None for one in given + [a.identity_authority, a.identity_connect]):
        return None
    if any(one is None for one in given):
        raise DataError("Accounts need --data-key, --identity and --identity-key together")
    if not 0.001 <= a.room <= 100_000:
        raise DataError("Give each account room for 0.001 to 100000 GB")
    data = AccountData(a.state_dir, read_data_key(a.data_key), room=int(a.room * 1_000_000_000))
    who = Identity(a.identity, ServiceKey.read(a.identity_key), authority=a.identity_authority, connect=a.identity_connect)

    def tidy():
        while True:
            try:
                data.tidy()
            except DataError as problem:
                print(f"GoreeCloud AI server: {problem}", file=sys.stderr, flush=True)
            time.sleep(6 * 3600)

    threading.Thread(target=tidy, daemon=True).start()
    return Accounts(data, who, who.issuer)


def main(argv=None):
    parser = argparse.ArgumentParser(prog="goreecloud_ai server", description="Host GoreeCloud AI for your own apps")
    parser.add_argument("--state-dir", type=Path, required=True, help="private folder for the list of apps")
    commands = parser.add_subparsers(dest="command", required=True)
    add = commands.add_parser("add-app", help="give an app access and show its token once")
    add.add_argument("name")
    add.add_argument("--days", type=int, help="end the access after this many days")
    commands.add_parser("remove-app", help="end an app's access at once").add_argument("name")
    commands.add_parser("apps", help="list the apps that have access")
    commands.add_parser("make-data-key", help="write the key that locks the accounts. Keep a copy somewhere else").add_argument("file", type=Path)
    commands.add_parser("make-identity-key", help="write the key with which this server signs in to Identity, and show its public half").add_argument("file", type=Path)
    for name, about in (("accounts", "list the accounts and how much they use. Never their contents"),
                        ("check-accounts", "open everything once and find damage"),
                        ("copy-accounts", "make a complete copy for a backup, also while the server runs"),
                        ("remove-account", "delete one account with everything in it")):
        one = commands.add_parser(name, help=about)
        one.add_argument("--data-key", type=Path, required=True, help="the file from make-data-key")
        if name == "copy-accounts":
            one.add_argument("target", type=Path, help="a new folder")
        if name == "remove-account":
            one.add_argument("account", help="its id from the list")
            one.add_argument("--yes", action="store_true", required=True, help="there is no way back")
    run = commands.add_parser("run", help="start the server")
    run.add_argument("--listen", type=_address, default=("127.0.0.1", 8480), help="address and port (default 127.0.0.1:8480)")
    run.add_argument("--certificate", help="needed when other devices connect directly")
    run.add_argument("--private-key")
    run.add_argument("--encrypted-in-front", action="store_true",
                     help="a web server in front takes care of encryption, and nobody else can reach this address")
    run.add_argument("--engine", help="model program on this computer, such as http://127.0.0.1:8080. Leave it out for a server that only keeps accounts")
    run.add_argument("--model", action="append", default=[], help="model to offer. Repeat for more; the first is the default")
    run.add_argument("--answers", type=int, default=2, help="answers at the same time (default 2)")
    people = run.add_argument_group("accounts", "keep what signed-in people have. Give the first three together, or none")
    people.add_argument("--data-key", type=Path, help="the file from make-data-key")
    people.add_argument("--identity", metavar="ADDRESS", help="exact address of GoreeCloud Identity, such as https://identity.example/realms/family")
    people.add_argument("--identity-key", type=Path, help="the file from make-identity-key")
    people.add_argument("--identity-authority", type=Path, help="certificate of the authority of a private Identity")
    people.add_argument("--identity-connect", metavar="IP:PORT", help="reach Identity here, inside a private network")
    people.add_argument("--room", type=float, default=20, metavar="GB", help="room for each account (default 20)")
    a = parser.parse_args(argv)
    try:
        if a.command == "make-data-key":
            make_data_key(a.file)
            print("Written. Without this file nobody can open the accounts, so keep a copy somewhere else.")
            return 0
        if a.command == "make-identity-key":
            print(json.dumps({"keys": [ServiceKey.make(a.file).public]}, indent=2))
            return 0
        if a.command.endswith(("accounts", "remove-account")):
            data = AccountData(a.state_dir, read_data_key(a.data_key))
            if a.command == "accounts":
                for name, issuer, subject, created, used in data.people():
                    print(f"{name}\t{issuer}\t{subject}\tsince {_day(created)}\t{used / 1_000_000:.1f} MB")
            elif a.command == "check-accounts":
                records, files = data.check()
                print(f"All good: {records} things and {files} files.")
            elif a.command == "copy-accounts":
                data.copy_to(a.target)
                print("Copied. It opens only with the same data key.")
            else:
                data.remove(a.account)
                print("Removed.")
            return 0
        access = AppAccess(a.state_dir)
        if a.command == "add-app":
            token = access.add(a.name, days=a.days)
            print("Enter this access token in the app. It is not shown again.", file=sys.stderr)
            print(token)
        elif a.command == "remove-app":
            access.remove(a.name)
            print("Access removed.")
        elif a.command == "apps":
            for app in access.list():
                print(f"{app.name}\tadded {_day(app.created)}\tends {_day(app.expires)}\tlast used {_day(app.last_used)}")
        else:
            if (a.certificate is None) != (a.private_key is None):
                raise AccessError("Give both the certificate and its private key")
            if (a.engine is None) != (not a.model):
                raise AccessError("Give both the model program and at least one model")
            access.list()  # A folder that is not private stops the start, not the first request.
            tls = tls_context(a.certificate, a.private_key) if a.certificate else None
            accounts = _accounts(a)
            with Server(a.listen, access=access, engine=a.engine, engine_token=os.environ.pop(ENGINE_TOKEN, ""),
                        models=a.model, tls=tls, answers=a.answers, accounts=accounts,
                        encrypted_in_front=a.encrypted_in_front) as server:
                signal.signal(signal.SIGTERM, lambda *_: threading.Thread(target=server.shutdown).start())
                host = f"[{server.server_name}]" if ":" in server.server_name else server.server_name
                print(f"GoreeCloud AI server is ready at {'https' if tls else 'http'}://{host}:{server.server_port}",
                      file=sys.stderr, flush=True)
                try:
                    server.serve_forever()
                except KeyboardInterrupt:
                    pass
        return 0
    except (AccessError, DataError, GatewayError) as problem:
        print(f"GoreeCloud AI server: {problem}", file=sys.stderr)
        return 1
    except OSError as problem:
        print(f"GoreeCloud AI server: cannot start ({problem.strerror})", file=sys.stderr)
        return 1
