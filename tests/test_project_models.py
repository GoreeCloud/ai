import io
import json
import os
import subprocess
import sys
from unittest.mock import patch

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.models import ModelCatalog
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.project_models import ProjectModels


@pytest.fixture
def workspace(tmp_path, monkeypatch):
    accounts = AccountStore(tmp_path / "profiles")
    accounts.add(Account("alpha", "Alpha", "http://127.0.0.1:8080", "general"))
    accounts.add(Account("beta", "Beta", "http://127.0.0.1:8080", "other-general"))
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_ALPHA", "fixture")
    projects = ProjectModels(accounts)
    first = projects.create("alpha", "First")
    second = projects.create("alpha", "Second")
    return accounts, projects, first, second


def test_project_model_preferences_are_independent(workspace):
    accounts, projects, first, second = workspace
    assert projects.settings("alpha", first) == {
        "revision": 0, "model": None, "streaming_declared": None}
    projects.set_model("alpha", first, 0, "local/first", streaming=True)
    projects.set_model("alpha", second, 0, "local/second")
    assert projects.settings("alpha", first, 1) == {
        "revision": 1, "model": "local/first", "streaming_declared": True}
    assert projects.settings("alpha", second)["model"] == "local/second"
    assert ModelCatalog(accounts).list("alpha") == [
        {"alias": "default", "model": "general", "streaming_declared": None}]
    with pytest.raises(HistoryError):
        projects.settings("beta", first)
    with pytest.raises(HistoryError):
        projects.clear_model("beta", first, 1)
    with pytest.raises(HistoryError):
        projects.set_model("alpha", first, 0, "stale")
    with pytest.raises(HistoryError):
        projects.settings("alpha", first, 0)
    projects.clear_model("alpha", first, 1)
    assert projects.settings("alpha", first) == {
        "revision": 2, "model": None, "streaming_declared": None}
    assert projects.settings("alpha", second)["model"] == "local/second"


@pytest.mark.parametrize("model,streaming", [
    ("", False), (" bad", False), ("bad\x00", False), ("x"*257, False),
    ("valid", 1), (None, False),
])
def test_invalid_settings_do_not_advance_revision(workspace, model, streaming):
    _, projects, first, _ = workspace
    with pytest.raises(HistoryError):
        projects.set_model("alpha", first, 0, model, streaming=streaming)
    assert projects.settings("alpha", first)["revision"] == 0
    assert projects.settings("alpha", first)["model"] is None


def test_project_and_general_model_routing(workspace):
    accounts, projects, first, second = workspace
    projects.set_model("alpha", first, 0, "local/first")
    projects.set_instructions("alpha", second, 0, "Second instructions")
    ModelCatalog(accounts).add("alpha", "alternate", "general-alt")
    base = ["--state-dir", str(accounts.root), "chat", "--id", "alpha"]
    with patch("goreecloud_ai.gateway.ModelGateway.chat", return_value="Answer") as provider:
        cases = [
            (["--project-context", first, "1"], "local/first"),
            ([], "general"),
            (["--project-context", second, "1", "--project-instructions",
              "--model-alias", "alternate"], "general-alt"),
        ]
        for args, expected in cases:
            with patch("goreecloud_ai.account_cli.sys.stdin",
                       io.TextIOWrapper(io.BytesIO(b"Question"))):
                assert main(base + args) == 0
            assert provider.call_args.args[0] == expected
    assert HistoryStore(accounts).list("alpha") == []


def test_project_model_rejects_stale_and_conflicting_requests_before_transport(workspace):
    accounts, projects, first, _ = workspace
    projects.set_model("alpha", first, 0, "local/first")
    base = ["--state-dir", str(accounts.root), "chat", "--id", "alpha",
            "--project-context", first]
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        for args in (["0"], ["1", "--model-alias", "default"], ["1", "--stream"]):
            with patch("goreecloud_ai.account_cli.sys.stdin",
                       io.TextIOWrapper(io.BytesIO(b"Question"))):
                assert main(base + args) == 1
        conn.assert_not_called()


@pytest.mark.parametrize("stream", [False, True])
def test_saved_project_model_provenance_and_streaming(workspace, stream):
    accounts, projects, first, _ = workspace
    projects.set_model("alpha", first, 0, "local/first", streaming=True)
    chats = ProjectChats(accounts)
    chat = chats.create_chat("alpha", first, 1)
    args = ["--state-dir", str(accounts.root), "chat", "--id", "alpha",
            "--project-context", first, "2", "--project-conversation", chat]
    method = "stream_chat" if stream else "chat"
    with patch("goreecloud_ai.account_cli.sys.stdin",
               io.TextIOWrapper(io.BytesIO(b"Question"))), patch(
                   "goreecloud_ai.gateway.ModelGateway." + method) as provider:
        provider.return_value = (chunk for chunk in ["Answer"]) if stream else "Answer"
        assert main(args + (["--stream"] if stream else [])) == 0
        assert provider.call_args.args == ("local/first", "Question")
    revision, turns = chats.read_chat("alpha", first, chat)
    assert revision == 1
    assert turns[0]["provenance"] == {
        "project_revision": 2, "item_ids": [], "instructions_included": False,
        "requested_model": "local/first", "model_alias": "project-default",
        "model_scope": "project"}


def test_inflight_model_change_refuses_save(workspace):
    accounts, projects, first, _ = workspace
    projects.set_model("alpha", first, 0, "local/first")
    chats = ProjectChats(accounts)
    chat = chats.create_chat("alpha", first, 1)
    def change(*args):
        projects.set_model("alpha", first, 2, "local/new")
        return "Answer"
    with patch("goreecloud_ai.account_cli.sys.stdin",
               io.TextIOWrapper(io.BytesIO(b"Question"))), patch(
                   "goreecloud_ai.gateway.ModelGateway.chat", side_effect=change):
        assert main(["--state-dir", str(accounts.root), "chat", "--id", "alpha",
                     "--project-context", first, "2", "--project-conversation", chat]) == 1
    assert chats.read_chat("alpha", first, chat) == (0, [])
    assert projects.settings("alpha", first)["model"] == "local/new"


def test_cli_model_management_without_provider_token(workspace):
    accounts, _, first, _ = workspace
    env = {k:v for k,v in os.environ.items() if not k.startswith("GCAI_")}
    base = [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir", str(accounts.root)]
    scope = ["--id", "alpha", "--project", first]
    def run(command, *args):
        result = subprocess.run(base + [command] + scope + list(args),
                                capture_output=True, env=env, timeout=10)
        assert result.returncode == 0, result.stderr
        return result.stdout
    run("project-model-set", "--revision", "0", "--model", "fixture", "--streaming")
    assert json.loads(run("project-model-show")) == {
        "revision": 1, "model": "fixture", "streaming_declared": True}
    run("project-model-clear", "--revision", "1")
    assert json.loads(run("project-model-show"))["model"] is None
