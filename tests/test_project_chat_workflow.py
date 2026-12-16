"""Cross-feature regression for the reviewed search, review and copy commands."""
import json
import os
import subprocess
import sys

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryStore
from goreecloud_ai.project_chats import ProjectChats


def test_project_search_review_export_revision_boundaries(tmp_path):
    accounts = AccountStore(tmp_path / "profiles")
    for profile in ("alpha", "beta"):
        accounts.add(Account(profile, profile, "http://127.0.0.1:8080", "fixture"))
    projects = ProjectChats(accounts)
    project = projects.create("alpha", "Selected")
    chat = projects.create_chat("alpha", project, 0)
    for index, question in enumerate(("Unrelated private turn", "Selected needle")):
        projects.append_chat("alpha", project, 1, chat, index, question,
                             f"Reply {index}", requested_model="fixture",
                             model_alias="default")
    env = {key: value for key, value in os.environ.items()
           if not key.startswith("GCAI_")}
    base = [sys.executable, "-m", "goreecloud_ai", "accounts",
            "--state-dir", str(accounts.root)]

    def run(command, args, data=b"", ok=True):
        result = subprocess.run(base + [command] + args, input=data,
                                capture_output=True, env=env, timeout=10)
        assert result.returncode == (0 if ok else 1), result.stderr
        if not ok:
            assert result.stdout == b""
            assert b"Selected needle" not in result.stderr
            assert b"Unrelated private turn" not in result.stderr
        return result.stdout

    scope = ["--id", "alpha", "--project", project, "--revision", "1"]
    search = json.loads(run("project-chat-search", scope, b"needle"))
    assert search == {"revision": 1, "matches": [
        {"conversation": chat, "conversation_revision": 2, "sequence": 2}
    ], "truncated": False}
    hit = search["matches"][0]
    selected = scope + ["--project-conversation", hit["conversation"],
                        "--conversation-revision", str(hit["conversation_revision"]),
                        "--turn", str(hit["sequence"])]
    review = json.loads(run("project-chat-turn-show", selected))
    assert review["turn"] == {"sequence": 2, "user": "Selected needle",
                              "assistant": "Reply 1"}
    exported = run("project-chat-share-copy", selected)
    assert json.loads(exported) == {
        "format": "goreecloud-ai-chat-copy", "version": 1,
        "turns": [{"user": "Selected needle", "assistant": "Reply 1"}],
    }
    received = run("history-import-copy", ["--id", "beta"], exported).decode().strip()
    assert HistoryStore(accounts).read("beta", received) == (
        1, [("Selected needle", "Reply 1")])
    assert projects.read_chat("alpha", project, chat)[0] == 2

    projects.append_chat("alpha", project, 1, chat, 2, "New turn", "New reply",
                         requested_model="fixture", model_alias="default")
    for command in ("project-chat-turn-show", "project-chat-share-copy"):
        run(command, selected, ok=False)
    fresh = json.loads(run("project-chat-search", scope, b"needle"))
    assert fresh["matches"][0]["conversation_revision"] == 3
    selected[selected.index("--conversation-revision") + 1] = "3"
    projects.rename("alpha", project, 1, "Renamed")
    run("project-chat-search", scope, b"needle", ok=False)
    for command in ("project-chat-turn-show", "project-chat-share-copy"):
        run(command, selected, ok=False)
    assert HistoryStore(accounts).read("beta", received)[0] == 1
