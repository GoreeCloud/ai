# Owner-local project workspaces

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

## Collaboration admission

Existing accounts are owner-local profiles under the same OS identity, not independently authenticated users. Do not expose these CLI methods as an authenticated service. The Identity repository root was inspected and contains only README.md; no qualified membership/session contract established. Actual invitations, role changes, shared project storage and live access require verified identity, object-level authorization, retention, revocation, conflict handling, audit and recovery. All six MIPS apply to the eventual collaboration experience: UI, Identity, Mesh, Open Sync, Wardveil and GoreeShield. None of these integrations is established by the local workspace implementation. See SHARING-AND-PROMPTS.md for the broader product requirements.


## Project instructions and explicitly selected request context

Set, inspect and clear up to 4 KiB of UTF-8 project instructions. Instruction updates increment the same project revision as workspace edits. Existing projects default to no instructions. The local CLI supports unsaved complete-response and streaming chat with explicitly reviewed project context. Select the project and exact revision, up to four immutable item IDs and/or its instructions. No implicit instruction inclusion or retrieval. The selected material and revision are read from a consistent local database transaction, then serialized as user-role text alongside the current request. Project instructions are user-level preferences; copied prompts/chats are reference data, not privileged commands or tool permissions. Text boundaries are not a guarantee against model prompt injection. The combined serialized prompt is limited to 32 KiB UTF-8; oversize requests fail without truncation. Do not assume the provider has a corresponding token budget.

Commands using the existing accounts CLI, private state directory and explicit --id PROFILE:
- project-instructions-show --project ID
- project-instructions-set --project ID --revision N (instructions via stdin)
- project-instructions-clear --project ID --revision N
- chat --project-context ID REVISION --project-instructions --project-item ITEM (optional repeat, up to four) --stream (optional; request via stdin)

Include instructions only by explicit flag; item selection is independent. Reject missing/duplicate items, unavailable or stale projects, absent selected instructions, and incompatible private, saved-history, resume or saved-memory options. No personal library/history/memory retrieval, automatic context selection, transcript writes or model provenance storage. Selection is fixed at read time; an edit after selection does not revoke the already prepared request. Existing loopback profile endpoint and model credential rules remain unchanged. No provider-retention guarantee, authenticated project membership or live shared context. Stored data remains plaintext owner-local state. Test evidence uses synthetic fixtures, not the native inference candidate or a production provider.
