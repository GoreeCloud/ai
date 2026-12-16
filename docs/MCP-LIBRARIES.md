# MCP Library and GoreeCloud MCP

Founder requirements, December 15, 2026 CST: provide distinct permanent
navigation entries in the native client, also discoverable through Integrations
settings, for MCP Library (initial 100 third-party service targets) and
GoreeCloud MCP (first-party service targets for user-hosted deployments).
Retain My MCP Connections and Add custom MCP separately.

## Catalog contract (development)

The bundled offline catalog contains 100 third-party and 15 GoreeCloud
entries. No login, account state, external request or provider authentication
is needed to browse it. Entries are searchable, category-filtered, paginated,
and identified by stable IDs and icon keys. First-party entries require a
user-hosted service. No endpoint, executable tool schema, default credential,
automatic installation or live connection is bundled. Catalog-only means
a planned integration target, not verified provider MCP availability.

Run:

    python3 -m goreecloud_ai mcp-library --library third-party --query Gmail
    python3 -m goreecloud_ai mcp-library --library goreecloud --query Notebook
    python3 -m goreecloud_ai mcp-library --category calendar-and-tasks --limit 10
    python3 -m goreecloud_ai mcp-library --offset 25 --limit 25

The existing accounts CLI supports mcp-add-catalog with --id PROFILE,
--revision N, --catalog-id ID, --endpoint HTTPS_URL and optional --project,
--agent and --label. The user supplies their reviewed endpoint; no URL is
inferred from brand names or the self-hosted instance. Reuse the existing
MCP definition store; the catalog ID and initial purpose are recorded
atomically. The independent definition revision is available via mcp-list.
Catalog entries are not permission grants, and registration does not call
the provider. Settings exposes both navigation labels and real catalog counts.

## Native client and qualification

Show search, category chips, accessible list navigation and trusted local
provider icons, service purpose, hosting requirements, connection state,
and setup/connection actions. Make the catalog extensible by adding reviewed
entries, preserving stable IDs. Distinguish catalog-only, configured,
qualified, connected, unavailable and revoked states. Never infer provider
availability from a listing. First-party Work, Tasks, Memos and Notebook are
founder-requested targets, not claims of installed services. Qualify each
provider's actual protocol, rights, licensing, compatible SDK/adapter,
authentication, scope and revocation before marking it connectable. Prefer
qualified Mesh/Nexus service contracts and Vault/Keyring references where
applicable. No private data access or tool invocation without explicit
authorization; no implicit connection inheritance between account, project,
and agent. Local icons require asset/brand-rights review; use generic fallback.
No live discovery, automatic credential setup, network probing, tool
execution, native GUI or release claim in this development slice.
