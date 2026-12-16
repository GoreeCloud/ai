import json
from unittest.mock import patch

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.gateway import GatewayError
from goreecloud_ai.history import HistoryError
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.project_models import ProjectModels


@pytest.fixture
def data(tmp_path, monkeypatch):
    accounts = AccountStore(tmp_path / "profiles")
    for profile in ("alpha", "beta"):
        accounts.add(Account(profile, profile, "http://127.0.0.1:8080", "general"))
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_ALPHA", "fixture")
    p = ProjectChats(accounts)
    project = p.create("alpha", "Selected")
    chat = p.create_chat("alpha", project, 0)
    for i in range(3):
        p.append_chat("alpha", project, 1, chat, i, f"Question {i}", f"Answer {i}",
                      requested_model="old", model_alias="default")
    return accounts, p, project, chat


def regenerate(data, sequence=2, **kwargs):
    _, p, project, chat = data
    return p.regenerate_chat("alpha", project, 1, chat, 3, sequence,
                             env={"GCAI_ACCOUNT_TOKEN_ALPHA": "fixture"}, **kwargs)


@pytest.mark.parametrize("resume", [False, True])
def test_regeneration_preserves_parent_and_excludes_later_turns(data, resume):
    _, p, project, chat = data
    old = p.read_chat("alpha", project, chat)
    method = "chat_with_history" if resume else "chat"
    with patch("goreecloud_ai.gateway.ModelGateway." + method, return_value="New answer") as call:
        child = regenerate(data, resume=resume)
    assert call.call_args.args == (("general", "Question 1", [("Question 0", "Answer 0")])
                                   if resume else ("general", "Question 1"))
    assert p.read_chat("alpha", project, chat) == old
    rev, turns = p.read_chat("alpha", project, child)
    assert rev == 2
    assert turns[0] == old[1][0]
    assert turns[1]["user"] == "Question 1"
    assert turns[1]["assistant"] == "New answer"
    assert turns[1]["provenance"]["regenerated_from"] == {
        "conversation": chat, "conversation_revision": 3, "sequence": 2}
    assert turns[1]["provenance"]["history_requested"] is resume
    assert p.chat_lineage("alpha", project, child)["parent"]["through"] == 1
    assert p.read("alpha", project)["revision"] == 2


def test_configured_model_used_and_no_old_references_replayed(data):
    accounts, p, project, chat = data
    ProjectModels(accounts).set_model("alpha", project, 1, "project-model")
    p.set_instructions("alpha", project, 2, "Never automatically include this")
    with patch("goreecloud_ai.gateway.ModelGateway.chat", return_value="Replacement") as call:
        child = p.regenerate_chat("alpha", project, 3, chat, 3, 1,
                                  env={"GCAI_ACCOUNT_TOKEN_ALPHA": "fixture"})
    assert call.call_args.args == ("project-model", "Question 0")
    turn = p.read_chat("alpha", project, child)[1][0]
    assert turn["provenance"]["model_scope"] == "project"
    assert turn["provenance"]["item_ids"] == []
    assert not turn["provenance"]["instructions_included"]


@pytest.mark.parametrize("sequence", [0, 4, True, "2"])
def test_invalid_selection_before_inference(data, sequence):
    _, p, project, _ = data
    with patch("goreecloud_ai.gateway.ModelGateway.chat") as call:
        with pytest.raises(HistoryError):
            regenerate(data, sequence)
        call.assert_not_called()
    assert p.read("alpha", project)["revision"] == 1


def test_stale_and_cross_scope_before_inference(data):
    _, p, project, chat = data
    other = p.create("alpha", "Other")
    env = {"GCAI_ACCOUNT_TOKEN_ALPHA": "fixture"}
    with patch("goreecloud_ai.gateway.ModelGateway.chat") as call:
        for args in [("beta", project, 1, chat, 3, 1),
                     ("alpha", other, 0, chat, 3, 1),
                     ("alpha", project, 0, chat, 3, 1),
                     ("alpha", project, 1, chat, 2, 1)]:
            with pytest.raises(HistoryError):
                p.regenerate_chat(*args, env=env)
        call.assert_not_called()


def test_provider_failure_no_branch(data):
    _, p, project, chat = data
    with patch("goreecloud_ai.gateway.ModelGateway.chat", side_effect=GatewayError("Offline")):
        with pytest.raises(GatewayError):
            regenerate(data)
    assert p.list_chats("alpha", project) == [{"id": chat, "revision": 3}]
    assert p.read("alpha", project)["revision"] == 1


@pytest.mark.parametrize("change", ["project", "parent"])
def test_concurrent_change_no_branch(data, change):
    _, p, project, chat = data
    def reply(*args):
        if change == "project":
            p.rename("alpha", project, 1, "Changed")
        else:
            p.append_chat("alpha", project, 1, chat, 3, "New", "New",
                          requested_model="general", model_alias="default")
        return "Replacement"
    with patch("goreecloud_ai.gateway.ModelGateway.chat", side_effect=reply):
        with pytest.raises(HistoryError):
            regenerate(data)
    assert len(p.list_chats("alpha", project)) == 1


def test_capacity_failure_after_inference_is_atomic(data, monkeypatch):
    _, p, project, chat = data
    with p.history._db() as db:
        total = db.execute("SELECT SUM(length(CAST(prompt AS BLOB))+length(CAST(answer AS BLOB))"
                           "+length(CAST(provenance AS BLOB))) FROM project_chat_turns").fetchone()[0]
    monkeypatch.setattr("goreecloud_ai.project_chats.MAX_CHAT_BYTES", total + 512)
    with patch("goreecloud_ai.gateway.ModelGateway.chat", return_value="R"*1024) as call:
        with pytest.raises(HistoryError, match="byte capacity"):
            regenerate(data, 1)
        call.assert_called_once()
    assert p.list_chats("alpha", project) == [{"id": chat, "revision": 3}]
    assert p.read("alpha", project)["revision"] == 1


def test_cli_requires_explicit_send_and_returns_only_child(data, capsys):
    accounts, p, project, chat = data
    args = ["--state-dir", str(accounts.root), "project-chat-regenerate", "--id", "alpha",
            "--project", project, "--project-conversation", chat, "--revision", "1",
            "--conversation-revision", "3", "--turn", "1"]
    with patch("goreecloud_ai.gateway.ModelGateway.chat", return_value="New") as call:
        with pytest.raises(SystemExit):
            main(args)
        call.assert_not_called()
        capsys.readouterr()
        assert main(args + ["--confirm-send"]) == 0
    child = capsys.readouterr().out.strip()
    assert p.read_chat("alpha", project, child)[1][0]["assistant"] == "New"
    assert child != chat

def test_actual_loopback_regeneration_payload(tmp_path):
    from http.server import BaseHTTPRequestHandler, HTTPServer
    from threading import Thread
    captured = []

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            captured.append(json.loads(self.rfile.read(int(self.headers["Content-Length"]))))
            raw = json.dumps({"choices": [{"message": {"content": "Synthetic answer"}}]}).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def log_message(self, *args):
            pass

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            accounts = AccountStore(tmp_path / "profiles")
            accounts.add(Account("alpha", "Alpha", f"http://127.0.0.1:{server.server_port}", "fixture"))
            p = ProjectChats(accounts)
            project = p.create("alpha", "Example")
            parent = p.create_chat("alpha", project, 0)
            for i in range(3):
                p.append_chat("alpha", project, 1, parent, i, f"Q{i}", f"A{i}",
                              requested_model="fixture", model_alias="default")
            child = p.regenerate_chat("alpha", project, 1, parent, 3, 2, resume=True,
                                      env={"GCAI_ACCOUNT_TOKEN_ALPHA": "synthetic"})
            assert captured == [{"model": "fixture", "stream": False, "messages": [
                {"role": "user", "content": "Q0"},
                {"role": "assistant", "content": "A0"},
                {"role": "user", "content": "Q1"}]}]
            assert p.read_chat("alpha", project, child)[1][-1]["assistant"] == "Synthetic answer"
        finally:
            server.shutdown()
            worker.join(timeout=5)
