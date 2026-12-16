import json
import os
import subprocess
import sys

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError
from goreecloud_ai.project_chats import ProjectChats


@pytest.fixture
def saved(tmp_path):
    accounts = AccountStore(tmp_path / "profiles")
    for name in ("alpha", "beta"):
        accounts.add(Account(name, name, "http://127.0.0.1:8080", "fixture"))
    p = ProjectChats(accounts)
    selected = p.create("alpha", "Selected")
    chat = p.create_chat("alpha", selected, 0)
    p.append_chat("alpha", selected, 1, chat, 0, "Private first turn", "Do not include",
                  requested_model="fixture", model_alias="default")
    p.append_chat("alpha", selected, 1, chat, 1, "Selected question", "Selected answer",
                  requested_model="fixture", model_alias="default")
    return accounts, p, selected, chat


def test_read_only_selected_turn(saved):
    _, p, project, chat = saved
    assert p.read_turn("alpha", project, 1, chat, 2, 2) == {
        "revision": 1, "conversation_revision": 2, "turn": {
            "sequence": 2, "user": "Selected question", "assistant": "Selected answer",
        },
    }
    assert p.read_chat("alpha", project, chat)[0] == 2
    assert p.read("alpha", project)["revision"] == 1


def test_wrong_scope_and_unavailable_turn(saved):
    _, p, project, chat = saved
    other = p.create("alpha", "Other")
    for args in [("beta", project, 1, chat, 2, 2), ("alpha", other, 0, chat, 2, 2)]:
        with pytest.raises(HistoryError):
            p.read_turn(*args)
    with pytest.raises(HistoryError, match="turn unavailable"):
        p.read_turn("alpha", project, 1, chat, 2, 3)


def test_new_turn_and_workspace_change_invalidate_review(saved):
    _, p, project, chat = saved
    p.append_chat("alpha", project, 1, chat, 2, "Third question", "",
                  requested_model="fixture", model_alias="default")
    with pytest.raises(HistoryError, match="conversation changed"):
        p.read_turn("alpha", project, 1, chat, 2, 2)
    p.rename("alpha", project, 1, "Renamed")
    with pytest.raises(HistoryError, match="Project changed"):
        p.read_turn("alpha", project, 1, chat, 3, 2)
    assert p.read_turn("alpha", project, 2, chat, 3, 2)["turn"]["assistant"] == "Selected answer"


@pytest.mark.parametrize("turn", [0, 101, True, "1"])
def test_invalid_turn_reference(saved, turn):
    _, p, project, chat = saved
    with pytest.raises(HistoryError, match="turn number"):
        p.read_turn("alpha", project, 1, chat, 2, turn)


def test_actual_cli_only_outputs_selected_text_and_refuses_stale(saved):
    accounts, _, project, chat = saved
    env = {k: v for k, v in os.environ.items() if not k.startswith("GCAI_")}
    cmd = [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir", str(accounts.root),
           "project-chat-turn-show", "--id", "alpha", "--project", project, "--revision", "1",
           "--project-conversation", chat, "--turn", "2", "--conversation-revision"]
    actual = subprocess.run(cmd + ["2"], capture_output=True, env=env, timeout=10)
    assert actual.returncode == 0
    assert json.loads(actual.stdout) == {"revision": 1, "conversation_revision": 2, "turn": {
        "sequence": 2, "user": "Selected question", "assistant": "Selected answer",
    }}
    stale = subprocess.run(cmd + ["1"], capture_output=True, env=env, timeout=10)
    assert stale.returncode == 1 and stale.stdout == b""
    assert b"Selected answer" not in stale.stderr
