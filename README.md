# GoreeCloud AI

Internal document revision: rev.20. Last edited: 2026-12-24T20:24:24+00:00.

**Your intelligence. Your data. Your control.**

A clean-slate, local-first intelligence workspace for self-hosted personal and family use. Original application and API contracts, independently maintained backend imports.

## Development baseline

The initial implementation is a local-only Python model gateway and a selectively imported pgvector-python dense-vector codec. It does not include a model, an inference server, a database, a deployed service, cloud connectivity, authenticated multiuser sessions, or a graphical application. Never send protected data to an unqualified installation.

Run on an operator-controlled Linux/Python 3.12 environment:

```sh
python3 -m goreecloud_ai --help
PYTHONPATH=engines/pgvector_python:. python3 -m pytest -q
```

To use the experimental client, independently install and configure an authenticated llama.cpp-compatible local server. Supply its bearer token via the protected environment variable GCAI_LOCAL_TOKEN, choose a model ID and pipe a prompt on standard input. The CLI only accepts numeric loopback addresses and refuses redirects and external fallback. No model is downloaded automatically.

```sh
printf '%s' 'Explain the water cycle.' | python3 -m goreecloud_ai --endpoint http://127.0.0.1:8080 --model local-model
```

See [architecture](ARCHITECTURE.md), [imports](IMPORTS.md), [features](docs/FEATURES.md), [roadmap](docs/ROADMAP.md) and [objectives](docs/OBJECTIVES.md).

Original source: Apache-2.0. Vendored pgvector-python files: MIT, with original license retained. See LICENSE and engines/pgvector_python/LICENSE.txt. No model-weight rights are granted.

Development only; not a qualified release or production service.

The [ephemeral native inference qualification API](docs/LOCAL-QUALIFICATION-API.md) supports fixed-prompt tests and explicit, bounded local chat development sessions with independent requests and optional explicitly supplied bounded history. It uses an independently staged, verified CPU worker and a temporary loopback listener; it does not include model weights, persistent conversation history or an installed production service.

### Server for your own apps (development)

[The server](docs/SERVER.md) lets your apps on other devices use the model on your computer. Each app gets its own access token. It is not deployed anywhere, and no app uses it yet.

### Local account contexts (development)

Use an absolute private state directory with an existing trusted parent. The account namespace is operator-local, not sign-in; it does not enforce separation between people sharing the same OS account. Conversation storage is explicitly opt-in and development-only.

```sh
python3 -m goreecloud_ai accounts --state-dir "$HOME/.gcai-accounts" create --id personal --name Personal --endpoint http://127.0.0.1:8080 --model local-model
python3 -m goreecloud_ai accounts --state-dir "$HOME/.gcai-accounts" create --id goreecloud --name GoreeCloud --endpoint http://127.0.0.1:8080 --model local-model
python3 -m goreecloud_ai accounts --state-dir "$HOME/.gcai-accounts" list
```

Use the selected account's own protected environment token (e.g. GCAI_ACCOUNT_TOKEN_GOREECLOUD), then use the accounts chat subcommand with its explicit ID. No global token fallback. See docs/ACCOUNTS.md. The legacy unscoped CLI remains development-only.

## Continuous validation

The review workflow uses pinned GitHub Actions, a read-only repository token, and hash-pinned test dependencies for Linux x86_64 CPython 3.12. Test pins reproduce the initial baseline, not a dependency security certification. Run the tests in an isolated environment. The Linux hosted validation uses Xvfb and a working Tk interpreter, and requires a nonempty test report with zero skips so desktop widget tests cannot silently disappear. Headless local runs may still skip graphical tests; use `PYTHONPATH=engines/pgvector_python:. xvfb-run -a python3 -m pytest -q` to exercise them. A virtual display is not physical-desktop, accessibility or cross-platform qualification. Other platforms and runtime dependencies require separate qualification.

### Local conversation history (development)

Create a conversation under an existing profile with the `accounts --state-dir <absolute-private-directory> history-create --id personal` command. It returns a conversation ID. Use `history-list --id personal` to list up to 100 recent conversations and `history-show --id personal --conversation <id>` to read up to 100 recent turns as JSON. Add `--conversation <id>` to the account chat command to save a successful turn. Without that flag, a chat is not stored. Add `--resume` together with `--conversation <id>` to explicitly replay up to eight recent complete turns from that conversation in the local model request. The current prompt and replayed text share a 32 KiB UTF-8 content budget; older turns outside the contiguous fitting suffix are omitted. Without `--resume`, even saved chats remain single-turn. Model token capacity is not measured by this byte budget.

Storage is a private-per-OS-user SQLite database in the explicit profile directory. Its contents are plaintext, and the account ID is an application-level namespace, not authentication. Use synthetic data only until encryption, retention, export, recovery and Identity are qualified. Server storage placement must be separately qualified; no production data placement is implied.

### Conversation branching and portable export (development)

Use `history-fork --id personal --conversation <id> --through 2` to copy the first two complete turns into a new conversation within the selected account, preserving the original and recording its lineage. Use `--through 0` for an empty branch. Use `history-export --id personal --conversation <id>` to emit a complete version-1 JSON conversation snapshot to standard output. Exports include message content and conversation/parent IDs, not account settings or provider credentials. Treat output as sensitive; do not send it to logs or public files. Both operations are bounded to 100 complete turns and 4 MiB of UTF-8 text; JSON output is capped at 16 MiB. Oversized operations fail rather than silently truncating. Import, restore, graphical branching and authenticated sharing are not implemented. Use synthetic data only.

### Cache and saved memory (development)

See [cache and memory](docs/CACHE-MEMORY.md). The internal cache is not yet wired into inference or retrieval. Explicit saved memory is managed through the account CLI: pipe synthetic text to `memory-add --id personal --kind preference`, use `memory-list --id personal` to inspect entries and `memory-remove --id personal --memory <id>` to logically remove one. No automatic capture or context injection. Plaintext, owner-local development storage only; do not enter protected data.

For explicit saved-memory review, use `memory-list --id personal --kind semantic` (optional category filter), or add `--include-expired`. Pipe a literal search term to `memory-search --id personal`; results exclude expired entries. Pipe replacement content to `memory-edit --id personal --kind semantic --memory <id> --revision <observed-revision>`. Add or edit with `--expires-in-days 30` to set expiry; edits otherwise preserve expiry, or explicitly use `--keep-indefinitely`. Expiration hides records from active retrieval, not physical storage. No automatic model use.

Use `memory-export --id personal` to emit an active-memory JSON snapshot. To explicitly restore a nonempty snapshot under the same profile, supply it on stdin to `memory-restore --id personal`. Existing IDs, expired records and invalid snapshots are rejected atomically; no overwrites or automatic retention extensions. Snapshots may contain sensitive content; never publish them. Profile labels are not authenticated identity, and restore is not production backup qualification.

For explicit memory-assisted development chats, use `memory-policy --id personal` to review category consent and `memory-policy-set --id personal --kind preference --context allow` to permit a category. Then pass `--use-memory <id> <revision>` (up to four) to an unsaved account chat. All selections must be active and match their reviewed revisions. `--private` rejects saved conversation and memory context options. These options do not guarantee that the local model service itself retains nothing. No automatic memory retrieval.

Pipe a short search query to `memory-recommend --id personal --limit 4` to review lexical candidates in context-consented categories. Recommendations are not automatically used in a model request; explicitly select reviewed IDs and revisions using the existing memory-aware chat controls. Protect output as sensitive. The internal cache now exposes bounded per-profile/category hit and miss counts and a scoped metrics reset.

The development DiskCache library provides a separate persistent disposable cache with bounded payloads, expiry, scoped invalidation and LRU eviction; it is not yet connected to live inference or retrieval. Use `memory-duplicates --id personal` to inspect normalized same-category duplicate groups without editing or deleting records. Use synthetic data only.

The development CacheRouter offers default-off, explicitly volatile and explicitly persistent routes without fallback. Persistent mode must be enabled when constructing the router; callers must qualify data and revisions. To compare reviewed duplicate memories, use `memory-consolidation-review --id personal --select <id> <revision> --select <id> <revision>`. The command compares content and retention and makes no changes.

The development VectorSimilarity library integrates the admitted dense codec with a real numeric cosine-similarity workload, default-off caching and explicit volatile cache reuse. See [cache and memory](docs/CACHE-MEMORY.md) and [GGML qualification evidence](docs/GGML-QUALIFICATION.md). GGML is not yet admitted as an imported engine.

For development-only text streaming, the account chat command supports `--stream` (optionally `--private`). This requires a compatible local model endpoint; explicit --conversation and optional --resume support completed-turn persistence; saved-memory selection is incompatible with streaming. Private mode remains unsaved. See [streaming boundaries](docs/STREAMING.md). A partial stream is not a successful completion.

- Added profile-scoped model aliases with explicit saved or unsaved selection, declared streaming support and no fallback. See [model catalog](docs/MODELS.md).

Use `history-show --include-models` or `history-export --include-models` with the existing account/conversation arguments to inspect requested model metadata. The latter explicitly selects the version 2 format; default export remains version 1.

- Added owner-local prompt library and portable prompt/selected-turn chat copies; authenticated sharing and project collaboration remain planned. See docs/SHARING-AND-PROMPTS.md.

Prompt Library organization now includes collection labels, tags, favorites and literal local search. Reviewed chat copies can be imported into independent conversations. See [sharing and prompts](docs/SHARING-AND-PROMPTS.md).

- Added private owner-local project workspaces and explicit immutable prompt/chat snapshots; authenticated collaboration remains planned. See [project workspaces](docs/PROJECTS.md).

Projects support revision-checked instructions and explicitly selected context for unsaved complete and streaming chat. See [project context](docs/PROJECTS.md).

Dedicated project conversations now support explicit saved complete and streaming turns, bounded project-only resume, and selected context metadata. See docs/PROJECTS.md.

Find saved project turns with `project-chat-search`, review only selected text with `project-chat-turn-show`, and export explicitly selected turns using `project-chat-share-copy`. Search returns references only. Review the output before sharing; no recipient is contacted. See [project conversation copies](docs/PROJECTS.md#selected-project-conversation-copies).

Configure a project-specific model with `project-model-set`; inspect or clear it with `project-model-show` and `project-model-clear`. See [independent project model preference](docs/PROJECTS.md#independent-project-model-preference).

Fork a reviewed project conversation prefix with `project-chat-fork` and inspect its direct-parent metadata with `project-chat-lineage`. See [project conversation branching](docs/PROJECTS.md#project-conversation-branching).

Regenerate a reviewed project response into an independent branch with `project-chat-regenerate`; explicit send confirmation is required. See [project response regeneration](docs/PROJECTS.md#project-response-regeneration).

Share a selected chat as a browser-readable offline file using `--format html` on either chat-copy command. See [sharing](docs/SHARING-AND-PROMPTS.md#browser-readable-offline-copies) and [agent and integration direction](docs/AGENTS-SETTINGS-AND-INTEGRATIONS.md).

Discover organized account or project settings using `settings-show` and `settings-search`. See [structured settings](docs/SETTINGS.md).

Create independent personal or project AI agent profiles with `agent-create`; see [agent profiles](docs/AGENT-PROFILES.md). Definitions do not execute tasks or grant tools.

Preview supported local documents, import project text sources with optional original-file retention and review edits, inspect retained version history, restore and export selected text versions non-destructively, inspect retrieved excerpts and request an explicit local RAG answer. See [documents and RAG](docs/DOCUMENTS-AND-RAG.md), including the optional local desktop document editor prototype.

Use explicit native web search in unsaved chats or manage independently scoped custom MCP definitions. See [web search and MCP setup](docs/WEB-SEARCH-AND-MCP.md).

Browse the offline [MCP libraries](docs/MCP-LIBRARIES.md) with `python3 -m goreecloud_ai mcp-library`.

Manage scoped MCP definitions with show, update, disable, restore and filtered inventory; see [connection management](docs/MCP-CONNECTION-MANAGEMENT.md).

A development library for tool servers on the same machine is described in [local MCP client](docs/MCP-STDIO-CLIENT.md). Only [Context chats](docs/CONTEXT.md) use it.

In development, a chat can ask GoreeCloud Context for files you approved, show you what it would send, and give them to the local model after you say yes. It is off until you turn it on, and each use is recorded. There is a window for it, `context-window`, and commands. See [using GoreeCloud Context](docs/CONTEXT.md).

Inspect scoped MCP review summaries and individual review status without a manifest, review supplied tool descriptions and compare manifest fingerprints offline; see [tool review](docs/MCP-TOOL-REVIEW.md).

Desktop project conversations support explicit local prompt checkpoints that survive closing and reopening. Draft text is plaintext, development-only, and saved only after confirmation; restoring never transmits it. See [draft checkpoints](docs/PROJECTS.md#explicit-desktop-draft-checkpoints).

Desktop project conversation browsing includes read-only direct parent/branch navigation. See [lineage navigation](docs/PROJECTS.md#direct-conversation-lineage-navigation).

Desktop users can explicitly compare saved original and regenerated responses side by side. See [response comparison](docs/PROJECTS.md#compare-saved-regenerated-responses).

Review saved model and context metadata through the desktop provenance inspector. See [request provenance](docs/PROJECTS.md#saved-request-provenance-inspection).

Desktop composition supports explicit per-request inclusion of saved project instructions with an exact outgoing-message review. See [project instructions](docs/PROJECTS.md#explicit-desktop-project-instructions).

Desktop composition supports explicit saved project source selection and exact outgoing request review. See [project sources](docs/PROJECTS.md#explicit-desktop-project-sources).

Desktop composition supports explicit selection of saved project prompt and conversation copies. See [project items](docs/PROJECTS.md#explicit-desktop-project-items).

The desktop project browser supports reviewed local connection definition management. See [project connections](docs/PROJECTS.md#desktop-project-connection-definitions).

Desktop project browsers render independent project glyphs, colors and descriptions with reviewed editing and reset controls. See [project appearance](docs/PROJECTS.md#desktop-project-appearance).

The project conversation browser has independent system, light and dark display preferences. See [browser theme](docs/PROJECTS.md#independent-desktop-browser-theme).

Project browser themes extend to its composer and application-owned dialogs.

Android is the first client build target, followed by web and Linux. The [native Android offline development preview](docs/ANDROID.md) is a separate application with local project settings and saved drafts, no inference or provider connectivity.

### Local model-assisted reasoning (development)

Use the explicit account-scoped `reason` command for bounded direct, draft/revise or draft/critique/revise workflows. See [reasoning](docs/REASONING.md) for configuration, effort options, response format and limitations. No additional model, provider, tool access or independent verification is implied.
