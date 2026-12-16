# MCP connection management

The owner-local MCP profile store now supports a complete definition lifecycle.
It is not a network connection manager or executable permission store. Existing
definitions remain unconnected after the additive migration.

With the accounts CLI, private state directory and exact selected account,
optionally project and agent:

- mcp-list [--query QUERY] [--status unconnected|disabled]
- mcp-show --connection ID
- mcp-update --connection ID --revision N [--label NAME] [--endpoint HTTPS_URL]
  [--purpose general|search]
- mcp-disable --connection ID --revision N
- mcp-restore --connection ID --revision N
- Existing mcp-add, mcp-add-catalog and mcp-remove remain supported.

Read the independent MCP definition revision from mcp-list/show before each
mutation. Search matches labels, purpose and catalog ID, not endpoint text.
The catalog association remains immutable; catalog-defined purpose cannot
be changed. A changed endpoint or custom purpose disables the definition
until explicitly restored. Label-only edits retain existing preference.
Disable preserves configuration; restore changes the preference back to
unconnected and grants no execution authority. Removal cascades only the
associated local origin/preference records. Repeated disable/restore
requests advance the reviewed revision, even if preference is unchanged.
Archived agents remain inaccessible until restored through the agent
lifecycle. No cross-scope copying or inheritance.

Every definition reports qualification not-assessed and execution_available
false. Never claim a configured or restored definition is connected or
qualified. A future admission system must use actual independently verified
provider/SDK/transport evidence, current permissions, authenticated identity,
expiry/revocation, and a distinct runtime boundary; no user-entered boolean
may establish trust. Endpoint changes must invalidate prior admission.
No network requests or tool execution occur in this slice.

The structured settings registry reports configured (unconnected) and
disabled definition counts for personal/project scopes, excluding agent
definitions. The separate mcp_definition_revision is not the presentation
or project workspace revision. Counts do not expose addresses or credentials.
Agent-specific counts are available via the scoped MCP inventory.

Native client should offer My MCP Connections with search, status filters,
readback, edit, disable, restore, and explicit removal, showing qualification
independently of user preference. First-party and third-party libraries
remain offline discovery catalogs. Native UI, secure credential custody,
provider qualification, live authentication and integration, full MIPS
acceptance and release remain outstanding. Rollback preserves the additive
disabled-preference table; an older client cannot interpret that preference,
so never introduce execution while older clients lack the runtime gate.
