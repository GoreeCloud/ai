import contextlib
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import os
import signal
import ssl
import subprocess
import sys
import threading
import time
from urllib.parse import parse_qs

import pytest

jwt = pytest.importorskip("jwt")
pytest.importorskip("cryptography")
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa
from cryptography.x509.oid import NameOID

from goreecloud_ai import identity as module
from goreecloud_ai.account_data import AccountData, DataError, make_data_key
from goreecloud_ai.identity import Identity, ServiceKey
from goreecloud_ai.server import main
from goreecloud_ai.server_accounts import Accounts, CannotAsk, NotAllowed, NotSignedIn
from test_server import ENGINE_TOKEN, access, ask, engine, make, running  # noqa: F401 (fixtures)

NAME = "identity.example"
SIGNER, OTHER = (rsa.generate_private_key(65537, 2048) for _ in range(2))


class Realm(BaseHTTPRequestHandler):
    """A stand-in for GoreeCloud Identity with its real addresses and its strict view of the server's proof."""

    def log_message(self, *args):
        pass

    def say(self, value, status=200, **headers):
        body = value if isinstance(value, bytes) else json.dumps(value).encode()
        self.send_response(status)
        for name, one in headers.items():
            self.send_header(name, one)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        realm = self.server
        realm.seen.append(self.path)
        if realm.broken:
            return self.say(*realm.broken)
        if self.path.endswith("/openid-configuration"):
            return self.say({"issuer": realm.issuer, "jwks_uri": realm.issuer + "/certs", "introspection_endpoint": realm.issuer + "/introspect"} | realm.about)
        self.say({"keys": realm.keys})

    def do_POST(self):
        realm = self.server
        realm.seen.append(self.path)
        form = {name: values[0] for name, values in parse_qs(self.rfile.read(int(self.headers["Content-Length"])).decode()).items()}
        try:
            assert set(form) == {"token", "token_type_hint", "client_id", "client_assertion_type", "client_assertion"}
            proof = jwt.decode(form["client_assertion"], jwt.PyJWK(realm.public).key, algorithms=["ES256"], audience=realm.issuer,
                               issuer="ai-api", options={"require": ["exp", "iat", "jti", "sub"]})
            assert proof["sub"] == form["client_id"] == "ai-api" and proof["exp"] - proof["iat"] <= 60 and proof["jti"] not in realm.used
            realm.used.add(proof["jti"])
        except (AssertionError, jwt.PyJWTError):
            return self.say({"error": "invalid_client"}, 401)
        if realm.answer is not None:
            return self.say(realm.answer)
        if form["token"] in realm.revoked:
            return self.say({"active": False})
        self.say(jwt.decode(form["token"], options={"verify_signature": False}) | {"active": True})


def certificate(folder, name=NAME):
    key, called = ec.generate_private_key(ec.SECP256R1()), x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, name)])
    now = datetime.now(timezone.utc)
    made = (x509.CertificateBuilder().subject_name(called).issuer_name(called).public_key(key.public_key()).serial_number(1)
            .not_valid_before(now - timedelta(days=1)).not_valid_after(now + timedelta(days=1))
            .add_extension(x509.SubjectAlternativeName([x509.DNSName(name)]), False)
            .add_extension(x509.BasicConstraints(ca=True, path_length=None), True).sign(key, hashes.SHA256()))
    (folder / "cert.pem").write_bytes(made.public_bytes(serialization.Encoding.PEM))
    (folder / "key.pem").write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    return folder / "cert.pem", folder / "key.pem"


def published(private, name="main", **more):
    return json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(private.public_key())) | {"kid": name, "alg": "RS256", "use": "sig"} | more


@contextlib.contextmanager
def realm_with(folder, name=NAME):
    server = ThreadingHTTPServer(("127.0.0.1", 0), Realm)
    server.daemon_threads = True
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(*certificate(folder, name))
    server.socket = tls.wrap_socket(server.socket, server_side=True)
    server.issuer = f"https://{NAME}:{server.server_port}/realms/family"
    server.seen, server.used, server.revoked, server.keys = [], set(), set(), [published(SIGNER)]
    server.about, server.answer, server.broken, server.authority = {}, None, None, folder / "cert.pem"
    with running(server):
        yield server


@pytest.fixture
def key(tmp_path):
    return ServiceKey.make(tmp_path / "service.key")


@pytest.fixture
def realm(tmp_path, key):
    with realm_with(tmp_path) as server:
        server.public = key.public
        yield server


@pytest.fixture
def identity(realm, key):
    return asking(realm, key)


def asking(realm, key, **more):
    return Identity(realm.issuer, key, authority=realm.authority, connect=f"127.0.0.1:{realm.server_port}", **more)


def token(realm, signer=SIGNER, head=None, without=(), **changes):
    now = int(time.time())
    claims = {"iss": realm.issuer, "sub": "person-one", "aud": "ai-api", "iat": now, "exp": now + 300, "auth_time": now - 60, "jti": str(time.monotonic_ns()),
              "azp": "ai-android", "client_id": "ai-android", "scope": "openid ai.data.read ai.data.write"} | changes
    claims = {name: value for name, value in claims.items() if name not in without}
    return jwt.encode(claims, signer, algorithm="RS256", headers={"typ": "at+jwt", "kid": "main"} | (head or {}))


def test_a_signed_in_person_is_known_and_asked_about_every_time(realm, identity):
    mine = token(realm)
    assert identity(mine, "read") == identity(mine, "write") == (realm.issuer, "person-one")
    assert [path.rsplit("/", 1)[1] for path in realm.seen] == ["openid-configuration", "certs", "introspect", "introspect"]
    assert len(realm.used) == 2
    realm.revoked.add(mine)
    with pytest.raises(NotSignedIn):
        identity(mine, "read")
    assert identity(token(realm, sub="person-two"), "read")[1] == "person-two"


def test_rights_are_exact(realm, identity):
    reader = token(realm, scope="ai.data.read")
    identity(reader, "read")
    for scope in ("ai.data.read", "", "ai.data.writes ai.data", "ai.data.*", "AI.DATA.WRITE"):
        with pytest.raises(NotAllowed):
            identity(token(realm, scope=scope), "write")


NOW = int(time.time())


@pytest.mark.parametrize("changes", [
    {"iss": "https://identity.example/realms/other"}, {"aud": "drive-api"}, {"aud": ["ai-api", "drive-api"]}, {"aud": []}, {"azp": "other", "client_id": "other"},
    {"azp": "other"}, {"client_id": "other"}, {"sub": ""}, {"sub": 7}, {"sub": "x" * 256}, {"scope": ["ai.data.read"]}, {"exp": NOW + 3000},
    {"iat": NOW - 400, "exp": NOW - 100}, {"iat": NOW + 200, "exp": NOW + 400}, {"nbf": NOW + 200}, {"iat": True}, {"exp": "soon"}, {"cnf": {}}, {"act": {"sub": "x"}}, {"may_act": {}}])
def test_a_token_that_is_not_exactly_right_is_refused_without_asking(realm, identity, changes):
    # NOW is from the start of the whole run, which can be many minutes ago.
    late = int(time.time()) - NOW
    changes = {name: value + late if name in ("iat", "exp", "nbf") and type(value) is int else value for name, value in changes.items()}
    with pytest.raises(NotSignedIn):
        identity(token(realm, **changes), "read")
    assert not realm.used


@pytest.mark.parametrize("name", ["iss", "sub", "aud", "iat", "exp", "azp", "client_id", "auth_time", "scope"])
def test_nothing_may_be_missing(realm, identity, name):
    # Without auth_time it is a program and not a person.
    with pytest.raises(NotSignedIn):
        identity(token(realm, without=(name,)), "read")


@pytest.mark.parametrize("head", [{"typ": "JWT"}, {"typ": None}, {"typ": "at+JWT "}, {"kid": "unknown"}, {"kid": ""}, {"crit": ["exp"]}])
def test_the_kind_of_token_and_its_key_are_checked(realm, identity, head):
    with pytest.raises(NotSignedIn):
        identity(token(realm, head=head), "read")


def test_forged_tokens_are_refused(realm, identity):
    good = token(realm)
    begin, middle, end = good.split(".")
    other = token(realm, sub="person-two").split(".")[1]
    public = SIGNER.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo)
    none = jwt.encode({"iss": realm.issuer}, None, algorithm="none", headers={"typ": "at+jwt", "kid": "main"})
    import base64
    import hmac
    head = base64.urlsafe_b64encode(b'{"alg":"HS256","typ":"at+jwt","kid":"main"}').rstrip(b"=").decode()
    trick = f"{head}.{middle}." + base64.urlsafe_b64encode(hmac.digest(public, f"{head}.{middle}".encode(), "sha256")).rstrip(b"=").decode()
    for bad in (token(realm, OTHER), f"{begin}.{other}.{end}", f"{begin}.{middle}.", good + "x", none, trick, "", "a.b.c", "é", None, good * 20, b"x"):
        with pytest.raises(NotSignedIn):
            identity(bad, "read")
    assert not realm.used


def test_new_keys_are_noticed_and_strangers_cannot_make_it_ask_all_day(realm, key):
    clock = [1000.0]
    identity = asking(realm, key, clock=lambda: clock[0])
    identity(token(realm), "read")
    realm.keys = [published(OTHER, "next")]
    fresh = token(realm, OTHER, head={"kid": "next"})
    asked = len(realm.seen)
    for _ in range(5):
        with pytest.raises(NotSignedIn):
            identity(fresh, "read")
    assert len(realm.seen) == asked
    clock[0] += 31
    assert identity(fresh, "read")
    with pytest.raises(NotSignedIn):  # The old key was withdrawn.
        identity(token(realm), "read")


def test_old_keys_are_not_trusted_for_ever(realm, key):
    clock = [1000.0]
    identity = asking(realm, key, clock=lambda: clock[0])
    identity(token(realm), "read")
    realm.broken = ({}, 500)
    clock[0] += 299
    assert identity(token(realm), "read")
    clock[0] += 2
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")
    realm.broken = None
    clock[0] += 6
    assert identity(token(realm), "read")


@pytest.mark.parametrize("broken", [({}, 500), (b"no json", 200), ([], 200), ({}, 200), (b"x" * 300_000, 200), ({}, 302)])
def test_an_identity_that_does_not_answer_properly_is_never_a_yes(realm, identity, broken):
    realm.broken = broken
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")


@pytest.mark.parametrize("about", [{"issuer": "https://other.example"}, {"jwks_uri": "https://other.example/certs"}, {"jwks_uri": None},
                                   {"jwks_uri": "http://identity.example/certs"}, {"introspection_endpoint": "https://other.example/introspect"}])
def test_identity_cannot_send_the_server_somewhere_else(realm, identity, about):
    realm.about = about
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")


@pytest.mark.parametrize("answer", [{}, {"active": "true"}, {"active": 1}, {"active": True}, [], {"active": True, "iss": "x", "sub": "person-one", "client_id": "ai-android"}])
def test_an_unclear_answer_is_not_a_yes(realm, identity, answer):
    realm.answer = answer
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")


@pytest.mark.parametrize("active", ["true", "false", 1, [True]])
def test_only_a_plain_true_is_a_yes(realm, identity, active):
    realm.answer = {"active": active, "iss": realm.issuer, "sub": "person-one", "client_id": "ai-android"}
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")


@pytest.mark.parametrize("status, more", [(500, {}), (403, {}), (200, {"long": "x" * 300_000})])
def test_a_good_text_with_a_bad_status_or_size_is_not_believed(realm, identity, status, more):
    realm.broken = ({"issuer": realm.issuer, "jwks_uri": realm.issuer + "/certs", "introspection_endpoint": realm.issuer + "/introspect",
                     "keys": realm.keys} | more, status)
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")
    realm.broken = None


def test_an_answer_about_somebody_else_is_not_a_yes(realm, identity):
    realm.answer = {"active": True, "iss": realm.issuer, "sub": "person-two", "client_id": "ai-android"}
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")


def test_weak_and_foreign_keys_are_not_used(realm, identity):
    realm.keys = [published(rsa.generate_private_key(65537, 1024)), published(OTHER, "enc", use="enc"), {"kty": "oct", "kid": "main", "k": "AAAA"}, "x"]
    with pytest.raises(CannotAsk):
        identity(token(realm), "read")


def test_only_the_real_identity_is_believed(realm, key, tmp_path):
    (tmp_path / "false").mkdir()
    with realm_with(tmp_path / "false", "other.example") as false:
        false.public, false.issuer = key.public, realm.issuer
        # Another certificate, or the right authority with a wrong name.
        for authority in (realm.authority, false.authority):
            with pytest.raises(CannotAsk):
                Identity(realm.issuer, key, authority=authority, connect=f"127.0.0.1:{false.server_port}")(token(realm), "read")
        assert false.seen == []


def test_a_server_whose_key_identity_does_not_know_gets_no_answer(realm, tmp_path):
    with pytest.raises(CannotAsk):
        asking(realm, ServiceKey.make(tmp_path / "other.key"))(token(realm), "read")


@pytest.mark.parametrize("address", ["http://identity.example/realms/a", "https://identity.example/realms/a/", "https://a@identity.example/x", "https://identity.example/x?y",
                                     "identity.example", " https://identity.example/x", "https:///x"])
def test_the_address_of_identity_is_checked(key, address):
    with pytest.raises(DataError):
        Identity(address, key)


def test_the_key_file_is_private_and_never_replaced(tmp_path, capsys):
    file = tmp_path / "service.key"
    assert main(["--state-dir", str(tmp_path / "state"), "make-identity-key", str(file)]) == 0
    shown = json.loads(capsys.readouterr().out)
    assert shown["keys"][0] == ServiceKey.read(file).public and "d" not in shown["keys"][0]
    assert shown["keys"][0]["kid"] == jwt.PyJWK(shown["keys"][0]).key_id
    assert "PRIVATE" not in repr(ServiceKey.read(file)) and file.stat().st_mode & 0o777 == 0o600
    with pytest.raises(DataError, match="never replaced"):
        ServiceKey.make(file)
    file.chmod(0o644)
    with pytest.raises(DataError):
        ServiceKey.read(file)
    for name, private in (("rsa", SIGNER), ("p384", ec.generate_private_key(ec.SECP384R1()))):
        (tmp_path / name).write_bytes(private.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        (tmp_path / name).chmod(0o600)
        with pytest.raises(DataError):
            ServiceKey.read(tmp_path / name)


def test_the_whole_way_from_a_sign_in_to_saved_data(make, realm, identity, tmp_path):  # noqa: F811
    server = make(accounts=Accounts(AccountData(tmp_path / "state", bytes(32)), identity))
    change = {"changes": [{"kind": "chat", "id": "a", "base": 0, "change": "c1", "value": "hello"}]}
    one, two = token(realm), token(realm, sub="person-two")
    assert ask(server, "POST", "/v1/account/changes", one, change)[0] == 200
    assert json.loads(ask(server, path="/v1/account/changes", token=one)[1])["data"]["records"][0]["value"] == "hello"
    assert json.loads(ask(server, path="/v1/account/changes", token=two)[1])["data"]["records"] == []
    assert ask(server, "POST", "/v1/account/changes", token(realm, scope="ai.data.read"), change)[0] == 403
    realm.revoked.add(one)
    assert ask(server, path="/v1/account/changes", token=one)[0] == 401
    realm.answer = {}
    assert ask(server, path="/v1/account/changes", token=two)[0] == 503


def test_the_real_program_offers_accounts_only_when_everything_is_given(tmp_path, realm, engine, capsys, monkeypatch):  # noqa: F811
    state, data_key, service = tmp_path / "state", tmp_path / "data.key", tmp_path / "service.key"
    make_data_key(data_key)
    start = ["--state-dir", str(state), "run", "--listen", "127.0.0.1:0", "--engine", f"http://127.0.0.1:{engine.server_port}", "--model", "small"]
    whole = ["--data-key", str(data_key), "--identity", realm.issuer, "--identity-key", str(service)]
    monkeypatch.setenv("GCAI_ENGINE_TOKEN", ENGINE_TOKEN)
    for part in (whole[:2], whole[:4], whole[2:], ["--identity-connect", "127.0.0.1:1"], [*whole, "--room", "0"]):
        assert main([*start, *part]) == 1
    assert "together" in capsys.readouterr().err
    program = subprocess.Popen([sys.executable, "-m", "goreecloud_ai", "server", *start, *whole, "--identity-authority", str(realm.authority),
                                "--identity-connect", f"127.0.0.1:{realm.server_port}"], stderr=subprocess.PIPE, text=True,
                               env=os.environ | {"GCAI_ENGINE_TOKEN": ENGINE_TOKEN})
    try:
        port = int(program.stderr.readline().rsplit(":", 1)[1])
        server = type("Running", (), {"server_port": port})
        status, body, _ = ask(server, path="/v1/account", token=token(realm))
        assert status == 200 and json.loads(body)["data"]["room"] == 20_000_000_000
        assert ask(server, path="/v1/account", token="wrong")[0] == 401
    finally:
        program.send_signal(signal.SIGTERM)
        assert program.wait(10) == 0
        program.stderr.close()
