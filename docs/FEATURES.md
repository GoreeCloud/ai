# Features

Status: development; product intent is active, feature implementation is incremental. No production deployment.

## Initial implemented scope
- A server that a person hosts for their own apps, with one removable access token for each app, a connection test, the list of models, and whole or streamed answers from the local model. Encrypted for other devices, with no logs of questions and no fallback. Development only, tested with a stand-in model. See [the server](SERVER.md).
- Personal chats can use files approved in GoreeCloud Context, after permission for each question, with an off switch and a record of use. A desktop window shows all the text before it is sent; the command line does the same steps. Development only. See [using GoreeCloud Context](CONTEXT.md).
- Explicit account-scoped CLI reasoning with Low, Medium and High effort (one to three local model requests), bounded prompts and responses, profile rechecks and complete-result JSON only. No history, tools, automatic persistence or cloud fallback; synthetic provider qualification only. See [reasoning](REASONING.md).
- Local-only single-turn CLI, typed internal chat gateway, explicit model ID and authenticated numeric loopback transport; bounded input/output, errors and no cloud fallback.
- Dense-vector text/binary codec imported from pgvector-python, used behind validated embedding serialization. This is not a vector database.
- Synthetic tests for transport, input limits, endpoint rejection and codec behavior; upstream vector tests retained.

- Owner-local named account registry with distinct model and endpoint settings, explicit account selection, per-account token lookup and private configuration files. Authenticated sessions and production tenant separation are planned.
- Opt-in local conversation creation, listing, viewing and saving successful turns, with explicit account-scoped queries and revision checks. Explicit resume replays a bounded recent suffix of that conversation to the configured loopback model. No encryption or real multiuser storage qualification yet.

- Conversation Continuum development slice: atomic same-profile forking at a complete-turn boundary with parent lineage, independent continuation and explicit bounded complete JSON export. No import/restore or authenticated sharing yet.

- Bounded in-process derived-data cache primitive and explicit saved-memory registry (five categories), account-scoped CLI management. No live cache callers or automatic memory injection. See docs/CACHE-MEMORY.md.

- Explicit memory review: category filtering, literal case-insensitive search, revision-checked edits, optional expiration and additive metadata migration. Expired entries excluded from normal retrieval; explicit review and logical removal remain available.

- Memory portability: explicit bounded same-profile active-memory JSON export and atomic validated restore without overwrite; cache per-category occupancy and targeted revision/category invalidation.

- Explicit per-profile model-context consent (default deny), selected reviewed memory references in unsaved requests and application-local private mode with incompatible context options rejected. Synthetic transport only.

- Reviewable, consent-filtered lexical memory recommendations and bounded per-profile/category cache hit/miss counters. No automatic context selection, semantic ranking or live cache integration.

- Opt-in persistent derived-data cache library with restart persistence, expiry, bounded eviction, scoped invalidation and separate storage; explicit normalized duplicate-memory review without mutation.

- Explicit default-off cache routing across configured volatile/persistent libraries, no cross-tier fallback; read-only revision-checked duplicate consolidation review with retention comparison.

- Validated numeric cosine similarity with explicitly opted-in volatile cache reuse; synthetic workload verified. GGML CPU candidate build and tensor smoke verified separately; no model inference yet.

## Planned product modules
| Module | Acceptance |
|---|---|
| AI Chat | Streaming, history, edit/branch/regenerate, model switching, multimodal and accessible UI |
| AI Projects | Isolated instructions, files, conversations and context |
| AI Memory | Inspectable, editable, erasable, exportable memory with retention rules |
| AI Research | Source-grounded web research, citations, uncertainty and evidence |
| AI Knowledge | Docling ingestion, embeddings, pgvector retrieval, document citations |
| AI Artifacts | Interactive documents, spreadsheets, presentations, diagrams and previews |
| AI Studio | Image/audio workflows with scoped licensed models |
| AI Voice | Local speech recognition, speech synthesis and real-time conversations |
| AI Agents | Scoped approved action contracts, isolation, audit and failure handling |
| AI Automation | Scheduled workflows, notifications, cancellation and opt-in |
| AI Developer | Code analysis, review and isolated safe execution |
| AI Connect | MIPS, qualified service adapters, scoped MCP |
| AI Models | Local/authorized cloud registry, routing, evaluation, resource management |
| AI Administration | Account isolation, consent, usage, retention, auditing and export |

## Signature capabilities
Intelligence Router (policy, capability, cost and hardware); Intelligence Council (attributed independent comparisons); Living Knowledge (source-linked private relationships); Privacy Firewall (deny external egress absent explicit consent); Action Ledger (reviewed actions and evidence); Conversation Continuum (branch, compare, context portability); Family Intelligence (isolated and explicitly shared workspaces); Offline Continuity (local operation and authorized sync). These are not shipped features; the gateway's loopback restriction is a first privacy-control slice, not the completed firewall.

Modes: Auto, Instant, Reason, Deep Research, Council, Agent, Private; each must describe actual model/tool capabilities and reject unavailable operations. No feature placeholders presented as working.

- Implemented original text-only streaming gateway and unsaved CLI mode, tested with synthetic loopback providers; live engine integration remains outstanding.

- Streaming can explicitly save a completed turn and resume recent conversation context; private and failed requests do not append history.

- Added profile model catalog and explicit alternative model selection; provider discovery, verified capabilities and automated routing remain outstanding.

- Saved turns record requested model ID and alias, supporting explicit model switching with branching and optional version 2 export. Actual provider identity remains unverified.

- Prompt library CRUD and portable prompt copies; revision-checked selected-turn chat snapshot. See docs/SHARING-AND-PROMPTS.md.

- Prompt collections, tags, favorites and filtered local search; validated independent chat-copy import. No live access grants.

- Private profile project workspaces with explicitly selected prompt and chat copies; no membership or live sharing.

- Project instruction management and explicit project snapshot context in unsaved complete-response and streaming chat.

- Separate owner-local project conversations, project-only bounded replay, and transactional model/context metadata.

## Unified intelligence replacement plan

Planned: composable intelligence modes, reasoning effort, native autonomous coding harness, deep research, durable agents, computer use, InteractiveUI, editable artifacts, multimodal creation, voice and model management. See the [unified intelligence platform and replacement plan](UNIFIED-INTELLIGENCE-PLATFORM.md) for detailed feature and acceptance scope. Existing implemented-feature evidence remains distinct; no feature admission is claimed by this plan.
