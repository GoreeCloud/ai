"""Asks GoreeCloud Identity who is signed in. See docs/SERVER-ACCOUNTS.md.

It follows Identity's profile for access tokens: the token itself is checked completely, and Identity is
then asked whether it still counts, for every request. This server proves who it is with a key of its own.
"""
import base64
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import secrets
import socket
import ssl
import stat
import threading
import time
from urllib.parse import urlencode, urlsplit

from .account_data import DataError
from .server_accounts import CannotAsk, NotAllowed, NotSignedIn

SERVICE = "ai-api"
APPS = ("ai-android",)
RIGHTS = {"read": "ai.data.read", "write": "ai.data.write"}
MAX_TOKEN = 8192
MAX_ANSWER = 256 * 1024
MAX_LIFE = 300
TOLERANCE = 5
KEEP_KEYS = 300
ASK_AGAIN = 30
SECONDS = 5
PROOF_SECONDS = 60


def _libraries():
    try:
        import jwt
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric import ec
    except ImportError:
        raise DataError("Signing in needs the Python packages PyJWT and cryptography") from None
    return jwt, serialization, ec


def _b64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


class ServiceKey:
    """The key with which this server signs in to Identity. Identity holds only the public half."""

    def __init__(self, private):
        self._private = private
        numbers = private.public_key().public_numbers()
        self.public = {"kty": "EC", "crv": "P-256", "x": _b64(numbers.x.to_bytes(32, "big")), "y": _b64(numbers.y.to_bytes(32, "big"))}
        # The standard fingerprint of a key (RFC 7638), so that both sides name it alike.
        text = json.dumps({name: self.public[name] for name in ("crv", "kty", "x", "y")}, separators=(",", ":"))
        self.public |= {"kid": _b64(hashlib.sha256(text.encode()).digest()), "alg": "ES256", "use": "sig"}

    def __repr__(self):
        return "ServiceKey"

    @classmethod
    def make(cls, file):
        _, serialization, ec = _libraries()
        private = ec.generate_private_key(ec.SECP256R1())
        text = private.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
        try:
            with os.fdopen(os.open(file, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600), "wb") as out:
                out.write(text)
                out.flush()
                os.fsync(out.fileno())
        except FileExistsError:
            raise DataError("That file already exists. A key is never replaced") from None
        except OSError:
            raise DataError("The key could not be written") from None
        return cls(private)

    @classmethod
    def read(cls, file):
        _, serialization, ec = _libraries()
        try:
            with os.fdopen(os.open(file, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as found:
                about = os.fstat(found.fileno())
                if not stat.S_ISREG(about.st_mode) or about.st_uid != os.getuid() or stat.S_IMODE(about.st_mode) & 0o077:
                    raise DataError("The key for Identity must be a file that only this user can open")
                private = serialization.load_pem_private_key(found.read(4097)[:4096], None)
        except OSError:
            raise DataError("The key for Identity cannot be opened") from None
        except (ValueError, TypeError):
            raise DataError("The key for Identity is not valid") from None
        if not isinstance(private, ec.EllipticCurvePrivateKey) or not isinstance(private.curve, ec.SECP256R1):
            raise DataError("The key for Identity must be a P-256 key")
        return cls(private)

    def proof(self, issuer, now):
        """Says once, to this issuer only and for a minute, that this server holds the key."""
        jwt, _, _ = _libraries()
        return jwt.encode({"iss": SERVICE, "sub": SERVICE, "aud": issuer, "jti": secrets.token_urlsafe(24), "iat": int(now),
                           "exp": int(now) + PROOF_SECONDS}, self._private, algorithm="ES256", headers={"kid": self.public["kid"]})


class Identity:
    """Answers the question of server_accounts.Accounts: whose token is this, and may it read or write?"""

    def __init__(self, issuer, key, *, apps=APPS, authority=None, connect=None, now=time.time, clock=time.monotonic):
        """``authority`` is a file with the certificate that signs a private Identity. ``connect`` is an IP address and
        port to reach it at inside a private network. The certificate still has to belong to the issuer's name."""
        jwt, _, _ = _libraries()
        place = urlsplit(issuer)
        if (place.scheme != "https" or not place.hostname or place.username is not None or place.query or place.fragment
                or issuer != issuer.strip() or issuer.endswith("/")):
            raise DataError("Give the exact address of Identity, such as https://identity.example/realms/family")
        self.issuer, self._key, self._apps, self._now, self._clock = issuer, key, frozenset(apps), now, clock
        self._host, self._port, self._path = place.hostname, place.port or 443, place.path
        self._connect = (self._host, self._port)
        if connect is not None:
            try:
                host, _, port = connect.rpartition(":")
                self._connect = str(ipaddress.ip_address(host.removeprefix("[").removesuffix("]"))), int(port)
            except ValueError:
                raise DataError("Give the inner address of Identity as numbers, such as 10.1.2.3:443") from None
        try:
            self._tls = ssl.create_default_context(cafile=None if authority is None else str(Path(authority)))
        except (OSError, ssl.SSLError):
            raise DataError("The certificate of Identity's authority cannot be used") from None
        self._tls.minimum_version = ssl.TLSVersion.TLSv1_2
        self._jwt = jwt
        self._lock = threading.Lock()
        self._keys, self._fetched, self._asked = {}, None, None
        self._questions = None

    # Reaching Identity

    def _request(self, method, address, form=None):
        """One request to Identity itself. It never follows a redirect, and never talks to another host."""
        place = urlsplit(address)
        if (place.scheme, place.hostname, place.port or 443) != ("https", self._host, self._port) or place.username is not None:
            raise CannotAsk
        connection = _Inner(self._host, self._port, self._connect, self._tls)
        try:
            body = None if form is None else urlencode(form)
            headers = {"Accept": "application/json"} | ({} if form is None else {"Content-Type": "application/x-www-form-urlencoded"})
            connection.request(method, place.path + ("?" + place.query if place.query else ""), body, headers)
            answer = connection.getresponse()
            text = answer.read(MAX_ANSWER + 1)
            if answer.status != 200 or len(text) > MAX_ANSWER:
                raise CannotAsk
            found = json.loads(text)
            if not isinstance(found, dict):
                raise CannotAsk
            return found
        except (OSError, http.client.HTTPException, ValueError, RecursionError):
            raise CannotAsk from None
        finally:
            connection.close()

    def _learn(self):
        """Read where Identity answers questions, and its keys."""
        about = self._request("GET", self.issuer + "/.well-known/openid-configuration")
        if about.get("issuer") != self.issuer or not all(isinstance(about.get(name), str) for name in ("jwks_uri", "introspection_endpoint")):
            raise CannotAsk
        found, listed = {}, self._request("GET", about["jwks_uri"]).get("keys")
        for one in listed if isinstance(listed, list) else ():
            if not isinstance(one, dict) or one.get("kty") != "RSA" or one.get("use", "sig") != "sig" or one.get("alg", "RS256") != "RS256":
                continue
            try:
                key = self._jwt.PyJWK(one, "RS256").key
                if isinstance(one.get("kid"), str) and key.key_size >= 2048 and one["kid"] not in found:
                    found[one["kid"]] = key
            except (self._jwt.PyJWTError, ValueError, TypeError, AttributeError):
                continue
        if not found:
            raise CannotAsk
        self._keys, self._questions = found, about["introspection_endpoint"]

    def _key_for(self, name):
        with self._lock:
            now = self._clock()
            old = self._fetched is None or now - self._fetched >= KEEP_KEYS
            if old or name not in self._keys:
                if self._asked is not None and now - self._asked < ASK_AGAIN:
                    if old:
                        raise CannotAsk
                    return None
                self._asked = now - ASK_AGAIN + SECONDS  # After a failure, soon again. After an answer, not so soon.
                self._learn()
                self._asked = self._fetched = now
            return self._keys.get(name)

    # The question

    def __call__(self, token, right):
        claims = self._checked(token)
        self._still_counts(token, claims)
        # Said last, so that a wrong token never learns which rights exist.
        if RIGHTS[right] not in claims["scope"].split(" "):
            raise NotAllowed
        return claims["iss"], claims["sub"]

    def _checked(self, token):
        if not isinstance(token, str) or not 1 <= len(token) <= MAX_TOKEN or not token.isascii():
            raise NotSignedIn
        try:
            head = self._jwt.get_unverified_header(token)
            if head.get("typ") != "at+jwt" or head.get("alg") != "RS256" or not isinstance(head.get("kid"), str) or "crit" in head:
                raise NotSignedIn
        except (self._jwt.PyJWTError, ValueError):
            raise NotSignedIn from None
        key = self._key_for(head["kid"])
        if key is None:
            raise NotSignedIn
        try:
            claims = self._jwt.decode(token, key, algorithms=["RS256"], options={
                "require": ["iss", "sub", "aud", "iat", "exp", "azp", "client_id", "auth_time", "scope"], "verify_aud": False,
                "verify_exp": False, "verify_iat": False, "verify_nbf": False, "verify_iss": False, "verify_sub": False, "verify_jti": False})
        except (self._jwt.PyJWTError, ValueError, RecursionError):
            raise NotSignedIn from None
        now = self._now()
        whole = all(type(claims[name]) is int for name in ("iat", "exp", "auth_time")) and type(claims.get("nbf", 0)) is int
        if (not whole or claims["iss"] != self.issuer or claims["aud"] not in (SERVICE, [SERVICE])
                or not isinstance(claims["sub"], str) or not 1 <= len(claims["sub"]) <= 255 or not isinstance(claims["scope"], str)
                or claims["client_id"] != claims["azp"] or not isinstance(claims["azp"], str) or claims["azp"] not in self._apps
                or not 0 < claims["exp"] - claims["iat"] <= MAX_LIFE
                or claims["iat"] > now + TOLERANCE or claims.get("nbf", 0) > now + TOLERANCE or claims["exp"] <= now - TOLERANCE
                or any(name in claims for name in ("cnf", "act", "may_act"))):
            raise NotSignedIn
        return claims

    def _still_counts(self, token, claims):
        """A signed-out person, a blocked account and a withdrawn app are noticed only by asking."""
        said = self._request("POST", self._questions, {
            "token": token, "token_type_hint": "access_token", "client_id": SERVICE,
            "client_assertion_type": "urn:ietf:params:oauth:client-assertion-type:jwt-bearer",
            "client_assertion": self._key.proof(self.issuer, self._now())})
        if said.get("active") is False:
            raise NotSignedIn
        if said.get("active") is not True or any(said.get(name) != claims[name] for name in ("iss", "sub", "client_id")):
            raise CannotAsk


class _Inner(http.client.HTTPSConnection):
    """Connects to a given address and still checks the certificate against Identity's own name."""

    def __init__(self, host, port, where, tls):
        super().__init__(host, port, timeout=SECONDS, context=tls)
        self._where, self._inner_tls = where, tls

    def connect(self):
        self.sock = self._inner_tls.wrap_socket(socket.create_connection(self._where, SECONDS), server_hostname=self.host)
