import json
import os
import subprocess
import sys

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.project_chats import ProjectChats


@pytest.fixture
def data(tmp_path):
    accounts = AccountStore(tmp_path / "profiles")
    for name in ("alpha", "beta"):
        accounts.add(Account(name, name, "http://127.0.0.1:8080", "fixture"))
    projects = ProjectChats(accounts)
    project = projects.create("alpha", "Selected")
    first = projects.create_chat("alpha", project, 0)
    second = projects.create_chat("alpha", project, 1)
    projects.append_chat("alpha", project, 2, first, 0, "Straße %_ notice", "One",
                         requested_model="fixture", model_alias="default")
    projects.append_chat("alpha", project, 2, first, 1, "Follow up", "STRASSE %_ notice",
                         requested_model="fixture", model_alias="default")
    projects.append_chat("alpha", project, 2, second, 0, "No match", "Other",
                         requested_model="fixture", model_alias="default")
    return accounts, projects, project, first, second


def test_search_is_literal_casefolded_metadata_only_and_truncated(data):
    _, p, project, first, _ = data
    assert p.search_chats("alpha", project, 2, "STRASSE %_") == {
        "revision": 2, "matches": [
            {"conversation": first, "conversation_revision": 2, "sequence": 1},
            {"conversation": first, "conversation_revision": 2, "sequence": 2},
        ], "truncated": False,
    }
    result = p.search_chats("alpha", project, 2, "%_", limit=1)
    assert [x["sequence"] for x in result["matches"]] == [1]
    assert result["truncated"] is True
    assert p.search_chats("alpha", project, 2, "Straße %x")["matches"] == []


def test_search_never_uses_other_projects_or_personal_history(data):
    accounts, p, project, _, _ = data
    other = p.create("alpha", "Other")
    other_chat = p.create_chat("alpha", other, 0)
    p.append_chat("alpha", other, 1, other_chat, 0, "boundary word", "",
                  requested_model="fixture", model_alias="default")
    history = HistoryStore(accounts)
    personal = history.create("alpha")
    history.append("alpha", personal, 0, "boundary word", "")
    assert p.search_chats("alpha", project, 2, "boundary word")["matches"] == []
    with pytest.raises(HistoryError):
        p.search_chats("beta", project, 2, "notice")
    with pytest.raises(HistoryError, match="Project changed"):
        p.search_chats("alpha", project, 1, "notice")


@pytest.mark.parametrize("query,limit", [
    ("", 1), (" ", 1), ("bad\x00", 1), ("é" * 129, 1), ("notice", 0),
    ("notice", 17), ("notice", True),
])
def test_invalid_search_inputs(data, query, limit):
    _, p, project, _, _ = data
    with pytest.raises(HistoryError):
        p.search_chats("alpha", project, 2, query, limit=limit)


def test_search_preserves_storage_budget(data, monkeypatch):
    _, p, project, _, _ = data
    monkeypatch.setattr("goreecloud_ai.project_chats.MAX_CHAT_BYTES", 1)
    with pytest.raises(HistoryError, match="capacity exceeded"):
        p.search_chats("alpha", project, 2, "notice")


def test_module_cli_search_without_token_or_text_excerpts(data):
    accounts, _, project, first, _ = data
    env = {k: v for k, v in os.environ.items() if not k.startswith("GCAI_")}
    cli = [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir", str(accounts.root),
           "project-chat-search", "--id", "alpha", "--project", project, "--revision", "2", "--limit", "1"]
    result = subprocess.run(cli, input=b"STRASSE\r\n", capture_output=True, env=env, timeout=10)
    assert result.returncode == 0, result.stderr
    assert json.loads(result.stdout) == {"revision": 2, "matches": [
        {"conversation": first, "conversation_revision": 2, "sequence": 1},
    ], "truncated": True}
    for invalid in (b"\xff", b"x" * 257, b"x" * 256 + b"\rX", b"x" * 256 + b"\r\nextra"):
        result = subprocess.run(cli, input=invalid, capture_output=True, env=env, timeout=10)
        assert result.returncode == 1
        assert result.stdout == b""
