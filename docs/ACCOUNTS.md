# Multi-account identity and context

This page is about named profiles of the command line on one computer. What each person keeps on a server is in [SERVER-ACCOUNTS.md](SERVER-ACCOUNTS.md).

Founder-directed requirement: support Personal, GoreeCloud, GoreeWorks and arbitrary additional named accounts. One owner may have multiple authenticated identities; separate users may have distinct identities and authorized memberships. Account ID must not be derived from mutable display name at production integration. Account switcher shows only accounts bound to validated sessions or explicit membership; sign-in, sign-out, revocation and reauthentication remain Identity responsibilities. A profile is not a principal or authorization credential.

## Development implementation

Owner-local registry accepts explicit immutable account IDs and editable-by-future-command display labels, separate local endpoint/model settings, per-account token environment variable, explicit selection on each account chat request, no fallback to another account or global token. Uses an explicit absolute directory, owner-only mode 0700, per-account exclusive 0600 files, no final-component symlinks, validated data and bounded reads. No credentials are persisted. Opt-in conversation turns can be stored in a private owner-local SQLite database; ordinary chats remain unsaved. Application account scoping is not a user authorization boundary. Trusted parent path and local OS account are the boundary; same OS user can read all profiles. Not encrypted storage, authenticated sessions, distinct user access controls, safe shared-host hosting or cloud/provider isolation. No default accounts instantiated outside tests; examples are operator-created.

## Required production architecture

- GoreeCloud Identity: validated issuer/subject, session binding, membership and account switching, explicit sign-out/revocation and MFA per qualified contract; deny by default.
- Separate account-scoped conversations, projects, memory, instructions, knowledge, embeddings, artifacts, files, preferences, credentials, connector grants, scheduled jobs, agents, usage and audit records. Bind tenant on the server from authorized session, never client-supplied identifier alone.
- Explicit separate grants for Personal, GoreeCloud, GoreeWorks and custom identities. No ambient connector credential reuse, background work must retain initiating account scope, switch clears active UI state and cancels or isolates outstanding responses.
- Family/shared workspaces are explicit membership, not silent sharing. Account deletion/export and memory controls require validated authority, retention, recovery and cross-account negative tests.
- Open Sync namespaces by authenticated account; GoreeShield handles privacy, Wardveil verifies isolation; UI switcher and Mesh scoped service calls.
- Test unauthorized account access, spoofed IDs, revoked sessions, concurrent switches and response races, cross-account retrieval, tokens and jobs, export/delete and recovery. No multiuser release until verified.

Identity source review at this stage showed only a README at repository root, no verified authentication contract. Do not invent Identity integration or use account names as login.

Explicit `--resume` and `--conversation` select recent history under the named profile. The gateway accepts only complete user/assistant pairs, with a maximum of eight prior turns and a combined 32 KiB UTF-8 text budget including the new prompt. A contiguous recent suffix is used; older turns may be omitted without modifying stored history. No automatic replay, cross-account context, global memory or authenticated session claim.

Conversation forks and exports use the selected existing account; wrong-profile access fails. Forks copy a bounded prefix transactionally, with same-account lineage and independent future writes. Export emits a versioned complete snapshot to stdout; the owner must protect that output. Application scoping is not authentication. No cross-account transfer or import, secure deletion, recovery or production data qualification.

## Requested model provenance
An additive turn_models table attaches requested model ID and alias to completed turns in the same transaction as the turn and revision update. Old records are not backfilled. Existing read and version 1 export retain their previous format. Explicit history-show --include-models returns sequence, user, assistant and model_provenance (null when unknown); history-export --include-models emits version 2 with these records. Branch copies preserve metadata. Metadata is a request record, not authenticated provider identity or weights. Protect exported content and model names; no endpoint or token included. No production schema migration or recovery certification.
