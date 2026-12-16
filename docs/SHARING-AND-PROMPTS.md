# Prompt Library, sharing and collaborative projects

## Implemented owner-local foundation
Each existing local profile has its own explicit reusable prompt library (up to 100 entries). Create, list, inspect, revision-checked edit/remove, and export/import independent prompt copies. Title up to 128 printable characters; body up to 32 KiB UTF-8. No automatic model execution, private-memory capture or account credential transfer. Copy export includes only title/body and format/version; import validates exact schema, duplicate keys, size and content and creates a fresh record. Chat copy export selects 1–20 complete turns from a reviewed conversation revision, in conversation order, without source IDs, lineage, account/model metadata or unrelated turns. Text itself may contain private information; inspect and redact manually before transferring. Copies are not live access grants, cannot be revoked remotely, and explicitly imported chat copies become independent conversations with unknown model provenance. Existing complete history export remains available. Owner-local plaintext SQLite is not independently authenticated isolation.

CLI commands use the existing accounts command and explicit private state directory. prompt-add --id PROFILE --title TITLE (body stdin); prompt-list --id PROFILE; prompt-show --id PROFILE --prompt-id ID; prompt-edit --id PROFILE --prompt-id ID --revision N --title TITLE (body stdin); prompt-remove --id PROFILE --prompt-id ID --revision N; prompt-export --id PROFILE --prompt-id ID --revision N; prompt-import --id PROFILE (JSON copy stdin); history-share-copy --id PROFILE --conversation ID --revision N --turn N (repeat for selected turns). Export writes to stdout only; no delivery or publication. Avoid sensitive text in argv, logs and public source.

## Required product experience (planned)
Dedicated per-user Prompt Library: folders, collections, tags, favorites, search, template variables, version history, duplication, model preferences, import/export, insertion into chat, sharing and shared project collections. Private by default. Explicit prompt/chat sharing: recipient invites, project grants, optional link access only after separate security qualification, preview/redaction, expiration, revocation, copy-to-own-account and explicitly authorized live collaboration. Share only selected content; never implicitly include memories, personal instructions, credentials, connectors, hidden context or attachments. Imported text remains untrusted data.

Collaborative AI projects: authenticated members and invitations, owner/admin/editor/contributor/viewer roles and limited guest grants, shared project chats, instructions, prompts, files, knowledge, artifacts, comments, mentions, activity and revision/conflict handling. Personal content stays private. Authorization is server-enforced on every object, query, export, retrieval, model action, sync and invitation acceptance. Stable Identity subject binding; no client-supplied profile label as authorization. Deny by default, expiring/revocable invitations, least privilege, last-owner protection, explicit transfer, no inherited personal connectors or memory. Shared resources have independent provenance and retention. Revocation must invalidate access and derived caches; offline copies already disclosed cannot be remotely guaranteed erased. Auditable events without content/secret logging.

All six MIPS apply to the eventual shared product: UI for accessible sharing and permissions, Identity for authenticated membership, Mesh for approved interfaces, Open Sync for scoped collaborative state/conflicts/revocation, Wardveil for abuse and incident monitoring, GoreeShield for applicable data protection. Contracts and end-to-end integration unverified. No public links, live sharing service or real invitations until authenticated authorization, encryption, sync, rate limits, audit, recovery, negative cross-user and revocation tests pass. No production data or deployment.

## Organization and recipient copies
Owner-local library supports a collection label, up to 12 case-insensitively distinct tags, favorites, literal Unicode case-insensitive search of title/body/collection/tags, and combined filters. Existing records default to unorganized; existing prompt-list/show/copy formats unchanged. prompt-organize replaces the entire organization metadata at the reviewed revision, incrementing the same revision as body edits. prompt-browse supports --collection, --tag, --favorites and --search (query stdin; 256-character limit). Result metadata excludes prompt bodies. Export/import deliberately omit organization metadata and source identity.

The history-import-copy command accepts the minimized version 1 chat copy via bounded stdin. It validates exact schema, duplicate fields, 1–20 complete turns, existing per-turn and aggregate byte limits, and creates a fresh conversation atomically in the chosen profile. No inherited model identity, branch IDs, source account, settings, credentials, memberships or live grants. Imported text is untrusted; review before explicit resume. No model call occurs during import. Already disclosed copies cannot be revoked. No authenticated recipient identity, live collaboration or public sharing link.

## Project workspaces
Private profile-scoped project CRUD (create/list/read/rename) and snapshot attachment/removal. Tests exercise profile and project scope, independent snapshots, source and destination revision checks, selected content, capacity rollback and no model transport. No service, live grant or authenticated collaboration.

Project instructions and explicit selected project context are implemented for owner-local unsaved complete and streaming requests. No implicit personal context, saved conversation integration, authenticated collaborators or live sharing. See PROJECTS.md.

Project conversations now have separate local persistence and explicit context selection; no authenticated sharing or invitations.


## Browser-readable offline copies

For either personal history-share-copy or project-chat-share-copy, add
--format html to the existing revision-checked selected-turn command. Redirect
the output into a new private .html file (use a private directory and umask 077;
review the destination first). The recipient can open the file in a standard
browser without an account. JSON remains the default, importable format.

The view is static, responsive, printable and light/dark aware. It uses escaped
plain message text, no JavaScript, external images, links, forms, tracking or
external fonts. A restrictive content security policy is included. Only selected
turn text is rendered; identifiers, model metadata and provenance are excluded.
Review message text for sensitive content before sharing. A downloaded file is
not revocable. This does not create a public link, host a page or send a message.
Markdown syntax is shown literally; active rich content is intentionally absent.
