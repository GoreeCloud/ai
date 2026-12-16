import io
import json
from unittest.mock import patch

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.agents import AgentProfiles
from goreecloud_ai.history import HistoryError
from goreecloud_ai.mcp_profiles import MCPProfiles
from goreecloud_ai.mcp_review import MCPToolReview, parse_manifest, MAX_MANIFEST_BYTES
from goreecloud_ai.projects import ProjectStore


def tool(name,description="Read a supplied note"):
    return {"name":name,"description":description,"inputSchema":{"type":"object","properties":{"note":{"type":"string"}}},
            "annotations":{"readOnlyHint":True}}


def manifest(*tools):
    return json.dumps({"tools":list(tools)}).encode()


@pytest.fixture
def state(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    a.add(Account("alpha","Alpha","http://127.0.0.1:8080","fixture"))
    a.add(Account("beta","Beta","http://127.0.0.1:8080","fixture"))
    p=ProjectStore(a).create("alpha","Research")
    other=ProjectStore(a).create("alpha","Other")
    agent=AgentProfiles(a).create_agent("alpha",p,0,name="Reader",purpose="Review notes")
    r=MCPToolReview(a)
    identifier=r.add("alpha",p,agent,0,label="Notes",endpoint="https://example.org/mcp")
    return a,r,p,other,agent,identifier


def test_order_independent_fingerprints_and_untrusted_claims():
    a,b=tool("read_note"),tool("list_notes")
    result=parse_manifest(manifest(a,b))
    assert result==parse_manifest(manifest(b,dict(reversed(list(a.items())))))
    assert all(not x["claims_verified"] and not x["execution_available"] for x in result["tools"])
    assert result["tools"][1]["annotations"]=={"readOnlyHint":True}
    assert parse_manifest(manifest(a|{"vendorField":"new"},b))["manifest_digest"]!=result["manifest_digest"]


@pytest.mark.parametrize("raw",[b'{"tools":[],"nextCursor":"more"}',
    b'{"tools":[],"tools":[]}',b'{"tools":[{"name":"a","name":"b"}]}',
    manifest(tool("same"),tool("same")),manifest(tool("bad name")),
    manifest(tool("a")|{"inputSchema":{"type":"string"}}),
    manifest(tool("a")|{"description":False}),manifest(tool("a")|{"annotations":[]}),
    manifest(tool("a")|{"description":"bad\x1b"}), b'{"tools":[NaN]}',
    manifest(*(tool("t"+str(i)) for i in range(65))),
    b"x"*(MAX_MANIFEST_BYTES+1),b"\xff",b"["*1000])
def test_reject_invalid_or_incomplete_manifests(raw):
    with pytest.raises(HistoryError):
        parse_manifest(raw)


def test_review_diff_revision_and_no_payload_retention(state):
    _,r,p,_,g,i=state
    initial=manifest(tool("read_note","Private description"),tool("list_notes"))
    args=("alpha",p,g,1,i)
    preview=r.preview(*args,initial)
    assert preview["added"]==["list_notes","read_note"] and not preview["baseline_current"]
    with pytest.raises(HistoryError):
        r.record(*args,initial,expected_digest="wrong")
    result=r.record(*args,initial,expected_digest=preview["manifest_digest"])
    assert result["revision"]==2 and result["tool_count"]==2
    with r.history._db() as db:
        stored=db.execute("SELECT fingerprints FROM ai_mcp_tool_reviews").fetchone()[0]
        assert "Private description" not in stored and "inputSchema" not in stored
    changed=manifest(tool("read_note","Changed"),tool("find_note"))
    diff=r.preview("alpha",p,g,2,i,changed)
    assert diff["baseline_current"]
    assert diff["added"]==["find_note"] and diff["removed"]==["list_notes"] and diff["changed"]==["read_note"]
    with pytest.raises(HistoryError):
        r.record(*args,initial,expected_digest=preview["manifest_digest"])
    r.update("alpha",p,g,2,i,endpoint="https://example.org/new")
    diff=r.preview("alpha",p,g,3,i,changed)
    assert not diff["baseline_current"] and diff["status"]=="disabled"
    assert not diff["execution_available"]
    r.forget_review("alpha",p,g,3,i)
    assert r.preview("alpha",p,g,4,i,changed)["added"]==["find_note","read_note"]


def test_scope_and_cascade_cleanup(state):
    _,r,p,other,g,i=state
    raw=manifest(tool("read_note"))
    preview=r.preview("alpha",p,g,1,i,raw)
    r.record("alpha",p,g,1,i,raw,expected_digest=preview["manifest_digest"])
    for args in [("beta",p,g,2,i),("alpha",other,g,2,i),("alpha",p,None,2,i),("alpha",None,None,2,i)]:
        with pytest.raises(HistoryError):
            r.preview(*args,raw)
    r.remove("alpha",p,g,2,i)
    with r.history._db() as db:
        assert db.execute("SELECT COUNT(*) FROM ai_mcp_tool_reviews").fetchone()[0]==0


def test_cli_review_workflow(state,capsys):
    a,r,p,_,g,i=state
    base=["--state-dir",str(a.root)]
    scope=["--id","alpha","--project",p,"--agent",g,"--connection",i]
    raw=manifest(tool("read_note"))
    def run(action,revision,*extra):
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(raw))):
            assert main(base+[action,*scope,"--revision",str(revision),*extra])==0
        return capsys.readouterr().out.strip()
    preview=json.loads(run("mcp-tools-preview",1))
    result=json.loads(run("mcp-tools-record",1,"--expected-digest",preview["manifest_digest"],"--confirm-review"))
    assert result["revision"]==2 and result["qualification"]=="not-assessed"
    run("mcp-tools-forget",2)
    assert json.loads(run("mcp-tools-preview",3))["added"]==["read_note"]


def test_corrupt_baseline_is_rejected(state):
    _,r,p,_,g,i=state
    raw=manifest(tool("read_note"))
    preview=r.preview("alpha",p,g,1,i,raw)
    r.record("alpha",p,g,1,i,raw,expected_digest=preview["manifest_digest"])
    with r.history._db() as db:
        db.execute("UPDATE ai_mcp_tool_reviews SET fingerprints='{}'")
    with pytest.raises(HistoryError,match="fingerprint"):
        r.preview("alpha",p,g,2,i,raw)


@pytest.mark.parametrize("corruption", ["duplicate-key", "binary-json"])
def test_noncanonical_stored_fingerprint_is_rejected(state, corruption):
    _, r, p, _, g, i = state
    raw = manifest(tool("read_note"))
    preview = r.preview("alpha", p, g, 1, i, raw)
    r.record("alpha", p, g, 1, i, raw,
             expected_digest=preview["manifest_digest"])
    with r.history._db() as db:
        encoded = db.execute("SELECT fingerprints FROM ai_mcp_tool_reviews").fetchone()[0]
        invalid = encoded[:-1] + "," + encoded[1:] if corruption == "duplicate-key" else encoded.encode("utf-8")
        db.execute("UPDATE ai_mcp_tool_reviews SET fingerprints=?", (invalid,))
    with pytest.raises(HistoryError, match="fingerprint"):
        r.preview("alpha", p, g, 2, i, raw)


def test_status_lifecycle_and_empty_inventory(state):
    _, r, p, _, g, i = state
    args = ("alpha", p, g)
    missing = r.status(*args, 1, i)
    assert missing == {
        "revision": 1, "connection": i, "status": "unconnected",
        "review_status": "unreviewed", "review_revision": None,
        "manifest_digest": None, "tool_count": None,
        "qualification": "not-assessed", "execution_available": False,
    }
    raw = manifest()
    digest = r.preview(*args, 1, i, raw)["manifest_digest"]
    r.record(*args, 1, i, raw, expected_digest=digest)
    reviewed = r.status(*args, 2, i)
    assert reviewed == missing | {
        "revision": 2, "review_status": "current", "review_revision": 2,
        "manifest_digest": digest, "tool_count": 0,
    }
    assert r.status(*args, 2, i) == reviewed
    r.set_disabled(*args, 2, i, disabled=True)
    assert r.status(*args, 3, i) == reviewed | {
        "revision": 3, "status": "disabled", "review_status": "outdated",
    }
    r.forget_review(*args, 3, i)
    assert r.status(*args, 4, i) == missing | {"revision": 4, "status": "disabled"}


def test_status_minimal_scope_and_stale_revision(state):
    _, r, p, other, g, i = state
    raw = manifest(tool("private_tool_name", "Private description"))
    args = ("alpha", p, g)
    digest = r.preview(*args, 1, i, raw)["manifest_digest"]
    r.record(*args, 1, i, raw, expected_digest=digest)
    result = r.status(*args, 2, i)
    assert result["tool_count"] == 1
    assert set(result) == {"revision", "connection", "status", "review_status",
                           "review_revision", "manifest_digest", "tool_count",
                           "qualification", "execution_available"}
    assert "private_tool_name" not in json.dumps(result)
    for forbidden in [( "beta", p, g, 2, i), ("alpha", other, g, 2, i),
                      ("alpha", p, None, 2, i), ("alpha", p, g, 1, i)]:
        with pytest.raises(HistoryError):
            r.status(*forbidden)
    r.remove(*args, 2, i)
    with pytest.raises(HistoryError):
        r.status(*args, 3, i)


@pytest.mark.parametrize("corruption", ["fingerprint", "future-revision"])
def test_status_rejects_corrupt_review(state, corruption):
    _, r, p, _, g, i = state
    raw = manifest(tool("note"))
    args = ("alpha", p, g)
    digest = r.preview(*args, 1, i, raw)["manifest_digest"]
    r.record(*args, 1, i, raw, expected_digest=digest)
    with r.history._db() as db:
        if corruption == "fingerprint":
            db.execute("UPDATE ai_mcp_tool_reviews SET fingerprints='{}'")
        else:
            db.execute("UPDATE ai_mcp_tool_reviews SET definition_revision=999")
    with pytest.raises(HistoryError, match="stored review"):
        r.status(*args, 2, i)


def test_status_cli_without_stdin(state, capsys):
    a, _, p, _, g, i = state
    with patch("goreecloud_ai.account_cli.sys.stdin", None):
        assert main(["--state-dir", str(a.root), "mcp-tools-status", "--id", "alpha",
                     "--project", p, "--agent", g, "--connection", i,
                     "--revision", "1"]) == 0
    result = json.loads(capsys.readouterr().out)
    assert result["review_status"] == "unreviewed"
    assert not result["execution_available"]


def test_summary_empty_and_scope_isolation(state):
    _, r, p, other, g, i = state
    empty = r.summary("alpha", other, None, 0)
    assert empty["scope"] == "project"
    assert empty["connections"] == []
    assert empty["review_counts"] == {"unreviewed": 0, "current": 0, "outdated": 0}
    for args in [("alpha", p, None, 0), ("alpha", None, None, 0),
                 ("beta", None, None, 0)]:
        assert r.summary(*args)["connections"] == []
    with pytest.raises(HistoryError):
        r.summary("beta", p, g, 1)
    result = r.summary("alpha", p, g, 1)
    assert result["scope"] == "agent"
    assert result["connections"] == [r.status("alpha", p, g, 1, i)]
    assert result["review_counts"]["unreviewed"] == 1
    assert not result["execution_available"]


def test_summary_mixed_states_and_minimal_output(state):
    _, r, p, _, g, i = state
    args = ("alpha", p, g)
    j = r.add(*args, 1, label="A private label", endpoint="https://example.org/private")
    k = r.add(*args, 2, label="Z third", endpoint="https://example.org/third")
    raw = manifest(tool("private_tool"))
    digest = r.preview(*args, 3, i, raw)["manifest_digest"]
    r.record(*args, 3, i, raw, expected_digest=digest)
    r.set_disabled(*args, 4, i, disabled=True)
    empty = manifest()
    digest = r.preview(*args, 5, j, empty)["manifest_digest"]
    r.record(*args, 5, j, empty, expected_digest=digest)
    result = r.summary(*args, 6)
    assert result["review_counts"] == {"unreviewed": 1, "current": 1, "outdated": 1}
    assert result["connections"] == [r.status(*args, 6, c) for c in (j, i, k)]
    assert result["connections"][1]["status"] == "disabled"
    assert result["connections"][0]["tool_count"] == 0
    assert result["connections"][2]["tool_count"] is None
    assert all(x not in json.dumps(result) for x in ("private_tool", "private label", "example.org"))
    assert r.summary(*args, 6) == result
    with pytest.raises(HistoryError):
        r.summary(*args, 5)


@pytest.mark.parametrize("corruption", ["fingerprint", "future-revision"])
def test_summary_refuses_corruption(state, corruption):
    _, r, p, _, g, i = state
    args = ("alpha", p, g)
    raw = manifest(tool("note"))
    digest = r.preview(*args, 1, i, raw)["manifest_digest"]
    r.record(*args, 1, i, raw, expected_digest=digest)
    r.add(*args, 2, label="Other", endpoint="https://example.org/other")
    with r.history._db() as db:
        if corruption == "fingerprint":
            db.execute("UPDATE ai_mcp_tool_reviews SET fingerprints='{}'")
        else:
            db.execute("UPDATE ai_mcp_tool_reviews SET definition_revision=999")
    with pytest.raises(HistoryError):
        r.summary(*args, 3)


def test_summary_cli_without_stdin(state, capsys):
    a, _, p, _, g, i = state
    with patch("goreecloud_ai.account_cli.sys.stdin", None):
        assert main(["--state-dir", str(a.root), "mcp-tools-summary", "--id", "alpha",
                     "--project", p, "--agent", g, "--revision", "1"]) == 0
    result = json.loads(capsys.readouterr().out)
    assert result["review_counts"]["unreviewed"] == 1
    assert result["connections"][0]["connection"] == i
