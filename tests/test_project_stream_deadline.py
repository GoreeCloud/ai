"""Project-context adoption of bounded SSE; synthetic data only."""
import hashlib
import json
from unittest.mock import patch

import pytest

from goreecloud_ai.gateway import ModelGateway
from goreecloud_ai.history import HistoryStore
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.project_models import ProjectModels
from goreecloud_ai.project_sources import ProjectSources
from test_scoped_stream_deadline import provider, make_fixture, run


def make_project(tmp_path, monkeypatch, url):
    store, args = make_fixture(tmp_path, monkeypatch, url)
    p = ProjectChats(store)
    project = p.create("personal", "Fixture project")
    chat = p.create_chat("personal", project, 0)
    p.set_instructions("personal", project, 1, "Use simple language.")
    source = ProjectSources(store).add("personal", project, 2, title="Fixture",
                                       provenance="synthetic", body="Reviewed fixture source.")
    ProjectModels(store).set_model("personal", project, 3, "project-model", streaming=True)
    p.append_chat("personal", project, 4, chat, 0, "old project question", "old project answer",
                  requested_model="project-model", model_alias="project-default", project_model=True)
    personal = HistoryStore(store)
    other = personal.create("personal")
    personal.append("personal", other, 0, "unrelated personal", "unrelated answer")
    args += ["--project-context", project, "4", "--project-conversation", chat,
             "--project-instructions", "--project-source", source, "--resume"]
    return store, p, project, chat, source, personal, other, args


def test_project_completion_preserves_scope_and_provenance(tmp_path, monkeypatch):
    with provider("normal") as (url, requests):
        store, p, project, chat, source, personal, other, args = make_project(tmp_path, monkeypatch, url)
        assert run(args) == 0
        assert len(requests) == 1
        token, payload = requests[0]
        assert token == "Bearer fixture-token" and payload["model"] == "project-model"
        assert payload["messages"][:2] == [
            {"role": "user", "content": "old project question"},
            {"role": "assistant", "content": "old project answer"}]
        context = json.loads(payload["messages"][-1]["content"].split("\n",1)[1])
        assert context["current_request"] == "question"
        assert context["project_context"]["instructions"] == "Use simple language."
        assert context["project_context"]["references"][0]["copy"]["id"] == source
        assert "unrelated personal" not in json.dumps(payload)
        revision, records = p.read_chat("personal", project, chat)
        assert revision == 2
        assert records[-1]["user"] == "question" and records[-1]["assistant"] == "fixture answer"
        meta = records[-1]["provenance"]
        assert meta["project_revision"] == 4 and meta["instructions_included"] is True
        assert meta["requested_model"] == "project-model" and meta["model_scope"] == "project"
        assert meta["source_refs"] == [{"id": source, "sha256": hashlib.sha256(b"Reviewed fixture source.").hexdigest()}]
        assert personal.read("personal", other) == (1, [("unrelated personal", "unrelated answer")])


@pytest.mark.parametrize("mode", ["late", "incomplete"])
def test_project_failed_stream_does_not_save(tmp_path, monkeypatch, capsys, mode):
    with provider(mode) as (url, requests):
        _, p, project, chat, _, personal, other, args = make_project(tmp_path, monkeypatch, url)
        before = p.read_chat("personal", project, chat)
        assert run(args) == 1
        assert p.read_chat("personal", project, chat) == before
        assert personal.read("personal", other)[0] == 1
        out = capsys.readouterr()
        assert out.out == "fixture answer" and "GoreeCloud AI:" in out.err
        assert len(requests) == 1


@pytest.mark.parametrize("change", ["project", "model", "chat"])
def test_project_change_rejects_completion(tmp_path, monkeypatch, change):
    with provider("normal") as (url, requests):
        store, p, project, chat, _, _, _, args = make_project(tmp_path, monkeypatch, url)
        original = ModelGateway.stream_chat_with_history_and_deadline
        def changed(self, *a, **kw):
            yield from original(self, *a, **kw)
            if change == "project":
                p.set_instructions("personal", project, 4, "Changed instruction.")
            elif change == "model":
                ProjectModels(store).set_model("personal", project, 4, "replacement", streaming=True)
            else:
                p.append_chat("personal", project, 4, chat, 1, "concurrent", "answer",
                              requested_model="project-model", model_alias="project-default", project_model=True)
        with patch.object(ModelGateway, "stream_chat_with_history_and_deadline", changed):
            assert run(args) == 1
        revision, records = p.read_chat("personal", project, chat)
        assert revision == (2 if change == "chat" else 1)
        assert all(r["user"] != "question" for r in records)
        assert len(requests) == 1


@pytest.mark.parametrize("case", ["wrong-account", "stale", "private", "personal-history", "alias"])
def test_invalid_project_scope_before_request(tmp_path, monkeypatch, case):
    with provider("normal") as (url, requests):
        _, p, project, chat, _, _, other, args = make_project(tmp_path, monkeypatch, url)
        if case == "wrong-account":
            args[args.index("--id")+1] = "other"
        elif case == "stale":
            args[args.index("--project-context")+2] = "3"
        elif case == "private":
            args += ["--private"]
        elif case == "personal-history":
            args += ["--conversation", other]
        else:
            args += ["--model-alias", "default"]
        assert run(args) == 1 and not requests
        assert p.read_chat("personal", project, chat)[0] == 1


def test_unsaved_project_scope_no_append(tmp_path, monkeypatch):
    with provider("normal") as (url, requests):
        _, p, project, chat, _, _, _, args = make_project(tmp_path, monkeypatch, url)
        index = args.index("--project-conversation")
        del args[index:index+2]
        args.remove("--resume")
        assert run(args) == 0 and len(requests) == 1
        assert p.read_chat("personal", project, chat)[0] == 1
        assert len(requests[0][1]["messages"]) == 1
