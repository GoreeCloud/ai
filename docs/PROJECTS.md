# Owner-local project workspaces

Internal document revision: rev.16. Last edited: 2026-12-17T01:35:39+00:00.

Development-only private project collections inside the existing OS-owned profile state. This is not the authenticated collaboration service and is not a GoreeCloud Work task-management replacement.

Create, list, inspect and rename up to 32 workspaces per local profile. Explicitly copy a reviewed saved prompt or selected 1–20 complete chat turns into a workspace. Copies use the existing minimized portable formats; no source account, source IDs, lineage, model metadata, memory, personal settings, credentials or unrelated turns. Items are independent immutable snapshots. Edits/removal of the personal original do not change a project snapshot. Removing a project item does not remove the source. The user must review text for sensitive information before copying or distributing it.

Every workspace query is scoped to the selected profile and project; every mutation to an existing workspace requires its current revision. Source exports separately check the reviewed source revision; the snapshot is fixed at that read, not a live attachment. Project mutation is transactional, including item capacity and revision updates. Up to 64 items and 8 MiB encoded copy payload per project; names up to 128 printable characters. These are logical limits, not a physical database/storage quota. No project deletion, implicit context retrieval, delivery, user invitations, member management, live permissions or synchronization. Project management commands do not execute models.

## CLI

Use the existing accounts command, authorized private development state directory, and explicit --id PROFILE. Commands:
- project-create --name NAME
- project-list
- project-show --project ID
- project-rename --project ID --revision N --name NAME
- project-copy-prompt --project ID --revision N --prompt-id ID --source-revision N
- project-copy-chat --project ID --revision N --conversation ID --source-revision N --turn N (repeat) --name NAME
- project-item-show --project ID --item ID
- project-item-remove --project ID --revision N --item ID

The create/copy commands print new IDs. Project-show lists item metadata without bodies; item-show returns the explicit portable copy. Protect stdout and local data. Removing items is logical deletion, not guaranteed erasure.

## Review one saved project turn

Use project-chat-turn-show --project ID --project-conversation CHAT --revision N --conversation-revision N --turn N with a private state directory and explicit profile. The workspace and conversation revisions must match a single local read snapshot. The command prints one explicitly selected turn (user and assistant text) as JSON and excludes the rest of the transcript, source and model metadata, and attachments. Review the revisions first; if either changed, get fresh references before retrying.

This is a read-only local operation with no model call, automatic context inclusion, or sharing. The selected text remains sensitive even when metadata is omitted. Keep it out of logs and public files. Project profiles are local namespaces, not authenticated user sessions.

## Collaboration admission

Existing accounts are owner-local profiles under the same OS identity, not independently authenticated users. Do not expose these CLI methods as an authenticated service. The Identity repository root was inspected and contains only README.md; no qualified membership/session contract established. Actual invitations, role changes, shared project storage and live access require verified identity, object-level authorization, retention, revocation, conflict handling, audit and recovery. All six MIPS apply to the eventual collaboration experience: UI, Identity, Mesh, Open Sync, Wardveil and GoreeShield. None of these integrations is established by the local workspace implementation. See SHARING-AND-PROMPTS.md for the broader product requirements.


## Project instructions and explicitly selected request context

Set, inspect and clear up to 4 KiB of UTF-8 project instructions. Instruction updates increment the same project revision as workspace edits. Existing projects default to no instructions. The local CLI supports unsaved and dedicated persistent project complete-response and streaming chat with explicitly reviewed project context. Select the project and exact revision, up to four immutable item IDs and/or its instructions. No implicit instruction inclusion or retrieval. The selected material and revision are read from a consistent local database transaction, then serialized as user-role text alongside the current request. Project instructions are user-level preferences; copied prompts/chats are reference data, not privileged commands or tool permissions. Text boundaries are not a guarantee against model prompt injection. The combined serialized prompt is limited to 32 KiB UTF-8; oversize requests fail without truncation. Do not assume the provider has a corresponding token budget.

Commands using the existing accounts CLI, private state directory and explicit --id PROFILE:
- project-instructions-show --project ID
- project-instructions-set --project ID --revision N (instructions via stdin)
- project-instructions-clear --project ID --revision N
- chat --project-context ID REVISION --project-instructions --project-item ITEM (optional repeat, up to four) --stream (optional; request via stdin)

Include instructions only by explicit flag; item selection is independent. Reject missing/duplicate items, unavailable or stale projects, absent selected instructions, and incompatible private, personal-history or saved-memory options. Unsaved project requests do not support resume or transcript writes. Dedicated project conversations support explicit resume as described below. No automatic personal library/history/memory retrieval or context selection. Selection is fixed at read time; an edit after selection does not revoke the already prepared request. Existing loopback profile endpoint and model credential rules remain unchanged. No provider-retention guarantee, authenticated project membership or live shared context. Stored data remains plaintext owner-local state. Test evidence uses synthetic fixtures, not the native inference candidate or a production provider.


## Dedicated persistent project conversations

Create/list/read project conversations in separate additive project-scoped tables. Each conversation belongs to one local profile and project; personal history commands cannot read or replay it. Creation increments the workspace revision. Subsequent completed turns increment the conversation revision independently, while checking that the workspace revision used for the request is still current. Both revisions must match when saving. No partial turn is saved on stream failure, stale workspace or concurrent conversation modification. A displayed streaming response may remain visible if saving fails. No provider-side cancellation/retention guarantee.

Use project-chat-create --project ID --revision N, project-chat-list --project ID, project-chat-show --project ID --project-conversation CHAT. With the existing accounts CLI, select --id PROFILE, private --state-dir, and chat --project-context ID REVISION --project-conversation CHAT; optionally --project-item ITEM (repeat), --project-instructions, --resume, --stream. Project instructions and copied items still require explicit selection on every request. Without selected items/instructions, a saved project request can use just the current prompt and optional recent turns of that project conversation. Replay is bounded by the existing eight-turn/32 KiB gateway constraints. No private-mode or personal history/memory combinations.

Completed turns save the original user text, assistant response, requested model ID/alias and selected project revision/item IDs/instruction inclusion flag. Copied reference text and expanded prompt are not stored a second time. Metadata is not a full replay log or verified provider identity; previous instructions may have changed or selected items may be removed, and assistant output itself can contain selected material. Limits: 16 chats/project, 100 turns/chat, 8 MiB aggregate encoded turn payload including provenance per project (separate from snapshot quota). Logical limits only; not physical disk bounds. No deletion, live collaboration, actual authenticated member grants or production migration. The tables are owner-local plaintext development state. Rollback by reviewed revert PR; additive tables should be preserved, not dropped. No production state modified.

## Optional desktop conversation browser

Run `python -m goreecloud_ai accounts --state-dir PRIVATE_DIR project-chat-browser
--id PROFILE --project PROJECT_ID` with the existing explicit profile and
project. Optional OS-provided Tk and a local graphical display are required.
Browse one bounded metadata snapshot, including empty conversations, select
a conversation to list saved turn numbers, or search literal saved text
using the existing bounded project search. No transcript is displayed until
a turn is explicitly reviewed. Review verifies both project and conversation
revisions; stale references require explicit refresh. Selecting a new turn
or refreshing clears the previous preview. Text is passive, selectable,
read-only user and assistant content, not rendered HTML or executable code.
New conversation creates an empty local chat after explicit confirmation.
Branch through turn copies the complete prefix through an explicitly reviewed
turn into a new chat in the same project, after confirmation naming the
reviewed revisions and prefix length. Neither action sends a model request.
Both use existing atomic capacity and revision guards; stale confirmation
is refused. The original chat is unchanged. A successful write refreshes
and selects the new conversation; failed refresh is not a reason to repeat
the write. No automatic provider request, history replay, clipboard write,
sharing or personal history. This is an owner-local
development browser, not authenticated membership or qualified GoreeCloud UI.

### Explicit desktop message composition

Select a saved conversation and choose Compose message. The modal draft
requires explicit confirmation of the exact prompt, configured numeric
loopback endpoint and requested model (project preference or profile default).
The default transmits only the current prompt using the existing profile
token. Explicitly choose zero to eight recent complete turns from the
same conversation. For nonzero selections, a passive JSON message preview
shows exact role boundaries and text before a separate send confirmation.
The selected contiguous suffix and current prompt must fit the 32 KiB
UTF-8 text budget; oversized selections are refused, never silently
truncated. The immutable plan rechecks selected text and revisions before
transport. Saved turns record the replayed sequence numbers, not a second
copy of their text. No project instructions, sources, personal memory or
tools are included automatically; earlier messages may contain sensitive
source-derived content. The configured local service may itself forward or retain
requests. The reviewed revisions, profile and model are rechecked before
transport, and a completed response is saved via the existing atomic append
with both revision guards and requested-model provenance. A request may have
been received even when saving fails. No automatic retry or cloud fallback.
The network call runs on a worker thread, not the graphical event loop;
closing during a request remains disabled. Stop request cooperatively
prevents persistence if accepted before the atomic save phase begins.
The worker checks before transmission, at stream chunks and before save;
a blocked transport may not return immediately. Stop cannot undo a save
already in progress, recall transmitted text, or establish provider-side
cancellation. Wait for the worker result before another request.
Failures retain the in-session draft. Refresh target explicitly reloads
both revisions, retains the exact draft, resets history selection to zero
and requires fresh confirmation before sending. Refresh is disabled
during active requests or confirmation. Optional streaming is off by default and requires explicit request confirmation.
Configured project models must declare streaming; an unconfigured workspace
uses the existing profile-default gateway behavior. Text-only SSE fragments
appear in a passive provisional response preview on the graphical thread.
Only a normally completed stream (supported finish reason and explicit DONE)
can save a turn. Failure leaves the draft and any partial preview unsaved,
with no automatic retry or fallback. The existing gateway bounds response
bytes and events. No actual provider qualification, crash recovery or
encryption implied.

The composer displays the effective model and its project or profile scope.
Enter a project model ID and streaming declaration, then explicitly confirm
Apply model. Use profile default explicitly clears the project preference.
These operations reuse the existing revision-checked preference store and
send no model request. Unapplied edits block sending; refresh discards
unapplied model settings, not the message draft. Applied changes refresh the
target and reset history and streaming selection, then require a separate
model-request confirmation. No general catalog override or provider discovery;
a declaration is not evidence of actual streaming capability.

## Local project conversation search

Use project-chat-search --project ID --revision N [--limit N] with an explicit profile and private state directory. Pipe a literal query (up to 256 UTF-8 bytes, with an optional final line ending) on standard input. It scans saved user and assistant text only within the selected project and returns conversation IDs, conversation revisions and turn numbers, in conversation-ID and turn order. Reports at most 16 matches and whether more exist. Matching uses Unicode casefold; percent and underscore are literal. No excerpts, source metadata, personal history, other workspaces, mutation or model calls.

Review selected turns separately using project-chat-turn-show with the workspace revision, conversation ID, conversation revision and turn number returned by search. This avoids displaying unrelated conversation content before copying. Search uses one local read snapshot: a workspace change makes a reviewed project revision stale, but later turns have their own conversation revisions. This is a bounded owner-local scan, not an index, authenticated authorization or qualified retrieval across services. Search results themselves are private workspace metadata.

## Independent project appearance

Project appearance has a dedicated additive record keyed by local profile and project, with neutral defaults for existing workspaces and no read from general or other project preferences. Set a printable description (up to 1024 UTF-8 bytes), a fixed catalog glyph, and a six-digit RGB color. Colors are canonical uppercase hex; glyphs are identifiers, not markup or executable content. Set/reset requires the current project revision, including changes to instructions, items or creation of a project chat (completed chat turns have a separate conversation revision); the existing read/list formats are unchanged. Avoid entering sensitive text in command arguments or project descriptions. Appearance is not sent to inference or added to portable content copies. This is metadata only, not a graphical rendering/accessibility qualification.

- project-appearance-show --project ID
- project-appearance-set --project ID --revision N --glyph GLYPH --color '#RRGGBB' [--description DESCRIPTION]
- project-appearance-reset --project ID --revision N

Project-only executable MCP grants, independent model settings, retrieval, memory/cache, automation and authenticated membership remain planned. No credential handling or live connector execution is added.


## Project connection inventory and native text sources

Each workspace has an initially empty independent connection inventory (maximum 32 definitions). Add and remove revision-checked records with a unique local label, provider label and account label; these are bounded non-secret identifiers only, not endpoints, credentials, authorization or executable configurations. All records report unconnected and execution unavailable. Do not put secrets in labels. No network, MCP transport, tool call, discovery or protocol compliance is implied; live integration requires qualified Identity, Mesh and privacy/security contracts and the current official stateless MCP baseline.

Each workspace separately stores up to 32 explicitly entered immutable UTF-8 text sources, 16 KiB each and 256 KiB combined body bytes. A title and user-entered provenance label identify a copy; SHA-256 detects content drift when reading, not authenticity or verified origin. List returns metadata only; show reads the selected text. Removal is logical, not secure erasure. No remote fetching, automatic prompt inclusion, cross-project copy, persistent indexing or automatic model retrieval yet. Both inventories use the existing project revision and are independent of general AI and other projects. Owner-local plaintext scope only; no authenticated tenant isolation, backup or sync qualification.

- project-connection-add --project ID --revision N --label LABEL --provider PROVIDER --account-label ACCOUNT
- project-connection-list --project ID
- project-connection-remove --project ID --revision N --connection ID
- project-source-add --project ID --revision N --title TITLE --provenance LABEL (body stdin)
- project-source-list --project ID
- project-source-show --project ID --source ID
- project-source-remove --project ID --revision N --source ID


## Explicit project source search

Run project-source-search --project ID --revision N [--limit N] with the existing accounts CLI and an explicit profile; the literal query is read from stdin (256 UTF-8 bytes maximum, printable nonblank). Search title, user-asserted provenance and body using Unicode casefold; percent and underscore are literal characters. Search checks the selected project revision and all scanned source body digests, and returns only metadata in deterministic title/ID order, at most 16 matches plus an explicit truncation flag. It does not expose source bodies, read other projects, query external systems, use embeddings, send text to a model, or change the project. Review and read a selected source separately; no automatic context inclusion. This is an owner-local bounded scan, not authenticated search or a durable index.


## Explicit source-aware project conversations

The existing accounts chat command accepts repeatable --project-source ID with --project-context PROJECT REVISION. Review the current source text and destination model before including it. Up to four source and copied-item references combined, optional reviewed project instructions, and the existing 32 KiB encoded prompt/history limits apply. All selections are read in one revision-checked project snapshot; source body digests are verified, and source title, user-asserted provenance, digest and text are supplied only as untrusted reference data in the user request. This is not a prompt-injection prevention guarantee. Missing, stale, duplicated, corrupt, out-of-scope or oversized selections fail before inference. No source is selected automatically.

Supports existing unsaved or project-chat saved requests, complete and streaming, including explicit project-only resume. Saved turns retain source ID/digest references in provenance, original user text and response, not a second copy of expanded source text. Save rechecks project and conversation revisions, source existence and content digest; in-flight source removal or drift refuses the save, but cannot retract text already sent to the selected numeric-loopback model endpoint or previously displayed output. Resume replays prior conversation turns, not source documents automatically; earlier user or assistant text can still contain source-derived material. Explicit inclusion is not a provider privacy or retention guarantee, authenticated authorization, automatic retrieval, or qualified MIPS integration. No external provider connection, credential handling or new dependency added.


## Selected project conversation copies

Use project-chat-search to find turn references, then project-chat-turn-show to review selected text at the returned revisions. Alternatively, project-chat-show displays the full conversation and project-show displays the workspace revision. Recheck both revisions before exporting. Run project-chat-share-copy --project ID --project-conversation CHAT --revision N --conversation-revision N --turn N with the same account CLI and an explicit profile. Repeat --turn for up to 20 distinct complete turns. Both reviewed revisions must still match. Output on standard output uses the existing version-1 chat-copy format, with the selected turns in original order and no project/chat/profile identifiers, model or source provenance, instructions, or attached content copied separately. Export does not contact a model or send anything to a recipient.

Inspect the output before moving it: selected messages can themselves contain sensitive or source-derived text. The existing history-import-copy command creates a new independent personal conversation only when explicitly invoked; it does not link back to the source project. No recipient grants, expiry, revocation, authenticated sharing or production recovery are provided. The existing portable text and output byte limits apply.

## Independent project model preference

Each workspace can store its own requested model ID and explicit streaming
declaration, independently of other workspaces and the general profile catalog.
Use the existing accounts CLI with the explicit local profile and private state
directory:

- project-model-show --project ID
- project-model-set --project ID --revision N --model MODEL [--streaming]
- project-model-clear --project ID --revision N

Set and clear advance the workspace revision atomically. A configured preference
is selected on project-context chat, including unsaved requests with no selected
references. No profile alias override or streaming without a declaration is
accepted for that configured workspace. Unconfigured workspaces retain their
legacy explicit account-model behavior for compatibility; show returns null
rather than silently copying general preferences into their settings.

The selected model and reviewed workspace revision are checked before transport.
Saved project turns record the requested model, project-default alias and
model_scope=project; a concurrent settings change prevents saving the turn.
This is not remote cancellation: text already sent to the existing loopback
provider cannot be recalled. No new endpoint, credential, provider discovery,
model downloads, actual streaming qualification or authenticated isolation.
The additive preference table should be preserved during rollback.


## Project conversation branching

Use the existing accounts CLI with an explicit local profile and private state
directory. Review the current workspace and parent conversation revisions:

- project-chat-fork --project ID --project-conversation PARENT --revision N --conversation-revision N --through N
- project-chat-lineage --project ID --project-conversation CHILD

Fork creates a new conversation within the same workspace, copying an explicit
prefix of zero or more complete turns (up to 100). It preserves the original
saved provenance without resolving or reattaching old references. The parent
remains unchanged, and new turns in either conversation are independent.
Lineage returns direct-parent ID, its revision at fork time, and prefix length,
without message content. Existing chats have no parent metadata.

Both reviewed revisions must match during the atomic fork transaction. Copied
turns count toward the existing project byte quota and the child counts toward
the existing chat limit. An unavailable prefix, stale revision, wrong scope or
capacity failure creates no child and does not advance the workspace revision.
Successful creation advances the workspace revision once.

No model request, implicit source access, cross-project copy, automatic replay,
in-place regeneration or authenticated collaboration. Explicit continuation
uses the existing project chat commands with the child ID and fresh workspace
revision. Preserve the additive lineage table during source rollback.


## Project response regeneration

The native conversation browser also offers Regenerate reviewed response.
Review a saved turn first, then explicitly confirm the exact selected user
prompt, current model and destination. This desktop path sends the prompt
only; no history or reference replay and no streaming. The existing atomic
regeneration operation saves an independent branch containing the preceding
complete prefix plus the new answer, and selects it for review. Original
turns remain unchanged. A cooperative Stop regeneration control prevents
branch creation if accepted before the save phase; it cannot guarantee
provider cancellation. Failed or stale requests require refresh and fresh
review, never automatic retry. No additional branch is created before
inference succeeds.


Use project-chat-regenerate --project ID --project-conversation PARENT --revision N --conversation-revision N --turn N --confirm-send with the existing explicit profile and private state directory. Review the selected prompt and model first. Add --resume only to authorize sending earlier saved turns (the existing gateway limits apply: at most eight complete turns and 32 KiB of combined text). No old selected answer, later turns, automatically reattached source documents, instructions, personal memory, or other workspaces are sent. Earlier transcript text may itself contain sensitive source-derived material.

The current configured project model is used; an unconfigured project uses the account default. This complete-response-only operation creates an independent branch containing the preceding complete prefix and a new response to the saved user prompt, with explicit regenerated-from and requested-history provenance. It returns only the new conversation ID. The original is unchanged. Both revisions and capacity are checked before transport and again before the atomic branch-and-turn write. An inference failure or stale revision creates no branch. Text already transmitted to the existing numeric loopback provider cannot be recalled. No external fallback, streaming regeneration, automatic reference replay, authenticated isolation or qualified provider is claimed.

## Explicit desktop draft checkpoints

Save local draft, Restore saved draft and Remove saved draft operate on one
bounded prompt checkpoint per existing profile/project/conversation. Saving is
explicit, with a plaintext storage warning; replacing or deleting a checkpoint
requires confirmation and the exact observed token. Stale target revisions
refuse saves. Restoring replaces editor text only, resets history and streaming,
and never sends a request. A checkpoint can predate the current conversation or
already have been sent: review and refresh before sending. Checkpoints survive
reopening and successful sends until explicitly removed. They are not exported,
synced or automatically restored, and removal is logical, not secure erasure.
Use synthetic data only; this is not authenticated or encrypted storage.

## Direct conversation lineage navigation

Select a saved project conversation and choose Find related, then select
a direct parent or child branch and choose Open related. Each reference shows
the copied prefix length; zero means no preceding complete turns. The related
conversation's current revision must match the reviewed project inventory.
Opening it clears the old turn preview and requires explicit turn review.
This is read-only metadata navigation, not a comparison of response contents,
a recursive family tree, a model request, or an authenticated sharing feature.

## Compare saved regenerated responses

Find related on either a direct regenerated branch or its original conversation,
select the other conversation, and choose Compare responses. The read-only
dialog displays the shared prompt and original and regenerated answers side by
side. Both current revisions, direct lineage, the stored regeneration reference
and exact prompt equality must match in one database snapshot. Ordinary forks,
missing turns and stale selections are refused. Comparison uses saved text
only; no model request, context replay, export, data modification or automated
quality judgment. This is a local snapshot, not authenticated sharing.

## Saved request provenance inspection

Review a saved conversation turn and choose Inspect provenance. The read-only
dialog displays recorded model and context metadata, including saved source
identifiers/digests, instruction inclusion, replayed turn numbers and regeneration
references where present. Unknown fields are omitted; missing fields say Not
recorded. The current profile model and current sources are never used to fill
historical gaps. Account/project and turn revisions are checked; invalid metadata
is refused. No source body, credential, automatic request, export or data change.
Local metadata is not provider attestation or a complete replay log.

## Explicit desktop project instructions

The desktop composer offers an unchecked Include saved project instructions control. Selected instructions are wrapped by the existing project-context builder and reviewed in the exact outgoing message preview, with any selected history. The combined byte limit applies. The original prompt and instruction-inclusion flag are saved, not the contextualized wrapper. Revision or request changes deny transmission or persistence as appropriate. Refresh, model changes and draft restoration reset instruction selection. Sources, item copies and tools are not automatically included.

## Explicit desktop project sources

Choose saved sources in the desktop composer to include up to four sources from the current project. Nothing is selected by default; choosing a source displays metadata only. The exact selected source text and any opted-in instructions and history appear in outgoing-message review. Combined byte limits apply. Saved turns retain the original prompt and source IDs/digests, not an independent context archive. Scope, revisions and digests are revalidated before transport and save. Refresh, model changes and draft restoration reset selection. No external fetching, automatic retrieval or tool use is introduced.

## Explicit desktop project items

Choose saved items to include existing prompt and conversation copies from the current project. The item and source pickers share a four-reference limit. Exact selected copies are reviewed as untrusted reference data, with optional instructions and history; no live conversation or original prompt library retrieval occurs. Saved request provenance records the item identifiers alongside source digests. Refresh, model changes and draft restoration clear both selections. No implicit attachment or external retrieval is introduced.

## Desktop project connection definitions

Open Project connections in the conversation browser to review, add or remove local connection definitions at the current project revision. Each definition has three non-secret labels. Confirm each change, and reopen the refreshed inventory after a committed write. No credentials, endpoint, provider grant, MCP connection, discovery or execution is created. Removal deletes only the local definition, not provider authorization. The local account label is not a verified identity. Use synthetic labels only until the authorized connector and identity contracts are qualified.

## Desktop project appearance

Open Project appearance in the project conversation browser. Edit the printable description, select one of twelve catalog glyphs, and enter a six-digit RGB color. Preview and Use defaults modify the unsaved editor only. Explicitly confirm Save appearance to apply at the reviewed revision. The header renders the original vector glyph against the selected color, with black or white foreground selected for contrast and a text label for glyph, RGB and description. No change to global or other project settings; no inference transmission, credentials or network. Stale revisions and invalid values refuse the change; unchanged settings do not advance the revision. Physical accessibility and platform qualification remain outstanding.

## Independent desktop browser theme

Browser theme selects System, Light or Dark for the current project conversation browser. Preview and reset are unsaved until confirmed. The project-local preference is independent of account and project offline HTML sharing themes; a separate additive table retains only non-system choices. Scoped Tk widget styles do not switch the global Tk theme or other windows. System restores the captured native widget defaults. Application-owned child dialogs and composer inherit the browser theme; native widget rendering and physical accessibility need platform qualification. No inference, external traffic or content changes.

Project theme continuity: the composer, reference picker, exact request review, saved provenance, comparison, connection definitions and appearance/theme editors inherit the current browser window's effective display mode. Native OS confirmation boxes retain their native styling. The theme editor preview stays independent of persisted settings. No global theme changes, new storage or inference effects. Platform-specific child styling failure restores native widget defaults. Physical accessibility and cross-platform verification remain outstanding.
