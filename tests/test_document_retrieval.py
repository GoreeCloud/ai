import hashlib
import io
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from unittest.mock import patch
import zipfile

import pytest

from goreecloud_ai.account_cli import main
from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.document_sources import DocumentSources, extract_document, MAX_DOCUMENT_BYTES
from goreecloud_ai.history import HistoryError, HistoryStore
from goreecloud_ai.projects import ProjectStore
from goreecloud_ai.project_sources import ProjectSources
from goreecloud_ai.project_models import ProjectModels
from goreecloud_ai.retrieval import ProjectRetrieval


def docx(xml):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", "<Types/>")
        z.writestr("word/document.xml", xml)
        z.writestr("word/_rels/document.xml.rels", "Untrusted external relationship")
    return output.getvalue()


XML = '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Orchard</w:t><w:tab/><w:t>Apples</w:t></w:r></w:p><w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p></w:body></w:document>'


@pytest.mark.parametrize("filename,raw,kind,body", [
    ("notes.md", b"# Orchard", "md", "# Orchard"),
    ("sample.HTML", b"<script>literal only</script>", "html", "<script>literal only</script>"),
    ("code.py", b"print('hello')", "py", "print('hello')"),
    ("note.txt", b"\xef\xbb\xbfHello", "txt", "Hello"),
    ("report.docx", docx(XML), "docx-text", "Orchard\tApples\nSecond paragraph"),
])
def test_passive_extract(filename, raw, kind, body):
    assert extract_document(filename, raw) == {"format":kind,"body":body}


@pytest.mark.parametrize("filename,raw", [
    ("../secret.txt", b"hello"), ("x.png", b"hello"), ("x.txt", b"\xff"),
    ("x.txt", b"\x00"), ("x.txt", b"x"*16385), ("x.docx", b"invalid"),
    ("x.docx", docx("<!DOCTYPE x [<!ENTITY foo 'bad'>]>"+XML)),
    ("x.docx", docx(XML.encode("utf-16"))),
    ("x.docx", docx(XML.replace("Orchard", "x"*16385))),
    ("x.docx", docx(XML.replace("Orchard", "x"*524289))),
    ("x.txt", b"x"*(MAX_DOCUMENT_BYTES+1)),
])
def test_invalid_documents_rejected(filename,raw):
    with pytest.raises(HistoryError):
        extract_document(filename,raw)


@pytest.fixture
def state(tmp_path):
    a=AccountStore(tmp_path/"profiles")
    for account in ("alpha","beta"):
        a.add(Account(account, account, "http://127.0.0.1:8080", "fixture"))
    p=ProjectStore(a)
    project=p.create("alpha","Orchard")
    other=p.create("alpha","Private")
    foreign=p.create("beta","Foreign")
    return a,project,other,foreign


def test_revisions_preserve_prior_source_and_scope(state):
    a,p,other,_=state
    s=DocumentSources(a)
    original=s.add("alpha",p,0,title="note.md",provenance="local-file:md",body="Original")
    new=s.revise_text("alpha",p,1,original,body="Updated")
    assert s.read_source("alpha",p,original)["body"]=="Original"
    assert s.read_source("alpha",p,new)["body"]=="Updated"
    assert s.lineage("alpha",p,new)["parent"]=={"id":original,"sha256":hashlib.sha256(b"Original").hexdigest()}
    assert s.lineage("alpha",p,original)["parent"] is None
    for args in [("alpha",p,1,new),("alpha",other,0,original),("beta",p,2,original)]:
        with pytest.raises(HistoryError):
            s.revise_text(*args,body="Invalid")
    assert ProjectStore(a).read("alpha",p)["revision"]==2
    assert ProjectStore(a).read("alpha",other)["revision"]==0


def test_docx_not_rewritten_and_capacity_rolls_back(state,monkeypatch):
    a,p,_,_=state
    s=DocumentSources(a)
    original=s.add("alpha",p,0,title="report.docx",provenance="local-file:docx-text",body="Extracted")
    with pytest.raises(HistoryError):
        s.revise_text("alpha",p,1,original,body="New")
    text=s.add("alpha",p,1,title="note.txt",provenance="local-file:txt",body="Old")
    monkeypatch.setattr("goreecloud_ai.project_sources.MAX_SOURCES",2)
    with pytest.raises(HistoryError):
        s.revise_text("alpha",p,2,text,body="New")
    assert len(s.inventory("alpha",p)["sources"])==2
    assert s.inventory("alpha",p)["revision"]==2


def test_retrieval_rank_hash_offsets_and_isolation(state):
    a,p,other,foreign=state
    s=ProjectSources(a)
    body="Unrelated "*110+"Orchard apples grow here. "+"z"*1100
    selected=s.add("alpha",p,0,title="Notes",provenance="Manual",body=body)
    s.add("alpha",p,1,title="Single match",provenance="Manual",body="Apples only")
    s.add("alpha",other,0,title="Excluded",provenance="Manual",body="Orchard apples PRIVATE")
    s.add("beta",foreign,0,title="Foreign",provenance="Manual",body="Orchard apples FOREIGN")
    r=ProjectRetrieval(a)
    result=r.retrieve("alpha",p,2,"Orchard apples")
    top=result["excerpts"][0]
    assert result["method"]=="lexical-v1" and top["id"]==selected and top["matched_terms"]==2
    assert body[top["start"]:top["end"]]==top["excerpt"]
    assert top["sha256"]==hashlib.sha256(body.encode()).hexdigest()
    assert "PRIVATE" not in json.dumps(result) and "FOREIGN" not in json.dumps(result)
    assert r.retrieve("alpha",p,2,"nonexistent")["excerpts"]==[]
    for args in [("alpha",p,1,"apples"),("beta",p,2,"apples")]:
        with pytest.raises(HistoryError):
            r.retrieve(*args)


def test_retrieval_refuses_corruption_and_inflight_change(state):
    a,p,_,_=state
    s=ProjectSources(a)
    source=s.add("alpha",p,0,title="Notes",provenance="Manual",body="Orchard apples")
    r=ProjectRetrieval(a)
    env={"GCAI_ACCOUNT_TOKEN_ALPHA":"fixture"}
    with patch("goreecloud_ai.gateway.ModelGateway.chat") as call:
        with pytest.raises(HistoryError):
            r.answer("alpha",p,1,"apples",env=env)
        with pytest.raises(HistoryError):
            r.answer("alpha",p,1,"missing",env=env,confirm_send=True)
        call.assert_not_called()
    def reply(*args):
        s.remove("alpha",p,1,source)
        return "Answer"
    with patch("goreecloud_ai.gateway.ModelGateway.chat",side_effect=reply):
        with pytest.raises(HistoryError):
            r.answer("alpha",p,1,"apples",env=env,confirm_send=True)
    new=s.add("alpha",p,2,title="New",provenance="Manual",body="Orchard")
    with s.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body='Changed' WHERE id=?",(new,))
    with pytest.raises(HistoryError,match="integrity"):
        r.retrieve("alpha",p,3,"orchard")


def test_actual_loopback_retrieval_request(tmp_path):
    requests=[]
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            requests.append((self.path,json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
            data=json.dumps({"choices":[{"message":{"content":"Orchard apples [1]"}}]}).encode()
            self.send_response(200)
            self.send_header("Content-Length",str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        def log_message(self,*args):
            pass
    with ThreadingHTTPServer(("127.0.0.1",0),Handler) as server:
        thread=Thread(target=server.serve_forever,daemon=True)
        thread.start()
        try:
            a=AccountStore(tmp_path/"profiles")
            a.add(Account("alpha","alpha",f"http://127.0.0.1:{server.server_port}","default"))
            p=ProjectStore(a).create("alpha","Research")
            ProjectModels(a).set_model("alpha",p,0,"project-model")
            ProjectSources(a).add("alpha",p,1,title="Note",provenance="Manual",body="Orchard apples")
            result=ProjectRetrieval(a).answer("alpha",p,2,"apples",env={"GCAI_ACCOUNT_TOKEN_ALPHA":"fixture"},confirm_send=True)
            assert result["answer"]=="Orchard apples [1]"
            assert result["references"][0]["citation"]==1
            assert requests[0][0]=="/v1/chat/completions"
            assert requests[0][1]["model"]=="project-model"
            assert "Orchard apples" in requests[0][1]["messages"][0]["content"]
            assert "untrusted data" in requests[0][1]["messages"][0]["content"]
            assert HistoryStore(a).list("alpha")==[]
        finally:
            server.shutdown()
            thread.join()


def test_cli_document_workflow(state,capsys):
    a,p,_,_=state
    base=["--state-dir",str(a.root)]
    def run(args,raw=b""):
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(raw))):
            assert main(base+args)==0
        return capsys.readouterr().out.strip()
    assert json.loads(run(["document-preview","--id","alpha","--filename","page.html"],b"<h1>Hello</h1>"))["body"]=="<h1>Hello</h1>"
    scoped=["--id","alpha","--project",p]
    identifier=run(["project-document-import",*scoped,"--revision","0","--filename","note.md"],b"# Apples")
    revised=run(["project-document-revise",*scoped,"--revision","1","--source",identifier],b"# Orchard apples")
    assert json.loads(run(["project-document-lineage",*scoped,"--source",revised]))["parent"]["id"]==identifier
    result=json.loads(run(["project-retrieve",*scoped,"--revision","2"],b"orchard"))
    assert result["excerpts"][0]["id"]==revised


def test_retrieval_excludes_superseded_versions_but_preserves_manual_review(state):
    a,p,_,_=state
    s=DocumentSources(a)
    original=s.add("alpha",p,0,title="note.md",provenance="local-file:md",body="Orchard old estimate")
    child=s.revise_text("alpha",p,1,original,body="Orchard updated estimate")
    r=ProjectRetrieval(a)
    assert r.retrieve("alpha",p,2,"orchard")["excerpts"][0]["id"]==child
    assert len(r.retrieve("alpha",p,2,"orchard")["excerpts"])==1
    assert r.retrieve("alpha",p,2,"old")["excerpts"]==[]
    assert s.read_source("alpha",p,original)["body"]=="Orchard old estimate"
    s.remove("alpha",p,2,child)
    assert r.retrieve("alpha",p,3,"old")["excerpts"][0]["id"]==original


@pytest.mark.parametrize("before,after", [
    ("Café\r\nold\nend", "Café\r\n新\nend"),
    ("abc", "abc!"), ("abc!", "abc"), ("same", "same"),
    ("abc", "xyz"), ("tail", "new tail"), ("new tail", "tail"),
])
def test_edit_preview_exact_span_and_reviewed_save(state, before, after):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.md",provenance="local-file:md",body=before)
    result = s.preview_edit("alpha",p,1,original,body=after)
    span = result["replacement"]
    assert before[span["start"]:span["old_end"]] == span["old_text"]
    assert after[span["start"]:span["new_end"]] == span["new_text"]
    assert before[:span["start"]] + span["new_text"] + before[span["old_end"]:] == after
    assert result["changed"] == (before != after)
    assert result["proposed_sha256"] == hashlib.sha256(after.encode()).hexdigest()
    assert result["proposed_bytes"] == len(after.encode())
    assert s.inventory("alpha",p)["revision"] == 1
    assert len(s.inventory("alpha",p)["sources"]) == 1
    new = s.revise_text("alpha",p,1,original,body=after,expected_plan=result["plan_digest"])
    assert s.read_source("alpha",p,new)["body"] == after
    assert s.read_source("alpha",p,original)["body"] == before


def test_edit_preview_stale_foreign_changed_plan_and_capacity(state, monkeypatch):
    a,p,other,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.txt",provenance="local-file:txt",body="Old")
    plan = s.preview_edit("alpha",p,1,original,body="New")
    for args in [("alpha",p,0,original),("alpha",other,0,original),("beta",p,1,original)]:
        with pytest.raises(HistoryError):
            s.preview_edit(*args,body="New")
    with pytest.raises(HistoryError,match="preview again"):
        s.revise_text("alpha",p,1,original,body="Different",expected_plan=plan["plan_digest"])
    assert s.inventory("alpha",p)["revision"] == 1
    same = s.add("alpha",p,1,title="other.txt",provenance="local-file:txt",body="Old")
    with pytest.raises(HistoryError,match="preview again"):
        s.revise_text("alpha",p,2,same,body="New",expected_plan=plan["plan_digest"])
    monkeypatch.setattr("goreecloud_ai.project_sources.MAX_SOURCES",2)
    with pytest.raises(HistoryError,match="capacity"):
        s.preview_edit("alpha",p,2,original,body="New")
    assert s.inventory("alpha",p)["revision"] == 2


def test_edit_preview_rejects_read_only_corrupt_and_oversized(state):
    a,p,_,_ = state
    s = DocumentSources(a)
    docx_id = s.add("alpha",p,0,title="word.docx",provenance="local-file:docx-text",body="Extracted")
    with pytest.raises(HistoryError,match="Only imported"):
        s.preview_edit("alpha",p,1,docx_id,body="New")
    text = s.add("alpha",p,1,title="note.txt",provenance="local-file:txt",body="Old")
    with pytest.raises(HistoryError,match="size limit"):
        s.preview_edit("alpha",p,2,text,body="x"*16385)
    with s.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body='Drift' WHERE id=?",(text,))
    with pytest.raises(HistoryError,match="digest mismatch"):
        s.preview_edit("alpha",p,2,text,body="New")


def test_edit_preview_cli_reviewed_save(state,capsys):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.txt",provenance="local-file:txt",body="Old")
    scoped = ["--id","alpha","--project",p,"--revision","1","--source",original]
    def run(action, extra=()):
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"New"))):
            assert main(["--state-dir",str(a.root),action,*scoped,*extra]) == 0
        return capsys.readouterr().out.strip()
    result = json.loads(run("project-document-edit-preview"))
    new = run("project-document-revise",("--expected-plan",result["plan_digest"]))
    assert s.read_source("alpha",p,new)["body"] == "New"


def test_version_history_and_restore_retained_ancestor(state):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.md",provenance="local-file:md",body="First")
    middle = s.revise_text("alpha",p,1,original,body="Second")
    current = s.revise_text("alpha",p,2,middle,body="Third")
    sibling = s.revise_text("alpha",p,3,original,body="Other branch")
    result = s.version_history("alpha",p,4,current)
    assert result["complete"] and result["missing_parent"] is None
    assert [v["id"] for v in result["versions"]] == [current,middle,original]
    assert all(set(v) == {"id","sha256","bytes"} for v in result["versions"])
    digest = result["versions"][-1]["sha256"]
    assert s.inventory("alpha",p)["revision"] == 4
    with pytest.raises(HistoryError):
        s.restore_version("alpha",p,4,current,sibling,expected_digest=digest,confirm_restore=True)
    restored = s.restore_version("alpha",p,4,current,original,expected_digest=digest,confirm_restore=True)
    assert s.read_source("alpha",p,restored)["body"] == "First"
    assert s.read_source("alpha",p,current)["body"] == "Third"
    assert s.lineage("alpha",p,restored)["parent"]["id"] == current
    assert s.inventory("alpha",p)["revision"] == 5


def test_version_history_missing_parent(state):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.md",provenance="local-file:md",body="First")
    child = s.revise_text("alpha",p,1,original,body="Second")
    digest = hashlib.sha256(b"First").hexdigest()
    s.remove("alpha",p,2,original)
    result = s.version_history("alpha",p,3,child)
    assert not result["complete"]
    assert result["missing_parent"] == {"id":original,"sha256":digest}
    assert len(result["versions"]) == 1
    with pytest.raises(HistoryError):
        s.restore_version("alpha",p,3,child,original,expected_digest=digest,confirm_restore=True)
    assert s.inventory("alpha",p)["revision"] == 3


@pytest.mark.parametrize("corruption", ["cycle","digest","body","bad-parent"])
def test_version_history_refuses_corruption(state,corruption):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.md",provenance="local-file:md",body="First")
    child = s.revise_text("alpha",p,1,original,body="Second")
    with s.history._db() as db:
        if corruption == "cycle":
            db.execute("UPDATE ai_document_revisions SET parent=?,parent_digest=? WHERE child=?",
                       (child,hashlib.sha256(b"Second").hexdigest(),child))
        elif corruption == "digest":
            db.execute("UPDATE ai_document_revisions SET parent_digest=? WHERE child=?",("0"*64,child))
        elif corruption == "bad-parent":
            db.execute("UPDATE ai_document_revisions SET parent='bad' WHERE child=?",(child,))
        else:
            db.execute("UPDATE ai_project_sources SET body='Drift' WHERE id=?",(original,))
    with pytest.raises(HistoryError):
        s.version_history("alpha",p,2,child)
    with pytest.raises(HistoryError):
        s.restore_version("alpha",p,2,child,original,expected_digest=hashlib.sha256(b"First").hexdigest(),confirm_restore=True)
    assert s.inventory("alpha",p)["revision"] == 2


def test_version_restore_scope_consent_revision_digest_capacity(state,monkeypatch):
    a,p,other,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.txt",provenance="local-file:txt",body="First")
    child = s.revise_text("alpha",p,1,original,body="Second")
    digest = hashlib.sha256(b"First").hexdigest()
    for args in [("alpha",p,1,child),("alpha",other,0,child),("beta",p,2,child)]:
        with pytest.raises(HistoryError):
            s.version_history(*args)
    for args,expected,confirm in [
        (("alpha",p,2,child,original),digest,False),
        (("alpha",p,1,child,original),digest,True),
        (("alpha",other,0,child,original),digest,True),
        (("beta",p,2,child,original),digest,True),
        (("alpha",p,2,child,original),"0"*64,True),
    ]:
        with pytest.raises(HistoryError):
            s.restore_version(*args,expected_digest=expected,confirm_restore=confirm)
    monkeypatch.setattr("goreecloud_ai.project_sources.MAX_SOURCES",2)
    with pytest.raises(HistoryError,match="capacity"):
        s.restore_version("alpha",p,2,child,original,expected_digest=digest,confirm_restore=True)
    assert s.inventory("alpha",p)["revision"] == 2


def test_version_history_cli_restore_no_stdin(state,capsys):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.md",provenance="local-file:md",body="First")
    child = s.revise_text("alpha",p,1,original,body="Second")
    scope = ["--id","alpha","--project",p,"--source",child,"--revision","2"]
    base = ["--state-dir",str(a.root)]
    with patch("goreecloud_ai.account_cli.sys.stdin",None):
        assert main(base+["project-document-history",*scope]) == 0
        result = json.loads(capsys.readouterr().out)
        assert main(base+["project-document-restore",*scope,"--ancestor",original,
                          "--expected-digest",result["versions"][-1]["sha256"],"--confirm-restore"]) == 0
    restored = capsys.readouterr().out.strip()
    assert s.read_source("alpha",p,restored)["body"] == "First"


@pytest.mark.parametrize("filename,raw,kind,extension", [
    ("note.md", b"\xef\xbb\xbf# Caf\xc3\xa9\r\nlast", "md", "md"),
    ("index.HTML", b"<script>literal</script>", "html", "html"),
    ("example.py", b"print('hello')\n", "py", "py"),
    ("word.docx", docx(XML), "docx-text", "txt"),
])
def test_document_export_exact_retained_text(state,filename,raw,kind,extension):
    a,p,_,_ = state
    s = DocumentSources(a)
    document = extract_document(filename,raw)
    identifier = s.add("alpha",p,0,title=filename,provenance="local-file:"+kind,body=document["body"])
    expected = hashlib.sha256(document["body"].encode("utf-8")).hexdigest()
    result = s.export_text("alpha",p,1,identifier,expected_digest=expected)
    assert result == {
        "schema":"goreecloud-document-text-v1", "source_format":kind,
        "export_format":extension, "suggested_filename":"document."+extension,
        "encoding":"utf-8", "original_binary":False, "sha256":expected,
        "bytes":len(document["body"].encode("utf-8")), "body":document["body"],
    }
    assert s.inventory("alpha",p)["revision"] == 1


def test_document_export_retained_version_not_latest(state):
    a,p,_,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.txt",provenance="local-file:txt",body="Private earlier version")
    child = s.revise_text("alpha",p,1,original,body="New version")
    digest = hashlib.sha256(b"Private earlier version").hexdigest()
    result = s.export_text("alpha",p,2,original,expected_digest=digest)
    assert result["body"] == "Private earlier version"
    assert child not in json.dumps(result) and original not in json.dumps(result)
    assert s.inventory("alpha",p)["revision"] == 2


def test_document_export_rejects_scope_revision_digest_and_manual_source(state):
    a,p,other,_ = state
    s = DocumentSources(a)
    original = s.add("alpha",p,0,title="note.txt",provenance="local-file:txt",body="Original")
    manual = s.add("alpha",p,1,title="Manual",provenance="Manual",body="Original")
    digest = hashlib.sha256(b"Original").hexdigest()
    for args,expected in [
        (("alpha",p,1,original),digest),
        (("alpha",other,0,original),digest),
        (("beta",p,2,original),digest),
        (("alpha",p,2,original),"0"*64),
        (("alpha",p,2,manual),digest),
    ]:
        with pytest.raises(HistoryError):
            s.export_text(*args,expected_digest=expected)
    with s.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body='Drift' WHERE id=?",(original,))
    with pytest.raises(HistoryError,match="digest mismatch"):
        s.export_text("alpha",p,2,original,expected_digest=digest)
    assert s.inventory("alpha",p)["revision"] == 2


def test_document_export_cli_no_stdin(state,capsys):
    a,p,_,_ = state
    s = DocumentSources(a)
    identifier = s.add("alpha",p,0,title="note.txt",provenance="local-file:txt",body="Café\r\n")
    digest = hashlib.sha256("Café\r\n".encode()).hexdigest()
    base = ["--state-dir",str(a.root),"project-document-export","--id","alpha",
            "--project",p,"--revision","1","--source",identifier,"--expected-digest",digest]
    with patch("goreecloud_ai.account_cli.sys.stdin",None):
        assert main(base) == 0
    result = json.loads(capsys.readouterr().out)
    assert result["body"] == "Café\r\n"
    assert result["sha256"] == digest


@pytest.mark.parametrize("filename,raw", [
    ("note.txt", b"\xef\xbb\xbfCaf\xc3\xa9\r\n"),
    ("word.docx", docx(XML)),
])
def test_original_retention_roundtrip(state,filename,raw):
    import base64
    a,p,_,_ = state
    s = DocumentSources(a)
    source = s.import_document("alpha",p,0,filename=filename,raw=raw,retain_original=True)
    status = s.original_status("alpha",p,1,source)
    digest = hashlib.sha256(raw).hexdigest()
    assert status["original"]["sha256"] == digest
    assert status["original"]["bytes"] == len(raw)
    result = s.export_original("alpha",p,1,source,expected_digest=digest)
    assert base64.b64decode(result["content"],validate=True) == raw
    assert result["suggested_filename"] == "document."+filename.split(".")[-1]
    assert result["original_binary"] is True
    assert set(result) == {"schema","sha256","bytes","format","suggested_filename","encoding","original_binary","content"}
    assert s.read_source("alpha",p,source)["body"] == extract_document(filename,raw)["body"]
    assert s.inventory("alpha",p)["revision"] == 1


def test_original_opt_in_and_derived_versions(state):
    a,p,_,_ = state
    s = DocumentSources(a)
    default = s.import_document("alpha",p,0,filename="note.txt",raw=b"Old")
    original = s.import_document("alpha",p,1,filename="note.txt",raw=b"Old",retain_original=True)
    child = s.revise_text("alpha",p,2,original,body="New")
    for source in (default,child):
        assert s.original_status("alpha",p,3,source)["original"] is None
        with pytest.raises(HistoryError):
            s.export_original("alpha",p,3,source,expected_digest=hashlib.sha256(b"Old").hexdigest())
    assert s.original_status("alpha",p,3,original)["original"]["bytes"] == 3
    s.remove("alpha",p,3,original)
    with s.history._db() as db:
        assert db.execute("SELECT count(*) FROM ai_document_originals").fetchone()[0] == 0
    with pytest.raises(HistoryError):
        s.original_status("alpha",p,4,original)


def test_original_quota_and_atomicity(state,monkeypatch):
    a,p,other,_ = state
    s = DocumentSources(a)
    s.import_document("alpha",p,0,filename="a.txt",raw=b"1234",retain_original=True)
    monkeypatch.setattr("goreecloud_ai.document_sources.MAX_ORIGINAL_PROJECT_BYTES",5)
    monkeypatch.setattr("goreecloud_ai.document_sources.MAX_ORIGINAL_ACCOUNT_BYTES",6)
    for project,revision,raw in [(p,1,b"12"),(other,0,b"123")]:
        with pytest.raises(HistoryError,match="capacity"):
            s.import_document("alpha",project,revision,filename="b.txt",raw=raw,retain_original=True)
    assert s.inventory("alpha",p)["revision"] == 1
    assert s.inventory("alpha",other)["sources"] == []
    assert s.inventory("alpha",other)["revision"] == 0
    with s.history._db() as db:
        assert db.execute("SELECT count(*) FROM ai_document_originals").fetchone()[0] == 1
    with pytest.raises(HistoryError):
        s.import_document("alpha",p,1,filename="bad.docx",raw=b"invalid",retain_original=True)
    assert s.inventory("alpha",p)["revision"] == 1


@pytest.mark.parametrize("corruption", ["raw","digest","type","mismatch"])
def test_original_refuses_corruption(state,corruption):
    a,p,_,_ = state
    s = DocumentSources(a)
    source = s.import_document("alpha",p,0,filename="note.txt",raw=b"Old",retain_original=True)
    digest = hashlib.sha256(b"Old").hexdigest()
    with s.history._db() as db:
        if corruption == "raw":
            db.execute("UPDATE ai_document_originals SET content=?",(b"Bad",))
        elif corruption == "digest":
            db.execute("UPDATE ai_document_originals SET digest=?",("0"*64,))
        elif corruption == "type":
            db.execute("UPDATE ai_document_originals SET content='Old'")
        else:
            db.execute("UPDATE ai_document_originals SET content=?,digest=?",
                       (b"New",hashlib.sha256(b"New").hexdigest()))
    with pytest.raises(HistoryError):
        s.original_status("alpha",p,1,source)
    with pytest.raises(HistoryError):
        s.export_original("alpha",p,1,source,expected_digest=digest)


def test_original_scope_revision_and_digest(state):
    a,p,other,_ = state
    s = DocumentSources(a)
    source = s.import_document("alpha",p,0,filename="note.txt",raw=b"Old",retain_original=True)
    digest = hashlib.sha256(b"Old").hexdigest()
    for args in [("alpha",p,0,source),("alpha",other,0,source),("beta",p,1,source)]:
        with pytest.raises(HistoryError):
            s.original_status(*args)
        with pytest.raises(HistoryError):
            s.export_original(*args,expected_digest=digest)
    with pytest.raises(HistoryError):
        s.export_original("alpha",p,1,source,expected_digest="0"*64)
    assert s.inventory("alpha",p)["revision"] == 1


def test_original_cli_roundtrip(state,capsys):
    import base64
    a,p,_,_ = state
    raw = b"\xef\xbb\xbfhello"
    base = ["--state-dir",str(a.root)]
    scope = ["--id","alpha","--project",p]
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(raw))):
        assert main(base+["project-document-import",*scope,"--revision","0","--filename","note.txt","--retain-original"]) == 0
    source = capsys.readouterr().out.strip()
    with patch("goreecloud_ai.account_cli.sys.stdin",None):
        assert main(base+["project-document-original-status",*scope,"--revision","1","--source",source]) == 0
        status = json.loads(capsys.readouterr().out)
        assert main(base+["project-document-original-export",*scope,"--revision","1","--source",source,
                          "--expected-digest",status["original"]["sha256"]]) == 0
    assert base64.b64decode(json.loads(capsys.readouterr().out)["content"]) == raw
