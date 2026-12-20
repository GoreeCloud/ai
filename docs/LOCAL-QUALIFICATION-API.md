# Ephemeral local model qualification API

Development evidence only. The Python qualification endpoint starts a single-request-at-a-time numeric IPv4 loopback HTTP server on an OS-assigned port, creates a random per-session bearer token, and closes it after the operator-run qualification. By default it accepts only the exact synthetic arithmetic prompt, fixed qualification model ID and existing gateway request shapes. An explicit operator-selected single-prompt session is also available; the client must match that one prompt exactly. Rejects wrong credentials and input before worker execution. No public listener, production server, arbitrary prompts, project data, storage, external fallback or application account access. Do not reuse as a production server. This is a deliberate narrow qualification boundary, not an authenticated multiuser inference API.

The native worker is an original derivative of our own fixed-prompt harness, emits only model token bytes to stdout, flushes each piece, and succeeds only on EOG. The optional operator-selected mode reads at most 512 UTF-8 bytes from stdin, not command arguments. It tokenizes the user text separately with special-token parsing disabled, caps combined prompt tokens at 128 and output at 64 tokens; the default fixed probe remains unchanged. Only an EOG-terminated generation counts as complete. The Python adapter consumes bounded UTF-8 chunks from an operator-supplied process, forwards actual chunks in SSE and emits finish/DONE only after successful completion. Nonstreaming output is withheld until successful completion. Worker wall time 20 seconds and output 4096 bytes; local socket inactivity timeout two seconds. No response or credential logs. Operator must supply a verified sandboxed worker process, not unreviewed commands; no shell or request-controlled arguments. Termination of the direct worker is not general descendant cancellation proof. This server is deliberately ephemeral and not hardened for arbitrary clients or concurrent hostile access.

See existing model and native candidate records for exact admission and isolation restrictions. Compile tools/qualification/llama_api_probe.cpp against the reviewed CPU-only libraries and run in network-unshared sandbox with fixed verified model at /model.gguf, read-only runtime, no private files or credentials, bounded memory and runtime. Call qualify_worker with the operator-owned sandbox argument vector from the private qualification environment. No package install or model distribution. A fixture process may pass, so record actual native executable/model digests and observed host results separately. The current proof is not general-purpose inference, Android connectivity, authorization integration, disconnect cancellation or service release.

Use prompt_endpoint(command, prompt) only inside an authorized bounded qualification session. Supply a sandboxed native command with the fixed --prompt-stdin option. The same reviewed prompt is supplied through the gateway and to worker stdin. No client-selected model or other prompt, prior turns, tools, attachments or persistent listener are accepted. The direct-worker close test verifies reaping the direct process, not cancellation of all descendants or provider work. Treat model output as untrusted text. No production admission follows from this test.

An operator may supply a session-local threading.Event as cancel_event to prompt_endpoint. A set event prevents new requests, interrupts worker output waits (50 ms polling), and rejects incomplete generations without an SSE completion marker. It is sticky for the entire temporary session; a new authorized session is required for recovery. This is not a remote cancellation endpoint or a guarantee of cancellation after a response has already completed. The direct child is terminated and reaped; descendant and disconnection behavior still require separate qualification. No production admission follows from this control.

## Bounded interactive development session

An operator may explicitly create a local_chat_session with an already verified sandboxed native command, request_limit (1–32) and admission_seconds (1–300). It permits different client-selected single user prompts within the existing 512 UTF-8 byte / 128 combined token / 64 output token limits. Only the fixed configured model ID is accepted. Each request starts a fresh isolated worker; no retained context, history, tools or implicit fallback. The serial listener rejects expired sessions (410), spent budgets (429), sticky cancellation (409), duplicate JSON keys and unsupported payloads. Invalid or unauthorized requests do not consume the generation budget; any admitted request consumes one slot even on failure. The admission window prevents new requests, not completion of already admitted bounded work. Closing the context cancels the session and closes the listener. The same credential is scoped to this ephemeral session; no external account identity, TLS, remote client, installed daemon, general concurrency, or production security claim. Operator must bound overall test lifetime and use a qualified read-only no-network worker. No private prompts until separately admitted. This is a developer interface, not a released assistant.

### Explicit multi-turn development context

History is off by default. An operator may enable allow_history=True with the reviewed native worker's --history-stdin mode. The client supplies an alternating user/assistant sequence ending in a user message, at most two complete preceding turns plus current prompt, 512 UTF-8 bytes per message and 1024 total, framed with bounded lengths and implicit roles. Native worker validates framing and separately tokenizes each content segment without special-token parsing; the existing 128 combined prompt token/64 generated token limit remains. Oversize or malformed context fails closed, never silently truncated by this endpoint. The caller must submit only its own completed, explicitly selected history; server retains none and starts a fresh worker per request. This does not prove account isolation or authenticated multiuser service. No automatic replay or storage. Existing single-prompt mode unchanged.

## Opt-in absolute local completion transport deadline

The development Python gateway offers a separate direct-completion method:

    gateway.chat_with_deadline(model_id, prompt, seconds=2.5)

The caller must use its already configured, authenticated numeric-loopback
gateway. A finite positive number of seconds, at most 300, sets one monotonic
deadline across payload construction, connect, request write, HTTP headers,
body read and final result acceptance. Every raw socket I/O receives the
smaller of the remaining budget and the existing 30-second inactivity
timeout. The standard HTTP parser, original request and response byte
ceilings, authentication and no-redirect/no-fallback behavior remain in use.
Incomplete declared bodies fail closed. No partial answer or retry is returned.
Response and connection resources are closed on exit.

The opt-in API applies only to nonstreaming direct completion without history.
Existing chat, history and SSE methods keep their current semantics. No
existing CLI or reasoning caller is silently switched to this API. The
deadline is an I/O budget with final acceptance checks, not a real-time
scheduler or a guarantee that CPU parsing returns at the exact deadline.
Client disconnection is not proof of provider-side cancellation. No native
runtime cap, permission, token limit or inference admission is changed.
Future integration must explicitly propagate one shared remaining workflow
budget across reasoning stages and qualify cancellation against a real
approved runtime. Synthetic slow-header/body tests demonstrate client
transport behavior, not model performance.

## Opt-in absolute streaming transport deadline

The development Python gateway provides
`gateway.stream_chat_with_deadline(model_id, prompt, seconds=2.5)`
for authenticated numeric-loopback direct SSE completion. The finite
positive budget (maximum 300 seconds) starts at iterator creation and
covers payload validation, connection, request transmission, response
headers, stream reads, parsing and completion acceptance. Each raw socket
operation uses the smaller of the remaining budget and the existing
30-second inactivity ceiling. Paused consumer time counts toward the
budget; expiry is checked on iteration/resumption, including buffered data.
An abandoned iterator must be explicitly closed by its owner.

Normal exhaustion still requires an accepted finish reason and explicit
DONE marker within the deadline. Previously yielded text is provisional
and must not be persisted as a successful answer if the iterator raises
or is closed early. Existing text-only parsing and request/response/line/event
ceilings, authentication and no-fallback rules are unchanged. Response and
connection resources are explicitly closed on exhaustion, error or consumer
close, also for the existing streaming API.

This API is opt-in and does not change existing CLI callers, history,
native limits, provider admission or application persistence. A paused
iterator is not interrupted by a background watchdog. Client-side timeout
or closure does not demonstrate provider computation termination. Active
in-flight cancellation and actual runtime qualification remain separate.
