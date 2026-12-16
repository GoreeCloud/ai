import json
import os
import subprocess
import sys
from html.parser import HTMLParser

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.share_view import render_chat_copy


def copy(user="hello", assistant="world"):
    return json.dumps({"format": "goreecloud-ai-chat-copy", "version": 1,
                       "turns": [{"user": user, "assistant": assistant}]})


class Elements(HTMLParser):
    def __init__(self):
        super().__init__()
        self.elements = []
        self.data = []

    def handle_starttag(self, tag, attrs):
        self.elements.append((tag, dict(attrs)))

    def handle_data(self, data):
        self.data.append(data)


def test_passive_html_escapes_untrusted_messages():
    malicious = '</div><script>alert(1)</script><img src="https://example.test/tracker">\n& "quoted"'
    output = render_chat_copy(copy(malicious, "literal\u202e text\x00"))
    parser = Elements()
    parser.feed(output)
    assert malicious in "".join(parser.data)
    assert "\\u{202e}" in output and "\\u{0}" in output
    assert {tag for tag, _ in parser.elements}.isdisjoint(
        {"script", "img", "iframe", "object", "embed", "form", "a", "link"})
    assert all(not any(key.startswith("on") or key in {"src", "href"} for key in attrs)
               for _, attrs in parser.elements)
    assert "default-src 'none'" in output
    assert "No account required" in output


@pytest.mark.parametrize("raw", [
    "", "null", '{"format":"goreecloud-ai-chat-copy","format":"duplicate","version":1,"turns":[]}',
    copy("", "answer"), copy("x", "y"*1048577), copy("\ud800", "answer"),
    json.dumps({"format": "goreecloud-ai-chat-copy", "version": True, "turns": [{"user":"u","assistant":"a"}]}),
    json.dumps({"format": "goreecloud-ai-chat-copy", "version": 1, "turns": [{"user":"u","assistant":"a","secret":"x"}]}),
])
def test_rejects_invalid_copies(raw):
    with pytest.raises(HistoryError):
        render_chat_copy(raw)


def test_rejects_aggregate_limit():
    raw = json.dumps({"format": "goreecloud-ai-chat-copy", "version": 1,
                      "turns": [{"user":"u", "assistant":"a"*1048576} for _ in range(4)]})
    with pytest.raises(HistoryError):
        render_chat_copy(raw)


@pytest.mark.parametrize("project_mode", [False, True])
def test_actual_cli_exports_selected_html_and_keeps_json_default(tmp_path, project_mode):
    accounts = AccountStore(tmp_path / "profiles")
    accounts.add(Account("alpha", "Alpha", "http://127.0.0.1:8080", "private-model"))
    if project_mode:
        p = ProjectChats(accounts)
        project = p.create("alpha", "Private workspace")
        chat = p.create_chat("alpha", project, 0)
        for i in range(2):
            p.append_chat("alpha", project, 1, chat, i, f"Question {i}", f"Answer {i}",
                          requested_model="private-model", model_alias="default")
        args = ["project-chat-share-copy", "--project", project, "--project-conversation", chat,
                "--revision", "1", "--conversation-revision", "2", "--turn", "2"]
        private = [project, chat, "Private workspace"]
    else:
        h = HistoryStore(accounts)
        chat = h.create("alpha")
        for i in range(2):
            h.append("alpha", chat, i, f"Question {i}", f"Answer {i}",
                     requested_model="private-model", model_alias="default")
        args = ["history-share-copy", "--conversation", chat, "--revision", "2", "--turn", "2"]
        private = [chat]
    base = [sys.executable, "-m", "goreecloud_ai", "accounts", "--state-dir", str(accounts.root)]
    env = {k: v for k, v in os.environ.items() if not k.startswith("GCAI_")}
    def run(arguments, *extra):
        return subprocess.run(base + arguments + ["--id", "alpha", *extra],
                              capture_output=True, env=env, timeout=10)
    html_result = run(args, "--format", "html")
    assert html_result.returncode == 0, html_result.stderr
    view = html_result.stdout.decode()
    assert "Question 1" in view and "Answer 1" in view
    assert "Question 0" not in view and "Answer 0" not in view
    assert all(value not in view for value in [*private, "private-model"])
    default = run(args)
    assert json.loads(default.stdout)["turns"] == [{"user": "Question 1", "assistant": "Answer 1"}]
    stale = args.copy()
    stale[stale.index("--revision")+1] = "0"
    refused = run(stale, "--format", "html")
    assert refused.returncode == 1 and not refused.stdout
