# Documents, sources, native code rendering and retrieval

Founder requirements received December 15, 2026 CST. Build one native source
experience in regular, project and agent chats, with file viewing/editing,
language-labelled copyable code blocks, tool activity icons, uploaded local
files and photos, and native retrieval-augmented generation (RAG).

## Current development slice

The existing project source store remains authoritative. The accounts CLI
accepts explicit document bytes on stdin (not arbitrary paths):

- document-preview --id PROFILE --filename NAME
- project-document-import --id PROFILE --project ID --revision N --filename NAME [--retain-original]
- project-document-original-status --id PROFILE --project ID --revision N --source ID
- project-document-original-export --id PROFILE --project ID --revision N --source ID --expected-digest SHA256
- project-document-workspace --id PROFILE --project ID
- project-document-editor --id PROFILE --project ID --revision N --source ID
- project-document-edit-preview --id PROFILE --project ID --revision N --source ID
- project-document-revise --id PROFILE --project ID --revision N --source ID [--expected-plan DIGEST]
- project-document-lineage --id PROFILE --project ID --source ID
- project-document-history --id PROFILE --project ID --revision N --source ID
- project-document-restore --id PROFILE --project ID --revision N --source ID --ancestor ID --expected-digest SHA256 --confirm-restore
- project-document-export --id PROFILE --project ID --revision N --source ID --expected-digest SHA256
- project-retrieve --id PROFILE --project ID --revision N
- project-rag-ask --id PROFILE --project ID --revision N --confirm-send
- message-blocks --id PROFILE

Use the existing --state-dir private directory argument. Preview returns
extracted UTF-8 text in JSON and does not persist it. Imports create explicit
project sources and use workspace revision checks, existing 32-source /
256 KiB aggregate quotas and 16 KiB per-source text limits. Each submitted
document is limited to 2 MiB; DOCX main XML to 512 KiB and 256 members.
Supported text formats include TXT, Markdown, HTML, CSS, JS, TS, JSON,
XML, CSV, Python, Rust, Go, Java, Kotlin, shell, YAML, TOML, SQL, C/C++.
DOCX is a limited main-document text extraction profile, not Word layout or
round-trip editing. Original bytes are not retained by default. No external
relationships, file extraction to disk, active content, DTD or entity
expansion, macros or remote rendering. Unsupported inputs fail closed.
The parser remains development-only; test broader Office compatibility
and independently resource-isolated parsing before admitting untrusted
documents at production scale.

Opt-in original retention stores the exact uploaded bytes (including a BOM
or the entire DOCX package) in a separate additive owner-local SQLite table,
atomically with the extracted source. Existing imports remain text-only.
Each upload is capped at 2 MiB, with additional 8 MiB/project and
32 MiB/profile original-byte quotas. The text quotas still apply.
Original-status verifies the stored bytes, extraction and source digest and
returns only metadata (or null for absent originals). Original-export
requires the reviewed original SHA-256 and workspace revision; it returns
base64 of the exact original, hash, byte count and generic filename.
It does not write a file or open the package. Original files may contain
untrusted active content, embedded objects or metadata ignored by extraction:
retention is not sanitization or approval to execute. Derived text revisions
do not inherit original bytes. Source removal cascades to its original row;
this is logical deletion, not secure physical erasure. No originals are
added to RAG requests. This is development-only, plaintext OS-user-private
storage, not encrypted/authenticated shared storage, a production file
service or full DOCX editor.

For text/code editing, supply the proposed UTF-8 bytes on stdin to
project-document-edit-preview. It checks scope, workspace revision, source
digest, editability and capacity. The result contains the proposed digest,
byte count, changed flag, and one exact replacement span (Unicode character
offsets, not byte offsets). Unchanged prefix/suffix are omitted; this is
not a minimal multi-hunk diff. Treat returned text as inert and private.
No document content or workspace revision is changed by preview.
Pass its plan_digest as --expected-plan to project-document-revise with the
same proposed bytes, scope, source and workspace revision. A mismatch is
refused atomically. The existing direct revise command remains compatible;
native editor clients should always use the reviewed-plan path. A no-change
preview is identified explicitly; clients can avoid creating redundant copies.
The digest binds the preview inputs, not identity or permission.

Text/code revisions preserve the original source and record parent ID and
digest. The revised copy uses a new source ID and consumes source quota.
Version history lists the selected source and its retained direct ancestors,
newest-to-oldest along that branch, with IDs, verified content hashes and byte
counts (no document bodies or other branches). A missing parent is reported
as an incomplete chain, not silently treated as the original version.
Cycles, inconsistent parent hashes and oversized chains are refused.
To restore a retained ancestor, select its ID and exact hash from history
and explicitly confirm restoration at the reviewed workspace revision.
The operation creates a new child of the selected current version, with
the ancestor's text; it does not overwrite, delete or reconnect any prior
version. Scope, lineage, digest and capacity are rechecked atomically.
Neither command reads stdin or contacts a provider. Deleted text cannot be
recovered by this feature. There is no timestamp or automatic branch merge.

Export a selected retained document using its reviewed source ID, workspace
revision and content SHA-256 from inventory/history. The command emits a
goreecloud-document-text-v1 JSON envelope with exact retained text, encoding,
byte count, hash, source/export formats and a generic path-free filename.
A client can save the body encoded as UTF-8 without adding a newline and
verify the resulting bytes against the hash. TXT, Markdown and code retain
their format; DOCX extraction exports TXT, not the original Word package.
Initial import may have removed a UTF-8 BOM, so the hash describes retained
text rather than original file bytes. Output contains no account, project,
source ID, title, history, credentials or settings. No file path is written,
no stdin consumed, no external transfer or workspace revision change.
Treat exported HTML/code as inert data, not executable content. The user
controls the destination and any subsequent sharing. This is local text
export, not a binary document backup or complete project export.

DOCX binary rewriting is not supported. Explicit removal follows existing
source removal semantics. RAG excludes a version while a direct successor
is retained; removing that successor can make its parent eligible again.
Branches can leave multiple current versions; review before generation.

Retrieval uses bounded deterministic lexical token matching, overlapping
1000-character excerpts (120-character overlap), four ranked results,
scope/revision checks and full source digest validation. Excerpts include
source IDs, titles, provenance, SHA-256 and character offsets. Supply a
single-line query (e.g., printf '%s' 'orchard apples'). Explicit
project-rag-ask sends the question and selected excerpts to the current
project model or existing account loopback default only after --confirm-send.
The result returns an answer and numbered supplied evidence; model
citations are not independently verified. No automatic saved chat/history,
memory, tool execution or cloud fallback. A changed workspace, profile or
evidence invalidates the returned result; sent content cannot be recalled.
This is working lexical RAG, not embedding search, semantic ranking, OCR,
multimodal retrieval, a persistent chunk index or qualified live inference.

message-blocks returns declarative text/code segments and exact code text
for client copy controls. It recognizes a bounded fenced-code subset and
falls back to literal text on unsupported/incomplete fences. HTML share
views render code as escaped pre/code elements, without scripts or network
resources. Syntax highlighting and interactive native copy controls are
not implemented yet. Offline files support normal browser selection/copy.

## Optional desktop development editor

New document creates a project-native .txt, .md or .markdown source from
explicitly authored text. Review and confirm the filename and UTF-8 byte
count; the visible draft must remain unchanged and the project revision
must still match. Empty, invalid, oversized and path-like inputs are
refused. A stale or rejected save preserves the unsaved text. Refresh project
explicitly updates the captured revision without changing the draft; creation
requires a new confirmation naming that revision. Refresh and creation are
disabled during confirmation. Cancel explicitly discards the draft. The local-authored provenance distinguishes
these documents from imported files. They support the same versioned edit,
Markdown preview (where applicable) and text export, with no original
upload bytes, filesystem write, provider request or automatic sharing.

Run project-document-workspace with the existing private state directory,
profile and project to browse retained project sources by title, type and
size without entering source IDs. Search title, source type or retained body
using revision-pinned literal search (up to 16 matches after source-type
filtering; truncated results are labelled). Empty search filters the
current metadata snapshot. Click Document, Source type or Text bytes to sort
the visible results ascending or descending (numeric byte order, casefolded
title/type, deterministic source-ID tie break). Sort never changes the
backend result limit or fetches additional sources. The selected source ID
is preserved when still visible after sorting, filtering or refresh;
otherwise selection is cleared. Refresh explicitly; open the selected
source in a modal editor. Closing it refreshes the list and preserves the
editor's unsaved-close confirmation. Import file uses a native chooser,
reads only one bounded regular file (no final symlink), and shows the
extracted text and original-retention choice before confirmation. Import
commits the reviewed bytes, not a second read of the path, against the
reviewed project revision. Original retention defaults off and resets
after confirmation or cancellation of the preview. No recursive scanning,
automatic import, provider transfer or file execution.

Run project-document-editor with the existing private state directory,
explicit profile/project/source and current workspace revision. An optional
OS-provided Python Tk installation and local graphical display are required.
No packages are bundled or installed by this command. The native widget
window displays the selected retained text, supports ordinary selection,
editing and undo, shows the old/new replacement text on Review changes,
and saves only the exact reviewed draft as a new source revision. Toggle
word wrapping and monospace display and see the cursor's Tk line/column;
horizontal scrolling is available. These view settings never change text.
A live read-only status reports saved/unsaved/read-only state, whitespace-separated
word count, Unicode code points, LF-delimited logical lines (including the
final empty line), and UTF-8 bytes against the existing 16 KiB limit.
Oversized or invalid drafts display a warning without truncating or changing
the text. Counts are not linguistic segmentation or grapheme counts.
The status updates after editing, undo, saving and restoring; it does not
replace the exact review and save validation.
Find in document searches the current draft or read-only text literally,
with optional match case, next/previous wraparound and up to 256 highlighted
non-overlapping matches (more are labelled). Replace all in draft uses the
same literal search and case option, confirms the exact match count, and
rechecks the draft and search fields after confirmation. Empty replacement
text removes matches; a resulting empty document, oversized draft or
more than 256 matches is refused. Replacements are bounded to 256 UTF-8
bytes, disabled for read-only sources, and undoable as one draft edit.
They invalidate earlier reviews and require a new review before saving.
Ordinary draft edits also invalidate the pending review and disable Save;
undo does not restore an invalidated review. View-only controls preserve
an unchanged review.
No regular expression input or provider access. Python imports have optional passive
keyword/string/comment/number highlighting using the standard Python
tokenizer; no compilation or execution, including incomplete drafts. JSON imports have bounded lexical
string, number and literal highlighting. HTML/HTM/XML imports have
conservative tag, quoted attribute and comment highlighting; CDATA and
declarations remain literal. No entity processing, URL fetching or markup
execution. These annotations are not validators or sanitizers.
Annotations are bounded by the existing 16 KiB text limit, and find
queries by 256 UTF-8 bytes. Text edits invalidate search results.
Logical line numbers follow the visible editor region (wrapped continuations
are not numbered again), with an optional gutter and explicit go-to-line.
Markdown documents have a separate read-only snapshot preview with native
heading, list, quote and fenced-code block styling. This is a limited
block-level subset: inline markup, links, images and raw HTML remain
literal, never fetched, interpreted or activated. Preview does not mutate
the draft, saved content or review selection. Additional language highlighting
and full Markdown rendering remain future work.
DOCX extraction and other non-imported text remain read-only. HTML/code
are literal text, never executed or rendered as active content. Save
refuses stale revisions and modified/unreviewed drafts without discarding
the draft; closing a modified draft requests confirmation. The selected
source and revision are fixed on launch; after save the session advances
to the new child. Version history lists retained ancestors on the current
branch and indicates missing parents. Select an ancestor to preview its
exact text; explicit confirmation restores it as a new child. Restoration
is refused while an unsaved draft exists, and the backend rechecks the
workspace revision, ancestry and digest. Review and history selections
are mutually invalidated. Export text and Export original open a native
save dialog for the current saved source or the previewed retained ancestor.
Unsaved drafts are refused. The selected revision and bytes are checked
again after the dialog; cancellation makes no write. Exact bytes are
integrity-checked, staged in a private temporary file in the user-selected
directory and published without replacing an existing path. Original export
is available only for versions with explicitly retained upload bytes.
Export never opens or executes a file. The selected directory and filesystem
must support hard links; no fallback to overwriting or direct partial writes.
No background sync, listener, provider access, implicit model disclosure
or automatic export.

This is an isolated development prototype, not an integrated chat GUI,
production toolkit selection or GoreeCloud UI admission. The installed
Ubuntu Python Tk/Tk 8.6.14 packages were inspected locally (Python and
Tcl/Tk licenses in OS package documentation); no third-party code is
vendored. Full toolkit provenance/security/accessibility/platform and MIPS
qualification remain required before release. Headless session tests run
in ordinary CI; widget integration tests run with a working display
(e.g. xvfb-run -a python3 -m pytest -q tests/test_document_editor.py).

## Native viewer, editor and source experience requirements

Provide a common Sources action in regular, project and agent chat composers.
Use existing owner-service and qualified Nexus API/Mesh contracts for
Dropbox, OneDrive, Google Drive, Slack, other approved providers, and
GoreeCloud Drive/OpenCloud. Explicitly connect each account, browse or
search authorized content, preview and select source objects, then import
or reference with provenance and user-visible freshness. Add local files,
images and photographs through platform-native pickers. Never inherit
another workspace's sources or credentials. Do not treat engineering
connector credentials as product connections. Recheck permissions before
retrieval and invalidate on revocation/deletion. Treat content as data, not
authority.

Implement native integrated document viewing and editing with format
capability indicators, safe read-only preview for unsupported formats,
revision checks, undo/history, export and recovery. Qualify established
open-source document components for DOCX/ODT, spreadsheet, presentation,
PDF, images and media, with license and security review; no arbitrary
HTML/JS execution. Code blocks in all chats expose language, exact copy,
accessible selection and safe syntax highlighting. Any future rendered
HTML preview must be separately isolated and explicitly opened.

Tool activity records should use a trusted provider/tool icon catalog,
accessible names, status, time, reviewed permission and minimized outcome.
No icons or success states supplied authoritatively by model text; no
remote icon fetch that leaks activity. Keep real call state separate from
chat-generated content. Unknown tools use a generic glyph.

Extend RAG to personal, project and agent contexts using independently
scoped source identities, parser/extractor revisions, indexed chunks,
lexical and embedding retrieval, optional hybrid ranking, source citations,
deletion and freshness invalidation, bounded context and local-first
embeddings. Qualify embedding models, vector storage, ACL enforcement and
recovery against actual fixtures. No implicit external disclosure, broad
connector sync, auto-durable memory or permission inheritance. Current
project-only CLI slice is not a native GUI, connector adapter, full
document editor or production release. Preserve existing services and
additive document lineage on rollback; verify all applicable MIPS.
