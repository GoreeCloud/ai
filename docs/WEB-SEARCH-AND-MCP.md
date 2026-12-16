# Native web search and user-managed MCP tools

Founder requirements: users can easily add their own MCP tools; chats support
built-in web search and optional MCP search providers. Provide one native
search control in personal, project and eventual agent chats. Native search
must not depend on installing an MCP connection. Present the provider,
explicit query, actual activity, partial failures and numbered sources.
No silent provider fallback or automatic disclosure of private chat context.

## Current native search development slice

Use the existing designated SearXNG service at searxng.goreecloud.com over
verified HTTPS, fixed POST /search, JSON response, no redirects or arbitrary
URL fetching. Reuse the existing service; transition to qualified first-party
GoreeCloud Search when accepted. Historical private-route qualification does
not establish that the current hostname is reachable from all clients.

With the accounts CLI and an explicit private state directory:

- web-search --id PROFILE --confirm-search (read a single-line query on stdin)
- chat --id PROFILE --web-search "reviewed public query" --confirm-search
  (read the actual chat prompt on stdin)
- Add --project-context ID REVISION for a scoped unsaved project request.

Only the reviewed query is sent externally. The local model receives the
chat prompt and bounded normalized results as untrusted context. No private
mode, saved history, streaming, alternate profile aliases, attached project
items, memories or source files in this slice. Do not place secrets in search
queries or command arguments. The search service and upstream engines may
observe the query. Explicit consent is required per invocation. Response size,
query bytes and result counts are bounded; failures and empty results refuse
generation. No result links fetched or executed. JSON output includes answer
and evidence, not independently validated model citations. Local model and
scope revisions are checked before/after inference, but sent data cannot be
recalled. The adapter is a development candidate, not a live service
availability claim. Tests use a mocked HTTPS boundary and local model fixture.

## Custom MCP setup

- mcp-list --id PROFILE [--project ID] [--agent ID]
- mcp-add --id PROFILE --revision N --label NAME --endpoint HTTPS_URL
  [--purpose general|search] [--project ID] [--agent ID]
- mcp-remove --id PROFILE --revision N --connection ID
  [--project ID] [--agent ID]

Read the independent MCP definition revision from mcp-list. Setup stores
a label, HTTPS endpoint and intended purpose. A project or agent must exist
in the exact selected owner scope; archived agents reject access. At most
32 definitions per scope. No inline credentials, query strings, fragments,
shell commands or custom ports; never put secrets in endpoint paths.
Definitions are not connections, tool grants or network admission.
No endpoint is contacted or automatically discovered. Personal, project and
agent definitions are independent; project metadata does not inherit personal
settings. The earlier project connection-label inventory remains unchanged.

The native setup UI should guide users through server address, authentication
method and explicit connection test, with optional advanced configuration.
Use qualified MCP transports/SDKs and Mesh/Nexus contracts, separate secure
credential custody, protocol negotiation and reviewed tool discovery.
Support secure local servers and qualified standard remote transports after
independent security and compatibility testing; this initial metadata profile
does not claim stdio or live transport support. Show permissions, provider
icons, enabled tool inventory, scope, connection health and revoke/remove
actions. Imported configurations are data, never executable authority.
For search, allow user selection of a qualified MCP search capability with a
reviewed input/output contract and per-request consent. Do not silently route
native search queries to MCP providers. No broad tool grants, arbitrary
network probes, shell launch, autonomous external actions or implicit
credential inheritance. Optional MCP search invocation is not implemented
in this slice. Before production, qualify Identity, Mesh, UI, Open Sync,
Wardveil and GoreeShield, revocation, retention, scoped authorization,
provider compatibility, transport isolation, and actual accessible client
workflows. Preserve additive metadata tables on source rollback.
