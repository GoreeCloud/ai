# MCP tool inventory review

Owner-local, offline inspection of explicitly supplied tool descriptions.
This feature is a review aid, not MCP transport, discovery, authentication,
tool approval, schema enforcement or invocation. No network requests occur.

The accounts CLI uses the existing private state directory and exact scope
(--id, optionally --project and --agent), and --revision from
mcp-list. Individual review commands also require --connection. For preview and record, pass a complete JSON object containing only
a tools array via stdin.

- mcp-tools-summary: show counts and per-connection review metadata for one
  exact scope, in a single database snapshot. No manifest or connection
  argument is required. Returns at most 32 connections in the same order as
  the unfiltered definition inventory. Any corrupt review refuses the entire
  summary; no partial or cross-scope result. Disabled definitions remain visible.
- mcp-tools-status: show unreviewed, current or outdated review state, the
  recorded revision, manifest digest and tool count without reading stdin.
  An unreviewed connection has null review metadata; a reviewed empty
  inventory has a count of zero. No tool names, descriptors, labels or
  endpoints are returned. A current review is not live provider evidence.
- mcp-tools-preview: show bounded tool descriptions, schemas, annotations,
  complete descriptors, fingerprints, and differences against the previous
  recorded review.
- mcp-tools-record --expected-digest DIGEST --confirm-review: record the exact
  manifest fingerprint reviewed by the operator; advances the scope revision.
- mcp-tools-forget: remove the recorded fingerprints at the reviewed revision.

The accepted input is a deliberately bounded subset, not a protocol
implementation: max 128 KiB, 64 unique tools, ASCII names, object input
schemas, bounded nested JSON, no duplicate keys, non-finite numbers or
partial/paginated responses. Full descriptors are fingerprinted using
version-local canonical JSON; array order within a descriptor is significant,
tool order and object key order are not. Schema references and other supplied
metadata are inert data. Never resolve or execute them, trust annotations,
or interpret descriptions as instructions. Review UI must display them as
escaped untrusted text. Do not supply secrets in descriptions or schemas.

Only tool names and hashes, manifest hash and reviewed scope revision are
stored; raw descriptions/schemas are not persisted. Stored fingerprint records with duplicate JSON keys or non-text storage are rejected. Added/removed/changed
names are compared with the historical baseline. Any later scope revision
makes the baseline non-current, including unrelated configuration changes.
This conservative invalidation is intentional. Disabled definitions can be
inspected offline; review does not enable them. Removing the definition
cascades the fingerprint record. Archived agents and foreign scopes reject
access. No execution grant is produced; qualification remains not-assessed.

Next: qualify a standard MCP SDK and narrowly scoped read-only transport,
actual provider identity and permission boundaries, credential custody,
tool schema validation and revocation. A reviewed manifest does not prove
provider identity, tool behavior or read-only status. Native UI, MIPS
verification and release remain outstanding. Preserve the additive review
table on rollback.
