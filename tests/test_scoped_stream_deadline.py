"""Account-scoped bounded stream integration using disposable fixture stores."""
import io
import time
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Event, Thread
from unittest.mock import patch
import json

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.gateway import ModelGateway
from goreecloud_ai.history import HistoryStore


def event(text=None, finish=None):
    delta = {} if text is None else {"content": text}
    return b"data: " + json.dumps({"choices": [{"index": 0, "delta": delta,
                                               "finish_reason": finish}]}).encode() + b"\n\n"


@contextmanager
def provider(mode):
    requests = []
    stop = Event()
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args): pass
        def do_POST(self):
            requests.append((self.headers.get("Authorization"),
                             json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
            try:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                self.wfile.write(event("fixture answer"))
                self.wfile.write(event(finish="stop"))
                if mode == "late":
                    if stop.wait(3):
                        return
                if mode != "incomplete":
                    self.wfile.write(b"data: [DONE]\n\n")
            except OSError:
                pass
    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        t = Thread(target=server.serve_forever, daemon=True)
        t.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}", requests
        finally:
            stop.set()
            server.shutdown()
            t.join(timeout=5)
            assert not t.is_alive()


def make_fixture(tmp_path, monkeypatch, url):
    store = AccountStore(tmp_path / "profiles")
    store.add(Account("personal", "Personal", url, "local"))
    store.add(Account("other", "Other", url, "other-model"))
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL", "fixture-token")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_OTHER", "other-fixture-token")
    return store, ["--state-dir", str(store.root), "chat", "--id", "personal",
                   "--stream", "--stream-deadline-seconds", "1"]


def run(args):
    with patch("goreecloud_ai.account_cli.sys.stdin", io.TextIOWrapper(io.BytesIO(b"question"))):
        return main(args)


@pytest.mark.parametrize("resume", [False, True])
def test_successful_saved_turn_and_exact_context(tmp_path, monkeypatch, capsys, resume):
    with provider("normal") as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        h = HistoryStore(store)
        identifier = h.create("personal")
        h.append("personal", identifier, 0, "old question", "old answer")
        assert run(args + ["--conversation", identifier] + (["--resume"] if resume else [])) == 0
        assert h.read("personal", identifier) == (2, [("old question", "old answer"),
                                                     ("question", "fixture answer")])
        assert h.read_records("personal", identifier)[1][-1]["model_provenance"] == {
            "requested_model": "local", "model_alias": "default"}
        messages = [{"role": "user", "content": "question"}]
        if resume:
            messages = [{"role": "user", "content": "old question"},
                        {"role": "assistant", "content": "old answer"}] + messages
        assert requests == [("Bearer fixture-token", {"model": "local", "messages": messages, "stream": True})]
        assert capsys.readouterr().out == "fixture answer\n"


@pytest.mark.parametrize("mode", ["late", "incomplete"])
def test_failure_keeps_existing_turns_and_provenance(tmp_path, monkeypatch, capsys, mode):
    with provider(mode) as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        h = HistoryStore(store)
        identifier = h.create("personal")
        h.append("personal", identifier, 0, "old", "answer")
        before = h.read_records("personal", identifier)
        start = time.monotonic()
        assert run(args + ["--conversation", identifier, "--resume"]) == 1
        if mode == "late":
            assert .8 <= time.monotonic() - start < 2
        assert h.read_records("personal", identifier) == before
        out = capsys.readouterr()
        assert out.out == "fixture answer"
        assert "GoreeCloud AI:" in out.err
        assert len(requests) == 1


def test_private_stream_never_creates_history(tmp_path, monkeypatch):
    with provider("normal") as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        assert run(args + ["--private"]) == 0
        assert not (store.root / "conversations.sqlite3").exists()
        assert len(requests) == 1


@pytest.mark.parametrize("case", ["nonstream", "zero", "oversize", "project", "cross-account"])
def test_invalid_scope_rejected_before_transport(tmp_path, monkeypatch, case):
    with provider("normal") as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        if case == "nonstream":
            args.remove("--stream")
        elif case == "zero":
            args[-1] = "0"
        elif case == "oversize":
            args[-1] = "301"
        elif case == "project":
            args += ["--project-context", "a"*32, "0"]
        else:
            h = HistoryStore(store)
            identifier = h.create("other")
            args += ["--conversation", identifier]
        assert run(args) == 1
        assert requests == []


def test_revision_conflict_after_success_is_not_overwritten(tmp_path, monkeypatch):
    with provider("normal") as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        h = HistoryStore(store)
        identifier = h.create("personal")
        original = ModelGateway.stream_chat_with_history_and_deadline
        def concurrent(self, *args, **kwargs):
            yield from original(self, *args, **kwargs)
            h.append("personal", identifier, 0, "concurrent", "answer")
        with patch.object(ModelGateway, "stream_chat_with_history_and_deadline", concurrent):
            assert run(args + ["--conversation", identifier]) == 1
        assert h.read("personal", identifier) == (1, [("concurrent", "answer")])


def test_interrupt_closes_iterator_without_saving(tmp_path, monkeypatch, capsys):
    with provider("normal") as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        h = HistoryStore(store)
        identifier = h.create("personal")
        closed = []
        def interrupted(*args, **kwargs):
            try:
                yield "partial"
                raise KeyboardInterrupt
            finally:
                closed.append(True)
        with patch.object(ModelGateway, "stream_chat_with_history_and_deadline", interrupted):
            assert run(args + ["--conversation", identifier]) == 130
        assert closed == [True] and h.read("personal", identifier) == (0, [])
        assert "no turn saved" in capsys.readouterr().err


@pytest.mark.parametrize("changed", ["account", "alias"])
def test_scope_change_after_fragment_blocks_save(tmp_path, monkeypatch, capsys, changed):
    from goreecloud_ai.models import ModelCatalog
    with provider("normal") as (url, requests):
        store, args = make_fixture(tmp_path, monkeypatch, url)
        h = HistoryStore(store)
        identifier = h.create("personal")
        if changed == "alias":
            ModelCatalog(store).add("personal", "selected", "alternate", streaming=True)
            args += ["--model-alias", "selected"]
        original = ModelGateway.stream_chat_with_history_and_deadline
        def changed_stream(self, *args, **kwargs):
            yield from original(self, *args, **kwargs)
            if changed == "account":
                (store.root / "personal.json").unlink()
                store.add(Account("personal", "Changed", url, "changed-model"))
            else:
                ModelCatalog(store).remove("personal", "selected")
        with patch.object(ModelGateway, "stream_chat_with_history_and_deadline", changed_stream):
            assert run(args + ["--conversation", identifier]) == 1
        assert h.read("personal", identifier) == (0, [])
        assert len(requests) == 1
        assert "GoreeCloud AI:" in capsys.readouterr().err
