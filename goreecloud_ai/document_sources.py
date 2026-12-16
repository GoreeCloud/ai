"""Bounded passive text extraction for explicit local document imports."""
import base64
import hashlib
import json
from io import BytesIO
from pathlib import PurePath
import re
import xml.etree.ElementTree as ET
import zipfile
import zlib

from .history import HistoryError
from .project_sources import ProjectSources, MAX_SOURCE_BYTES

MAX_DOCUMENT_BYTES = 2 * 1024 * 1024
MAX_ORIGINAL_PROJECT_BYTES = 8 * 1024 * 1024
MAX_ORIGINAL_ACCOUNT_BYTES = 32 * 1024 * 1024
MAX_XML_BYTES = 512 * 1024
MAX_ZIP_MEMBERS = 256
TEXT_SUFFIXES = frozenset((".txt", ".md", ".markdown", ".html", ".htm", ".css",
                           ".js", ".ts", ".json", ".xml", ".csv", ".py", ".rs",
                           ".go", ".java", ".kt", ".sh", ".yaml", ".yml", ".toml",
                           ".sql", ".c", ".cpp", ".h"))
AUTHORED_SUFFIXES = frozenset((".txt", ".md", ".markdown"))
EDITABLE_FORMATS = frozenset("local-file:"+s[1:] for s in TEXT_SUFFIXES) | frozenset(
    "local-authored:"+s[1:] for s in AUTHORED_SUFFIXES)
MARKDOWN_FORMATS = frozenset(prefix+suffix for prefix in ("local-file:", "local-authored:")
                             for suffix in ("md", "markdown"))

W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"


def extract_document(filename, raw):
    """Return text and a format identifier; never open links or run content."""
    if (not isinstance(filename, str) or not filename or len(filename) > 128
            or not filename.isprintable() or filename != filename.strip()
            or "/" in filename or "\\" in filename):
        raise HistoryError("Use a document filename, not a path")
    if type(raw) is not bytes or not 1 <= len(raw) <= MAX_DOCUMENT_BYTES:
        raise HistoryError("Invalid or oversized document")
    suffix = PurePath(filename).suffix.lower()
    if suffix in TEXT_SUFFIXES:
        try:
            body = raw.decode("utf-8-sig")
        except UnicodeError:
            raise HistoryError("Document must contain valid UTF-8 text") from None
        kind = suffix[1:]
    elif suffix == ".docx":
        body = _docx_text(raw)
        kind = "docx-text"
    else:
        raise HistoryError("Unsupported local document format")
    ProjectSources._body(body)
    return {"format": kind, "body": body}


def _docx_text(raw):
    # Read only the main document XML. No extraction to disk, relationship
    # resolution, external entities, fonts, macros or embedded objects.
    try:
        with zipfile.ZipFile(BytesIO(raw)) as archive:
            members = archive.infolist()
            if len(members) > MAX_ZIP_MEMBERS:
                raise ValueError("Too many package members")
            names = [x.filename for x in members]
            if len(names) != len(set(names)):
                raise ValueError("Duplicate package members")
            if "[Content_Types].xml" not in names or "word/document.xml" not in names:
                raise ValueError("Not a document package")
            info = archive.getinfo("word/document.xml")
            if (info.file_size > MAX_XML_BYTES or info.flag_bits & 1
                    or info.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)):
                raise ValueError("Invalid document member")
            with archive.open(info) as stream:
                xml = stream.read(MAX_XML_BYTES+1)
            if len(xml) > MAX_XML_BYTES or len(xml) != info.file_size:
                raise ValueError("Invalid document size")
        # Strict UTF-8 XML prevents alternate-encoding bypasses of DTD checks.
        decoded = xml.decode("utf-8-sig")
        if "\x00" in decoded or re.search(r"<!\s*(DOCTYPE|ENTITY)\b", decoded, re.IGNORECASE):
            raise ValueError("DTD not admitted")
        root = ET.fromstring(decoded)
        if root.tag != W+"document":
            raise ValueError("Not WordprocessingML")
        document = root.find(W+"body")
        if document is None:
            raise ValueError("Missing document body")
        parts = []
        seen_paragraph = False
        total = 0
        # A single bounded traversal avoids repeatedly walking nested paragraphs.
        for element in document.iter():
            part = ""
            if element.tag == W+"p":
                part = "\n" if seen_paragraph else ""
                seen_paragraph = True
            elif seen_paragraph and element.tag == W+"t":
                part = element.text or ""
            elif seen_paragraph and element.tag == W+"tab":
                part = "\t"
            elif seen_paragraph and element.tag == W+"br":
                part = "\n"
            total += len(part.encode("utf-8"))
            if total > MAX_SOURCE_BYTES:
                raise ValueError("Extracted document text exceeds source limit")
            parts.append(part)
        return "".join(parts)
    except (OSError, ValueError, KeyError, RuntimeError, NotImplementedError,
            zipfile.BadZipFile, ET.ParseError, UnicodeError, EOFError, zlib.error, OverflowError):
        raise HistoryError("Invalid or unsupported DOCX document") from None


class DocumentSources(ProjectSources):
    """Non-destructive text editing within the existing source collection."""

    @staticmethod
    def _original_table(db):
        ProjectSources._source_table(db)
        db.execute("""CREATE TABLE IF NOT EXISTS ai_document_originals (
            account TEXT NOT NULL, project TEXT NOT NULL, source TEXT NOT NULL,
            content BLOB NOT NULL, digest TEXT NOT NULL,
            PRIMARY KEY(account,project,source),
            FOREIGN KEY(account,project,source) REFERENCES ai_project_sources(account,project,id) ON DELETE CASCADE)""")

    @classmethod
    def validate_authored(cls, filename, body):
        cls._name(filename)
        if "/" in filename or "\\" in filename:
            raise HistoryError("Use a document filename, not a path")
        suffix = PurePath(filename).suffix.lower()
        if suffix not in AUTHORED_SUFFIXES:
            raise HistoryError("New documents require .txt, .md or .markdown")
        return suffix[1:], cls._body(body)

    def create_document(self, account, project, revision, *, filename, body):
        """Create project-native text without importing or inventing upload bytes."""
        kind, _ = self.validate_authored(filename, body)
        return self.add(account, project, revision, title=filename,
                        provenance="local-authored:"+kind, body=body)

    def import_document(self, account, project, revision, *, filename, raw, retain_original=False):
        """Retain upload bytes only by explicit opt-in, atomically with text."""
        import uuid
        account, project = self._scope(account, project)
        self._revision(revision)
        if type(retain_original) is not bool:
            raise HistoryError("Invalid original retention preference")
        document = extract_document(filename, raw)
        provenance = "local-file:"+document["format"]
        if not retain_original:
            return self.add(account, project, revision, title=filename,
                            provenance=provenance, body=document["body"])
        self._name(filename)
        body = document["body"]
        text = self._body(body)
        source = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._original_table(db)
            self._advance(db, account, project, revision)
            project_bytes = db.execute(
                "SELECT COALESCE(SUM(length(content)),0) FROM ai_document_originals "
                "WHERE account=? AND project=?", (account, project)).fetchone()[0]
            account_bytes = db.execute(
                "SELECT COALESCE(SUM(length(content)),0) FROM ai_document_originals "
                "WHERE account=?", (account,)).fetchone()[0]
            if (project_bytes+len(raw)>MAX_ORIGINAL_PROJECT_BYTES
                    or account_bytes+len(raw)>MAX_ORIGINAL_ACCOUNT_BYTES):
                raise HistoryError("Original document byte capacity reached")
            self._insert_source(db, account, project, source, filename, provenance,
                                body, text, hashlib.sha256(text).hexdigest())
            db.execute("INSERT INTO ai_document_originals VALUES(?,?,?,?,?)",
                       (account, project, source, raw, hashlib.sha256(raw).hexdigest()))
        return source

    def _read_original(self, db, account, project, source):
        selected = self._selected_reference(db, account, project, source)
        row = db.execute(
            "SELECT typeof(content),length(content),digest FROM ai_document_originals "
            "WHERE account=? AND project=? AND source=?", (account,project,source)).fetchone()
        if row is None:
            return None
        kind, size, digest = row
        if (kind != "blob" or type(size) is not int or not 1<=size<=MAX_DOCUMENT_BYTES
                or not isinstance(digest,str) or not re.fullmatch(r"[0-9a-f]{64}",digest)):
            raise HistoryError("Invalid retained original metadata")
        raw = db.execute("SELECT content FROM ai_document_originals WHERE account=? AND project=? AND source=?",
                         (account,project,source)).fetchone()[0]
        if type(raw) is not bytes or len(raw)!=size or hashlib.sha256(raw).hexdigest()!=digest:
            raise HistoryError("Original document digest mismatch")
        # Bind the retained bytes to the exact immutable extracted source.
        document = extract_document(selected["title"], raw)
        if ("local-file:"+document["format"] != selected["provenance"]
                or document["body"] != selected["body"]):
            raise HistoryError("Original document text mismatch")
        extension = "docx" if document["format"]=="docx-text" else document["format"]
        return {"sha256":digest,"bytes":size,"format":extension}, raw

    def original_status(self, account, project, revision, source):
        account, project = self._scope(account, project)
        source = self.history._id(source)
        self._revision(revision)
        with self.history._db() as db:
            self._original_table(db)
            db.execute("BEGIN")
            _, current = self._require(db,account,project)
            if current != revision:
                raise HistoryError("Project changed; review current revision")
            original = self._read_original(db,account,project,source)
        return {"revision":revision,"source":source,
                "original":None if original is None else original[0]}

    def export_original(self, account, project, revision, source, *, expected_digest):
        account, project = self._scope(account, project)
        source = self.history._id(source)
        self._revision(revision)
        with self.history._db() as db:
            self._original_table(db)
            db.execute("BEGIN")
            _, current = self._require(db,account,project)
            if current != revision:
                raise HistoryError("Project changed; review current revision")
            original = self._read_original(db,account,project,source)
            if original is None or original[0]["sha256"] != expected_digest:
                raise HistoryError("Reviewed original unavailable or changed")
            metadata, raw = original
        return {"schema":"goreecloud-document-original-v1", **metadata,
                "suggested_filename":"document."+metadata["format"],
                "encoding":"base64","original_binary":True,
                "content":base64.b64encode(raw).decode("ascii")}

    @staticmethod
    def _lineage_table(db):
        ProjectSources._source_table(db)
        db.execute("""CREATE TABLE IF NOT EXISTS ai_document_revisions (
            account TEXT NOT NULL, project TEXT NOT NULL, child TEXT NOT NULL,
            parent TEXT NOT NULL, parent_digest TEXT NOT NULL,
            PRIMARY KEY(account,project,child),
            FOREIGN KEY(account,project,child) REFERENCES ai_project_sources(account,project,id) ON DELETE CASCADE)""")

    @staticmethod
    def _edit_digest(account, project, revision, source, parent_digest, body_digest):
        # Bind the exact scope, revision, source and proposed bytes, not authority.
        encoded = json.dumps(["document-edit-v1", account, project, revision, source,
                              parent_digest, body_digest], ensure_ascii=True,
                             separators=(",", ":")).encode("ascii")
        return hashlib.sha256(encoded).hexdigest()

    def _edit_parent(self, db, account, project, source, raw):
        from .project_sources import MAX_SOURCES, MAX_SOURCE_TOTAL
        old = self._selected_reference(db, account, project, source)
        if old["provenance"] not in EDITABLE_FORMATS:
            raise HistoryError("Only imported or locally authored text/code documents can be edited")
        count, total = db.execute(
            "SELECT COUNT(*),COALESCE(SUM(length(CAST(body AS BLOB))),0) "
            "FROM ai_project_sources WHERE account=? AND project=?",
            (account, project)).fetchone()
        if count >= MAX_SOURCES or total + len(raw) > MAX_SOURCE_TOTAL:
            raise HistoryError("Project source capacity reached")
        return old

    def preview_edit(self, account, project, revision, source, *, body):
        """Preview one exact replacement span in bounded linear time."""
        account, project = self._scope(account, project)
        source = self.history._id(source)
        self._revision(revision)
        raw = self._body(body)
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _, current = self._require(db, account, project)
            if current != revision:
                raise HistoryError("Project changed; review current revision")
            old = self._edit_parent(db, account, project, source, raw)
        previous = old["body"]
        start = 0
        common = min(len(previous), len(body))
        while start < common and previous[start] == body[start]:
            start += 1
        suffix = 0
        while suffix < common - start and previous[-suffix-1] == body[-suffix-1]:
            suffix += 1
        old_end, new_end = len(previous)-suffix, len(body)-suffix
        digest = hashlib.sha256(raw).hexdigest()
        return {
            "revision": revision, "source": source, "parent_sha256": old["sha256"],
            "proposed_sha256": digest, "proposed_bytes": len(raw),
            "plan_digest": self._edit_digest(account, project, revision, source,
                                             old["sha256"], digest),
            "changed": previous != body,
            "replacement": {"start": start, "old_end": old_end, "new_end": new_end,
                            "old_text": previous[start:old_end], "new_text": body[start:new_end]},
        }

    @staticmethod
    def _insert_revision(db, account, project, old, body, digest):
        import uuid
        identifier = uuid.uuid4().hex
        db.execute("INSERT INTO ai_project_sources VALUES(?,?,?,?,?,?,?)",
                   (account, project, identifier, old["title"], old["provenance"], body, digest))
        db.execute("INSERT INTO ai_document_revisions VALUES(?,?,?,?,?)",
                   (account, project, identifier, old["id"], old["sha256"]))
        return identifier

    def revise_text(self, account, project, revision, source, *, body, expected_plan=None):
        account,project = self._scope(account,project)
        source = self.history._id(source)
        self._revision(revision)
        raw = self._body(body)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._lineage_table(db)
            self._advance(db,account,project,revision)
            old = self._edit_parent(db, account, project, source, raw)
            digest = hashlib.sha256(raw).hexdigest()
            if expected_plan is not None and expected_plan != self._edit_digest(
                    account, project, revision, source, old["sha256"], digest):
                raise HistoryError("Document edit changed; preview again")
            return self._insert_revision(db, account, project, old, body, digest)

    def _ancestry(self, db, account, project, source):
        from .project_sources import MAX_SOURCES, MAX_SOURCE_TOTAL
        versions, seen, total = [], set(), 0
        expected = None
        while True:
            if source in seen or len(versions) >= MAX_SOURCES:
                raise HistoryError("Invalid or oversized document lineage")
            seen.add(source)
            version = self._selected_reference(db, account, project, source)
            total += len(self._body(version["body"]))
            if total > MAX_SOURCE_TOTAL:
                raise HistoryError("Document lineage exceeds source capacity")
            if expected is not None and (version["sha256"] != expected
                    or version["title"] != versions[0]["title"]
                    or version["provenance"] != versions[0]["provenance"]):
                raise HistoryError("Document lineage integrity mismatch")
            versions.append(version)
            row = db.execute(
                "SELECT parent,parent_digest FROM ai_document_revisions "
                "WHERE account=? AND project=? AND child=?",
                (account, project, source)).fetchone()
            if row is None:
                return versions, None
            parent, expected = row
            self.history._id(parent)
            if not isinstance(expected, str) or not re.fullmatch(r"[0-9a-f]{64}", expected):
                raise HistoryError("Invalid document lineage digest")
            if db.execute("SELECT 1 FROM ai_project_sources WHERE account=? AND project=? AND id=?",
                          (account, project, parent)).fetchone() is None:
                # A deleted parent is not a root or a recoverable version.
                return versions, {"id": parent, "sha256": expected}
            source = parent

    def version_history(self, account, project, revision, source):
        """Return only verified retained ancestors in one reviewed snapshot."""
        account, project = self._scope(account, project)
        source = self.history._id(source)
        self._revision(revision)
        with self.history._db() as db:
            self._lineage_table(db)
            db.execute("BEGIN")
            _, current = self._require(db, account, project)
            if current != revision:
                raise HistoryError("Project changed; review current revision")
            versions, missing = self._ancestry(db, account, project, source)
        return {
            "revision": revision, "source": source,
            "versions": [{"id": v["id"], "sha256": v["sha256"],
                          "bytes": len(v["body"].encode("utf-8"))} for v in versions],
            "complete": missing is None, "missing_parent": missing,
        }

    def restore_version(self, account, project, revision, source, ancestor, *,
                        expected_digest, confirm_restore=False):
        if confirm_restore is not True:
            raise HistoryError("Confirm document version restoration")
        account, project = self._scope(account, project)
        source, ancestor = self.history._id(source), self.history._id(ancestor)
        self._revision(revision)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._lineage_table(db)
            self._advance(db, account, project, revision)
            versions, _ = self._ancestry(db, account, project, source)
            selected = next((v for v in versions[1:] if v["id"] == ancestor), None)
            if selected is None or selected["sha256"] != expected_digest:
                raise HistoryError("Reviewed document ancestor unavailable or changed")
            old = self._edit_parent(db, account, project, source, self._body(selected["body"]))
            return self._insert_revision(db, account, project, old,
                                         selected["body"], selected["sha256"])

    def export_text(self, account, project, revision, source, *, expected_digest):
        """Export one reviewed retained document as passive portable text."""
        account, project = self._scope(account, project)
        source = self.history._id(source)
        self._revision(revision)
        with self.history._db() as db:
            self._source_table(db)
            db.execute("BEGIN")
            _, current = self._require(db, account, project)
            if current != revision:
                raise HistoryError("Project changed; review current revision")
            selected = self._selected_reference(db, account, project, source)
            if selected["sha256"] != expected_digest:
                raise HistoryError("Document content changed; review current digest")
            provenance = selected["provenance"]
            formats = {provenance: provenance.split(":",1)[1] for provenance in EDITABLE_FORMATS}
            formats["local-file:docx-text"] = "docx-text"
            kind = formats.get(provenance)
            if kind is None:
                raise HistoryError("Only imported or locally authored documents can be exported as files")
            raw = self._body(selected["body"])
        extension = "txt" if kind == "docx-text" else kind
        return {
            "schema": "goreecloud-document-text-v1",
            "source_format": kind, "export_format": extension,
            "suggested_filename": "document."+extension,
            "encoding": "utf-8", "original_binary": False,
            "sha256": selected["sha256"], "bytes": len(raw),
            "body": selected["body"],
        }

    def lineage(self, account, project, source):
        account,project = self._scope(account,project)
        source = self.history._id(source)
        with self.history._db() as db:
            self._lineage_table(db)
            db.execute("BEGIN")
            _,revision = self._require(db,account,project)
            self._selected_reference(db,account,project,source)
            row = db.execute("SELECT parent,parent_digest FROM ai_document_revisions WHERE account=? AND project=? AND child=?",(account,project,source)).fetchone()
        return {"revision":revision,"source":source,
                "parent":None if row is None else {"id":row[0],"sha256":row[1]}}
