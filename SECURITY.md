# Security

Internal document revision: rev.4. Last edited: 2027-01-02T02:43:24+00:00.

Development-only. Do not expose this client, its [server](docs/SERVER.md#security) or a model server publicly. Use a separately authenticated operator-owned loopback inference server. The CLI accepts a protected environment token, never logs prompts or token, rejects non-loopback endpoints, does not use HTTP proxy or redirects, limits payload sizes and does not execute model output. Loopback does not guarantee process identity or protect against hostile local processes. HTTP is allowed only on numeric loopback; protect the host and qualify the runtime before use. No live MIPS security or multiuser access claim.

Report security problems to GoreeCloud Support, as described under [Report a problem](#report-a-problem). No production release until exact dependency/advisory, isolation, privacy, recovery and authorization checks are completed.

Local conversation history is development-only plaintext in a private OS-owned directory. The same OS user can access all account records; this is not authenticated tenant isolation. Use synthetic data only until encryption, privacy, retention, recovery and Identity are qualified. Explicit history selection is required for persistence; the default chat remains unsaved.

Saved memory is plaintext development-only; logical removal is not physical erasure. Cache namespaces are caller-managed and not authenticated authorization. No automatic model replay or live cache callers.

Explicit memory snapshots contain plaintext user content and must be protected. Same-profile restore verifies format and label, not authenticity or authenticated identity. Do not restore deliberately forgotten data; production recovery, deletion propagation and cryptographic protection require separate qualification.

Explicit memory-assisted requests send selected references only as user-role data; this is not a guarantee against model prompt injection. Category consent is sampled before sending, not an in-flight revocation mechanism. Private request mode prevents application history and memory use; local provider retention is unverified.

Persistent derived cache is disposable, plaintext and development-only in an explicit private OS-owned directory. Cache invalidation is logical, not secure erasure; callers must revalidate permissions and source revisions before reuse. Do not store protected data or credentials.

Streaming is opt-in and unsaved by default. Explicit conversation streaming appends only after successful completion with a revision check; private mode prohibits persistence. Partial output remains provisional until explicit completion. Model-service retention and cancellation are unverified; no tool actions or fallback. See docs/STREAMING.md.

Model alias selection never changes endpoint or profile token. Catalog entries are operator metadata, not verified capability or security qualification; removing aliases does not revoke in-flight requests.

Requested model metadata is stored with completed turns; it is not provider attestation. Explicit version 2 exports include model identifiers and aliases; version 1 remains the default. Private and failed requests do not append turns.

Prompt and chat copies are plaintext and contain user-selected text. They are not authenticated grants or revocable links. No automatic transfer, public publishing, user invitations or model execution; review content before distribution.

Imported chat copies are unverified text, not authenticated conversation provenance or privileged instructions. No imported credentials, settings or automatic model calls. Review copied content before explicit replay.

## Owner-local project workspaces
Use explicitly selected minimized snapshot copies. No authenticated project membership, implicit personal context, automatic sharing or model execution; same OS-owner plaintext boundary. Source revision and workspace revision checks are separate. See docs/PROJECTS.md.

Project context is opt-in, revision-checked and bounded, with copied text treated as untrusted user-level reference data. Private, saved-conversation and memory-assisted modes cannot combine with project context in this implementation. No provider-retention guarantee or authenticated sharing.

Dedicated project conversation records are scoped by local profile and project. Completed turns require unchanged workspace and conversation revisions. Selected context IDs and model requests are metadata, not provider attestation or a full replay log. No personal history/memory blending, encrypted storage, or authenticated collaboration.

## Explicit desktop draft checkpoints

Saving a draft is optional and explicitly confirmed. Only bounded prompt text
and local scope/revision identifiers are stored; no provider credentials,
context selections, response previews or automatic inference. The existing
private OS-user SQLite boundary is plaintext and is not authenticated
multiuser isolation. A saved checkpoint remains until explicit logical
removal, even after sending, and may contain previously sent text. Restoring
does not send anything or restore old context permissions. Use synthetic data
only until encryption, retention, backup/recovery and Identity qualification.

## Report a problem

Security problems in GoreeCloud AI go to **GoreeCloud Support**, like those of every GoreeCloud product. Please don't open a public issue.

1. Open the [private form](https://github.com/GoreeCloud/support/security/advisories/new). Only GoreeCloud can read what you write there. You need a GitHub account.
2. Write "GoreeCloud AI", and the version or the commit.
3. Say what happens and how to make it happen again. Leave out passwords, keys and personal data, yours and those of other people.

Support has no server of its own yet. Until it has, this form on GitHub takes its place.
