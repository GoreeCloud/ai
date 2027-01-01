"""The part of the server that apps use for a signed-in person's data. See docs/SERVER-ACCOUNTS.md."""
from dataclasses import dataclass
import json
import re
import sys
from typing import Callable
from urllib.parse import parse_qsl, urlsplit

from .account_data import MAX_FILE, AccountData, Conflict, DataError, Missing, NoRoom, NotValid, StartAgain, _unique

HOME = "/v1/account"
MAX_BODY = 4 * 1024 * 1024
SLOWEST = 16 * 1024  # A phone on a bad connection still sends this many bytes in a second.


class NotSignedIn(Exception):
    pass


class NotAllowed(Exception):
    pass


class CannotAsk(Exception):
    """Identity does not answer. That never counts as a yes."""


@dataclass(frozen=True)
class Accounts:
    """The saved data, and the question to Identity: whose token is this, and may it "read" or "write"?

    ``who`` returns the issuer and the subject, or raises NotSignedIn, NotAllowed or CannotAsk.
    """
    data: AccountData
    who: Callable[[str, str], tuple[str, str]]
    issuer: str | None = None  # Where people sign in. An app asks for it before anybody is signed in.


SIGN_IN = "/.well-known/oauth-protected-resource"  # RFC 9728


def is_account(path):
    return path == HOME or path.startswith((HOME + "/", HOME + "?"))


class AccountPlaces:
    """Added to the server's handler. An app's access token opens nothing here, and a person's token nothing else."""

    def _where_to_sign_in(self):
        """The only thing that a stranger may know: which Identity this server believes. An app cannot sign anybody in without it."""
        host = self.headers.get("Host", "")
        if not re.fullmatch(r"[A-Za-z0-9.:\[\]-]{1,255}", host):
            host = "localhost"
        self._json(200, {"resource": f"http{'s' if self.server.encrypted else ''}://{host}", "resource_name": "GoreeCloud AI",
                         "authorization_servers": [self.server.accounts.issuer], "bearer_methods_supported": ["header"],
                         "scopes_supported": ["ai.data.read", "ai.data.write"]})

    def _account(self, refused):
        try:
            token = self._bearer()
            path = urlsplit(self.path)
            place = path.path.removeprefix(HOME)
            action, right = {
                ("GET", ""): (self._account_about, "read"),
                ("GET", "/changes"): (self._account_news, "read"),
                ("POST", "/changes"): (self._account_save, "write"),
                ("POST", "/files/missing"): (self._account_missing, "read"),
            }.get((self.command, place), (None, "read"))
            digest = None
            if action is None and place.startswith("/files/"):
                digest = place.removeprefix("/files/")
                action, right = {"GET": (self._account_file, "read"), "PUT": (self._account_put, "write")}.get(self.command, (None, "read"))
            # Asked every time, so signing out works at once. Strangers learn nothing, not even which addresses exist.
            person = self.server.accounts.data.person(*self.server.accounts.who(token, right))
            if action is None:
                raise refused(404, "This address does not exist")
            query = parse_qsl(path.query, keep_blank_values=True)
            if query and action != self._account_news:
                raise refused(400, "This address takes nothing after ?")
            action(refused, person, *((digest,) if digest is not None else (query,) if action == self._account_news else ()))
        except NotSignedIn:
            raise refused(401, "Sign in again") from None
        except NotAllowed:
            raise refused(403, "This app may not do that with your account") from None
        except CannotAsk:
            raise refused(503, "The sign-in cannot be checked right now", type="sign_in_unavailable") from None
        except Conflict as problem:
            raise refused(409, str(problem), type="conflict", records=problem.records) from None
        except StartAgain as problem:
            raise refused(410, str(problem), type="start_again") from None
        except NotValid as problem:
            raise refused(400, str(problem)) from None
        except Missing as problem:
            raise refused(404, str(problem), type="missing") from None
        except NoRoom as problem:
            raise refused(507, str(problem), type="full") from None
        except DataError as problem:
            print(f"GoreeCloud AI server: {problem}", file=sys.stderr, flush=True)
            raise refused(503, "Your data is not available right now") from None

    def _account_about(self, refused, person):
        self._arrived()
        self._json(200, {"data": self.server.accounts.data.about(person)})

    def _account_news(self, refused, person, query):
        self._arrived()
        given = dict(query)
        after = given.get("after", "0")
        if len(given) != len(query) or not set(given) <= {"after", "epoch"} or not (after.isascii() and after.isdigit() and len(after) < 17):
            raise refused(400, "Use after with a number, and epoch")
        self._json(200, {"data": self.server.accounts.data.changes(person, int(after), given.get("epoch"))})

    def _account_json(self, refused, name):
        self._more_time(MAX_BODY)
        try:
            sent = json.loads(self._body(MAX_BODY).decode("utf-8"), object_pairs_hook=_unique)
        except (ValueError, RecursionError):
            raise refused(400, "The request is not valid JSON") from None
        if not isinstance(sent, dict) or set(sent) != {name}:
            raise refused(400, f"The request must contain only {name}")
        self._arrived()
        return sent[name]

    def _account_save(self, refused, person):
        self._json(200, {"data": {"saved": self.server.accounts.data.save(person, self._account_json(refused, "changes"))}})

    def _account_missing(self, refused, person):
        self._json(200, {"data": {"missing": self.server.accounts.data.missing(person, self._account_json(refused, "files"))}})

    def _account_put(self, refused, person, digest):
        length = self._length(MAX_FILE)
        self._more_time(length)
        self.server.accounts.data.put_file(person, digest, length, self.rfile.read)
        self._arrived()
        self._json(200, {"data": {"saved": True}})

    def _account_file(self, refused, person, digest):
        self._arrived()
        length, pieces = self.server.accounts.data.get_file(person, digest)
        pieces = pieces()
        first = next(pieces)  # A damaged file is an error, not half an answer.
        self._head(200, "application/octet-stream", length)
        self.wfile.write(first)
        for piece in pieces:
            self.wfile.write(piece)
