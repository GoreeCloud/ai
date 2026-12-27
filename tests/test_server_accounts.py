import contextlib
import hashlib
import http.client
import json
import socket
import time

import pytest

pytest.importorskip("cryptography")

from goreecloud_ai import server as server_module, server_accounts
from goreecloud_ai.account_data import FILE, AccountData
from goreecloud_ai.server_accounts import Accounts, CannotAsk, NotAllowed, NotSignedIn
from test_server import SECRET, access, ask, chat, engine, make  # noqa: F401 (fixtures)

KEY = bytes(range(32))
HERE = "https://identity.example"


class Identity:
    """A stand-in for GoreeCloud Identity. The real one is added with its own tests."""

    def __init__(self):
        self.tokens = {"mine": ("one", {"read", "write"}), "theirs": ("two", {"read", "write"}), "reader": ("one", {"read"})}
        self.asked, self.down = [], False

    def __call__(self, token, right):
        self.asked.append(right)
        if self.down:
            raise CannotAsk
        if token not in self.tokens:
            raise NotSignedIn
        subject, rights = self.tokens[token]
        if right not in rights:
            raise NotAllowed
        return HERE, subject


@pytest.fixture
def identity():
    return Identity()


@pytest.fixture
def server(make, identity, tmp_path):  # noqa: F811
    return make(accounts=Accounts(AccountData(tmp_path / "accounts", KEY), identity))


def call(server, method, path, token="mine", body=None, **more):
    status, answer, headers = ask(server, method, "/v1/account" + path, token, body, **more)
    return status, json.loads(answer) if headers["Content-Type"] == "application/json" else answer


def change(name="a", base=0, value=SECRET, **more):
    return {"kind": "chat", "id": name, "base": base, "change": f"c-{name}-{base}", "value": value} | more


def save(server, *changes, token="mine"):
    return call(server, "POST", "/changes", token, {"changes": list(changes)})


def send(server, content, token="mine", digest=None):
    digest = digest or hashlib.sha256(content).hexdigest()
    return digest, call(server, "PUT", "/files/" + digest, token, content, headers={"Content-Type": "application/octet-stream"})


def test_an_app_saves_and_reads_and_a_second_device_sees_it(server):
    digest, (status, _) = send(server, b"photo" * 500_000)
    assert status == 200
    assert save(server, change(files=[digest])) == (200, {"data": {"saved": [{"kind": "chat", "id": "a", "revision": 1}]}})
    status, news = call(server, "GET", "/changes")
    assert status == 200 and news["data"]["records"] == [{"kind": "chat", "id": "a", "revision": 1, "value": SECRET}]
    assert call(server, "GET", "/files/" + digest) == (200, b"photo" * 500_000)
    after = f"/changes?after={news['data']['next']}&epoch={news['data']['epoch']}"
    assert call(server, "GET", after)[1]["data"]["records"] == []
    status, about = call(server, "GET", "")
    assert status == 200 and about["data"]["counts"] == {"chat": 1} and about["data"]["used"] > 2_500_000


def test_an_account_opens_only_with_its_own_sign_in(server, access):  # noqa: F811
    digest, _ = send(server, b"mine")
    save(server, change(files=[digest]))
    app = access.add("Phone")
    places = [("GET", ""), ("GET", "/changes"), ("GET", "/files/" + digest), ("GET", "/nowhere"), ("PUT", "/nowhere"), ("POST", "/changes")]
    for method, path in places:
        for token in (None, "wrong", "", app):
            assert call(server, method, path, token)[0] == 401, (method, path, token)
    assert call(server, "GET", "/changes", "theirs")[1]["data"]["records"] == []
    assert call(server, "GET", "/files/" + digest, "theirs")[0] == 404
    assert call(server, "POST", "/files/missing", "theirs", {"files": [digest]})[1] == {"data": {"missing": [digest]}}
    # A person's sign-in is no app token either.
    assert ask(server, token="mine")[0] == 401 and chat(server, "mine")[0] == 401


def test_every_request_is_asked_about_and_no_answer_is_no(server, identity):
    save(server, change())
    assert identity.asked == ["write"]
    call(server, "GET", "/changes")
    assert identity.asked == ["write", "read"]
    assert call(server, "GET", "/changes", "reader")[0] == 200
    assert save(server, change("b"), token="reader")[0] == 403
    assert send(server, b"x", "reader")[1][0] == 403
    identity.down = True
    for status, answer in (call(server, "GET", "/changes"), save(server, change("b")), send(server, b"x")[1]):
        assert status == 503 and answer["error"]["type"] == "sign_in_unavailable"
    identity.down = False
    del identity.tokens["mine"]  # Signed out somewhere else.
    assert call(server, "GET", "/changes")[0] == 401
    assert len(call(server, "GET", "/changes", "reader")[1]["data"]["records"]) == 1


def test_a_server_without_accounts_offers_none(make, access):  # noqa: F811
    server = make()
    assert call(server, "GET", "/changes")[0] == 401
    app = access.add("Phone")
    for method, path in (("GET", ""), ("GET", "/changes"), ("POST", "/changes")):
        assert call(server, method, path, app)[0] == 404
    assert call(server, "PUT", "/files/" + "0" * 64, app)[0] == 501


def test_an_app_learns_where_to_sign_in_and_a_stranger_nothing_else(make, identity, tmp_path, access):  # noqa: F811
    place = "/.well-known/oauth-protected-resource"
    accounts = Accounts(AccountData(tmp_path / "accounts", KEY), identity, HERE + "/realms/family")
    server = make(accounts=accounts)
    status, answer, headers = ask(server, "GET", place)
    said = json.loads(answer)
    assert status == 200 and said["authorization_servers"] == [HERE + "/realms/family"] and said["scopes_supported"] == ["ai.data.read", "ai.data.write"]
    assert said["resource"] == f"http://127.0.0.1:{server.server_port}" and headers["Cache-Control"] == "no-store" and not identity.asked
    assert json.loads(ask(server, "GET", place, headers={"Host": 'x"/><evil>'})[1])["resource"] == "http://localhost"
    # Nothing else is open, and a server without accounts does not even say this.
    for method, path in (("GET", place + "?a=1"), ("GET", place + "/more"), ("POST", place), ("GET", "/.well-known/openid-configuration")):
        assert ask(server, method, path, None, b"{}" if method == "POST" else None)[0] == 401
    assert ask(make(), "GET", place)[0] == 401


def test_what_an_app_has_to_do_is_told_apart(server):
    assert save(server, change())[0] == 200
    status, answer = save(server, change("a", 0, "old", change="another"))
    assert status == 409 and answer["error"]["type"] == "conflict"
    assert answer["error"]["records"] == [{"kind": "chat", "id": "a", "revision": 1}]
    status, answer = call(server, "GET", "/changes?after=1&epoch=older")
    assert status == 410 and answer["error"]["type"] == "start_again"
    assert save(server, change("b", files=["0" * 64]))[1]["error"]["type"] == "missing"
    server.accounts.data.room = 10
    assert save(server, change("b"))[0] == 507 and send(server, b"x" * 20)[1][0] == 507


@pytest.mark.parametrize("path", ["/changes?after=-1", "/changes?after=x", "/changes?after=1&after=2", "/changes?person=two",
                                  "/changes?after=" + "9" * 20, "?after=1", "/files/" + "0" * 64 + "?x=1"])
def test_an_address_with_something_unknown_is_refused(server, path):
    assert call(server, "GET", path)[0] in (400, 410)


def test_requests_are_checked(server, monkeypatch):
    for body in (b"{", b"[]", {"changes": [change()], "person": "two"}, b'{"changes": [], "changes": []}', {"changes": {}}, {"changes": []}):
        assert call(server, "POST", "/changes", body=body)[0] == 400
    assert call(server, "GET", "/files/" + "g" * 64)[0] == 400
    assert call(server, "GET", "/files/..%2f..%2fkey")[0] == 400
    assert call(server, "GET", "/nowhere")[0] == 404 and call(server, "PUT", "/changes", body={})[0] == 404
    assert send(server, b"other", digest="0" * 64)[1][0] == 400
    monkeypatch.setattr(server_accounts, "MAX_FILE", 5)
    assert send(server, b"123456")[1][0] == 413
    monkeypatch.setattr(server_accounts, "MAX_BODY", 50)
    assert save(server, change())[0] == 413
    assert call(server, "GET", "/changes")[1]["data"]["records"] == []


def test_a_file_that_stops_arriving_is_not_kept(server, monkeypatch):
    monkeypatch.setattr(server_module, "REQUEST_SECONDS", 0.5)
    digest = hashlib.sha256(b"whole").hexdigest()
    with contextlib.closing(socket.create_connection(("127.0.0.1", server.server_port), timeout=10)) as phone:
        phone.sendall(f"PUT /v1/account/files/{digest} HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer mine\r\nContent-Length: 5\r\n\r\nwho".encode())
        start = time.monotonic()
        while phone.recv(65536):
            pass
        assert time.monotonic() - start < 5
    assert call(server, "POST", "/files/missing", body={"files": [digest]})[1] == {"data": {"missing": [digest]}}


def test_a_file_that_trickles_in_for_ever_is_cut_off(server, monkeypatch):
    monkeypatch.setattr(server_module, "REQUEST_SECONDS", 1)
    digest = hashlib.sha256(b"x" * 1000).hexdigest()
    with contextlib.closing(socket.create_connection(("127.0.0.1", server.server_port), timeout=10)) as phone:
        phone.sendall(f"PUT /v1/account/files/{digest} HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer mine\r\nContent-Length: 1000\r\n\r\n".encode())
        start = time.monotonic()
        with pytest.raises(OSError):
            while time.monotonic() - start < 6:
                phone.sendall(b"x")
                time.sleep(0.1)
        assert time.monotonic() - start < 5


def test_a_large_file_may_take_longer_than_a_question(server, monkeypatch):
    monkeypatch.setattr(server_module, "REQUEST_SECONDS", 0.4)
    monkeypatch.setattr(server_accounts, "SLOWEST", 1)
    monkeypatch.setattr(server_module, "SLOWEST", 1)
    digest = hashlib.sha256(b"slow").hexdigest()
    connection = http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=10)
    with contextlib.closing(connection):
        connection.putrequest("PUT", "/v1/account/files/" + digest)
        connection.putheader("Authorization", "Bearer mine")
        connection.putheader("Content-Length", "4")
        connection.endheaders()
        for piece in (b"s", b"l", b"o", b"w"):
            time.sleep(0.2)
            connection.send(piece)
        assert connection.getresponse().status == 200


def test_damage_is_an_error_without_details(server, capfd):
    digest, _ = send(server, b"photo")
    for path in (server.accounts.data.root / "files").rglob("*"):
        if path.is_file():
            path.write_bytes(path.read_bytes()[:-1])
    status, answer = call(server, "GET", "/files/" + digest)
    assert status == 503 and digest not in json.dumps(answer)
    (server.accounts.data.root / FILE).unlink()
    assert call(server, "GET", "/changes")[0] == 503


def test_nothing_private_is_printed(server, capfd):
    digest, _ = send(server, SECRET.encode())
    save(server, change(files=[digest]))
    save(server, change("a", 0, SECRET + "2", change="other"))
    call(server, "GET", "/changes", SECRET)
    call(server, "GET", "/files/" + digest)
    out, err = capfd.readouterr()
    assert SECRET not in out + err and "mine" not in out + err and digest not in out + err


def test_a_server_can_keep_accounts_without_a_model(access, identity, tmp_path):  # noqa: F811
    from test_server import running
    accounts = Accounts(AccountData(tmp_path / "accounts", KEY), identity)
    with running(server_module.Server(("127.0.0.1", 0), access=access, accounts=accounts)) as alone:
        assert save(alone, change())[0] == 200
        app = access.add("Phone")
        status, answer, _ = ask(alone, path="/v1/models", token=app)
        assert (status, json.loads(answer)["data"]) == (200, [])
        status, answer, _ = chat(alone, app)
        assert status == 503 and json.loads(answer)["error"]["type"] == "no_model"
        assert ask(alone, path="/v1/models")[0] == 401  # Strangers still learn nothing.
    for wrong in ({}, {"models": ["small"], "accounts": accounts}, {"engine": "http://127.0.0.1:9", "engine_token": "x", "accounts": accounts}):
        with pytest.raises(server_module.AccessError):
            server_module.Server(("127.0.0.1", 0), access=access, **wrong)


def test_only_who_says_so_may_listen_without_encryption(access, identity, tmp_path, capsys):  # noqa: F811
    accounts = Accounts(AccountData(tmp_path / "accounts", KEY), identity)
    with pytest.raises(server_module.AccessError):
        server_module.Server(("0.0.0.0", 0), access=access, accounts=accounts)
    server_module.Server(("0.0.0.0", 0), access=access, accounts=accounts, encrypted_in_front=True).server_close()
    from test_server import running
    signs = Accounts(AccountData(tmp_path / "more", KEY), identity, HERE)
    with running(server_module.Server(("127.0.0.1", 0), access=access, accounts=signs, encrypted_in_front=True)) as behind:
        said = json.loads(ask(behind, "GET", "/.well-known/oauth-protected-resource", headers={"Host": "ai.example"})[1])
        assert said["resource"] == "https://ai.example"
    (tmp_path / "state").mkdir(mode=0o700)
    assert server_module.main(["--state-dir", str(tmp_path / "state"), "run", "--engine", "http://127.0.0.1:9"]) == 1
    assert "at least one model" in capsys.readouterr().err
    assert server_module.main(["--state-dir", str(tmp_path / "state"), "run"]) == 1
    assert "or set up accounts" in capsys.readouterr().err
