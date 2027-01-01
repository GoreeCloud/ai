# Android OpenRouter streaming transport — development qualification

Status: source candidate, not enabled in the installed application. The
ordinary Android manifest remains offline and synthetic-only. This slice
does not admit real keys, disclose any user data, contact OpenRouter, execute
tools, or provide an end-to-end connected conversation.

## Request contract

The caller must display the exact destination, model, provider, prompt and
output limit and receive explicit external-transfer approval. A future
qualified caller must bind its one-time credential lease to the active
authenticated account/workspace and enforce consent, cost policy, expiry,
revocation and scope changes. The boolean argument in this source is a
caller contract, not authenticated authorization or durable consent.

The request builder accepts one bounded text prompt (16 KiB UTF-8) with an
explicit model and provider and a maximum 4096 output tokens. No automatic
router, model list, plugin, implicit history, project instruction, memory,
source, tool schema or attachment is included. The provider is restricted to
one explicit slug; fallback is disabled and data collection denied, ZDR and
required parameter support requested. These are request preferences, not an
independent guarantee of provider retention, price, or upstream compliance.
A token cap is not a monetary budget.

The single-use transport uses the fixed
`https://openrouter.ai/api/v1/chat/completions` endpoint, platform TLS,
no application-level redirect/retry or custom host, fixed request length,
bounded connect/read inactivity timeouts and a scheduled 180-second disconnect
request. Platform DNS/TLS/OS blocking and server-side work may outlive the
requested stop. No error body is exposed. The authorization header necessarily
uses a managed String; the supplied disposable char array is cleared, but
this is not a memory-erasure guarantee. The caller must not log or persist
headers and must qualify custody and credential invalidation separately.

## Response and tests

Reuse the existing LocalSseReader framing, event limit and LocalTurnSession
lifecycle; keep the local qualification decoder and its limits unchanged.
The separate OpenRouter decoder accepts a single text-only choice for the
exact selected model, bounded metadata, one optional accounting frame and an
explicit stop plus delimited DONE.

OpenRouter's accounting frame deliberately differs from OpenAI's: it carries
one content-free choice that repeats the terminal finish reason, not an empty
choices array. Both forms are accepted once, only after a terminal reason, and
only with a usage object, no text and the same reason. Finish reason `length`
means the approved output limit was reached: the partial text stays visible,
is reported as incomplete, and is never added to history. Reasoning fields are
discarded without being shown, stored or resent. Null refusal, tool-call and
audio fields are ordinary schema values; actual values fail closed, as do
unknown fields, errors, duplicate fields and model mismatch.

Each streamed token repeats metadata, so this adapter permits 64 Ki characters
per line and 4 Mi characters per stream. Retained reply text keeps the existing
262,144-character limit in LocalTurnController. It is deliberately narrower than the full provider
protocol; a real provider compatibility matrix remains required. Partial text
is not automatically saved or represented as a completed turn.

Unit fixtures inject an in-memory HTTPS connection and never open a socket.
They exercise exact request, consent, input limits, bearer/header validation,
no retry or error read, cancellation before open and changed-prompt refusal.
A hosted Android instrumentation fixture exercises the real Android JSON
decoder using synthetic SSE, including denial and incomplete cases. Preserve
the existing offline manifest, package, signing, persistence and QA gates.
No device installation or production release is implied.

## Source references and remaining admission gates

- https://openrouter.ai/docs/quickstart
- https://openrouter.ai/docs/guides/routing/provider-selection
- https://openrouter.ai/docs/api/reference/streaming
- https://openrouter.ai/docs/api/api-reference/chat/create-a-chat-completion.md
- https://learn.openrouter.ai/courses/first-request/stream-it

Before connecting the UI, qualify authenticated Identity scope, real-key
custody, explicit consent, model/provider catalog and cost controls,
Wardveil security and GoreeShield privacy, Mesh orchestration, Open Sync
non-secret state and GC UI visual/accessibility acceptance. Validate
positive/negative real provider compatibility with an explicitly authorized
bounded synthetic request. No silent fallback, tool grant, real data, or
production deployment.
