import json
import os
import subprocess
import sys

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.project_chats import ProjectChats


@pytest.fixture
def saved(tmp_path):
    accounts = AccountStore(tmp_path / "profiles")
    for profile in ("alpha", "beta"):
        accounts.add(Account(profile, profile, "http://127.0.0.1:8080", "fixture"))
    projects = ProjectChats(accounts)
    project = projects.create("alpha", "Project")
    chat = projects.create_chat("alpha", project, 0)
    for i in range(3):
        projects.append_chat("alpha", project, 1, chat, i, f"Question {i}", f"Answer {i}",
                             requested_model="fixture", model_alias="default")
    return accounts, projects, project, chat


def test_fork_copies_prefix_and_preserves_provenance(saved):
    accounts, p, project, parent = saved
    original = p.read_chat("alpha", project, parent)
    child = p.fork_chat("alpha", project, 1, parent, 3, 2)
    assert child != parent
    assert p.read_chat("alpha", project, child) == (2, original[1][:2])
    assert p.read_chat("alpha", project, parent) == original
    assert p.chat_lineage("alpha", project, parent)["parent"] is None
    assert p.chat_lineage("alpha", project, child) == {
        "revision": 2, "conversation_revision": 2,
        "parent": {"conversation": parent, "conversation_revision": 3, "through": 2}}
    p.append_chat("alpha", project, 2, child, 2, "New branch", "New answer",
                  requested_model="fixture", model_alias="default")
    assert p.read_chat("alpha", project, parent) == original
    assert p.read_chat("alpha", project, child)[1][-1]["user"] == "New branch"
    assert HistoryStore(accounts).list("alpha") == []


def test_empty_and_nested_branches(saved):
    _, p, project, parent = saved
    empty = p.fork_chat("alpha", project, 1, parent, 3, 0)
    assert p.read_chat("alpha", project, empty) == (0, [])
    nested = p.fork_chat("alpha", project, 2, empty, 0, 0)
    assert p.chat_lineage("alpha", project, nested)["parent"] == {
        "conversation": empty, "conversation_revision": 0, "through": 0}
    assert p.read_chat("alpha", project, parent)[0] == 3


@pytest.mark.parametrize("through", [-1, 4, True, "1", None])
def test_invalid_prefix_no_change(saved, through):
    _, p, project, parent = saved
    with pytest.raises(HistoryError):
        p.fork_chat("alpha", project, 1, parent, 3, through)
    assert p.read("alpha", project)["revision"] == 1
    assert p.list_chats("alpha", project) == [{"id": parent, "revision": 3}]


def test_stale_and_wrong_scope_refused(saved):
    _, p, project, parent = saved
    other = p.create("alpha", "Other")
    for args in [
        ("beta", project, 1, parent, 3, 1),
        ("alpha", other, 0, parent, 3, 1),
        ("alpha", project, 0, parent, 3, 1),
        ("alpha", project, 1, parent, 2, 1),
    ]:
        with pytest.raises(HistoryError):
            p.fork_chat(*args)
    with pytest.raises(HistoryError):
        p.chat_lineage("beta", project, parent)
    with pytest.raises(HistoryError):
        p.chat_lineage("alpha", other, parent)
    assert p.read("alpha", project)["revision"] == 1
    assert p.list_chats("alpha", project) == [{"id": parent, "revision": 3}]


@pytest.mark.parametrize("bound,value", [("MAX_CHATS", 1), ("MAX_CHAT_BYTES", 1)])
def test_capacity_rolls_back(saved, monkeypatch, bound, value):
    _, p, project, parent = saved
    monkeypatch.setattr("goreecloud_ai.project_chats." + bound, value)
    with pytest.raises(HistoryError):
        p.fork_chat("alpha", project, 1, parent, 3, 1)
    assert p.read("alpha", project)["revision"] == 1
    assert p.list_chats("alpha", project) == [{"id": parent, "revision": 3}]


def test_missing_prefix_refused(saved):
    _, p, project, parent = saved
    with p.history._db() as db:
        db.execute("DELETE FROM project_chat_turns WHERE account=? AND project=? AND chat=? AND seq=2",
                   ("alpha", project, parent))
    with pytest.raises(HistoryError, match="prefix unavailable"):
        p.fork_chat("alpha", project, 1, parent, 3, 3)
    assert p.read("alpha", project)["revision"] == 1


def test_cli_fork_lineage_and_selective_export(saved):
    accounts, p, project, parent = saved
    env = {k: v for k, v in os.environ.items() if not k.startswith("GCAI_")}
    base = [sys.executable, "-m", "goreecloud_ai", "accounts",
            "--state-dir", str(accounts.root)]
    def run(command, chat, *extra, success=True):
        result = subprocess.run(base + [command, "--id", "alpha", "--project", project,
                                "--project-conversation", chat, *extra],
                                capture_output=True, env=env, timeout=10)
        assert result.returncode == (0 if success else 1), result.stderr
        if not success:
            assert result.stdout == b""
        return result.stdout
    child = run("project-chat-fork", parent, "--revision", "1", "--conversation-revision",
                "3", "--through", "1").decode().strip()
    assert json.loads(run("project-chat-lineage", child))["parent"]["conversation"] == parent
    assert json.loads(run("project-chat-share-copy", child, "--revision", "2",
                          "--conversation-revision", "1", "--turn", "1"))["turns"] == [
        {"user": "Question 0", "assistant": "Answer 0"}]
    run("project-chat-fork", parent, "--revision", "1", "--conversation-revision",
        "3", "--through", "1", success=False)


def test_copy_budget_counts_duplicate_payload_and_provenance(saved, monkeypatch):
    _, p, project, parent = saved
    with p.history._db() as db:
        used = db.execute(
            "SELECT SUM(length(CAST(prompt AS BLOB))+length(CAST(answer AS BLOB))"
            "+length(CAST(provenance AS BLOB))) FROM project_chat_turns "
            "WHERE account=? AND project=?", ("alpha", project)).fetchone()[0]
    monkeypatch.setattr("goreecloud_ai.project_chats.MAX_CHAT_BYTES", used)
    with pytest.raises(HistoryError, match="byte capacity"):
        p.fork_chat("alpha", project, 1, parent, 3, 1)
    assert p.read("alpha", project)["revision"] == 1
    child = p.fork_chat("alpha", project, 1, parent, 3, 0)
    assert p.read_chat("alpha", project, child) == (0, [])


def test_competing_forks_use_revision_compare_and_swap(saved):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Barrier
    _, p, project, parent = saved
    barrier = Barrier(2)
    def attempt():
        barrier.wait(timeout=5)
        try:
            return p.fork_chat("alpha", project, 1, parent, 3, 1)
        except HistoryError as exc:
            assert "Project changed" in str(exc)
            return None
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(lambda _: attempt(), range(2)))
    assert sum(r is not None for r in results) == 1
    assert p.read("alpha", project)["revision"] == 2
    assert len(p.list_chats("alpha", project)) == 2
