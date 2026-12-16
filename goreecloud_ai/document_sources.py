"""Bounded passive text extraction for explicit local document imports."""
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
MAX_XML_BYTES = 512 * 1024
MAX_ZIP_MEMBERS = 256
TEXT_SUFFIXES = frozenset((".txt", ".md", ".markdown", ".html", ".htm", ".css",
                           ".js", ".ts", ".json", ".xml", ".csv", ".py", ".rs",
                           ".go", ".java", ".kt", ".sh", ".yaml", ".yml", ".toml",
                           ".sql", ".c", ".cpp", ".h"))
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
        if old["provenance"] not in {"local-file:"+s[1:] for s in TEXT_SUFFIXES}:
            raise HistoryError("Only imported text/code documents can be edited")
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

    def revise_text(self, account, project, revision, source, *, body, expected_plan=None):
        import uuid
        account,project = self._scope(account,project)
        source = self.history._id(source)
        self._revision(revision)
        raw = self._body(body)
        identifier = uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._lineage_table(db)
            self._advance(db,account,project,revision)
            old = self._edit_parent(db, account, project, source, raw)
            digest = hashlib.sha256(raw).hexdigest()
            if expected_plan is not None and expected_plan != self._edit_digest(
                    account, project, revision, source, old["sha256"], digest):
                raise HistoryError("Document edit changed; preview again")
            db.execute("INSERT INTO ai_project_sources VALUES(?,?,?,?,?,?,?)",
                       (account,project,identifier,old["title"],old["provenance"],body,digest))
            db.execute("INSERT INTO ai_document_revisions VALUES(?,?,?,?,?)",
                       (account,project,identifier,source,old["sha256"]))
        return identifier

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
