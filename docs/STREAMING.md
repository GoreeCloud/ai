# Loopback text streaming

Development-only original gateway extension. Account CLI chat accepts --stream for an unsaved request, explicit --private request, or explicitly selected saved conversation. Existing complete-response behavior remains unchanged. Saved-memory selection with streaming is rejected before transport. Private mode rejects history and memory selection. Unsaved streams do not store transcripts or automatically capture memory. The configured provider may retain logs or other state; this is not provider-level no-retention.

The selected profile supplies a previously validated explicit numeric loopback HTTP endpoint, model ID and profile-specific token. POST /v1/chat/completions sets stream=true and requests text/event-stream. No redirect, cloud fallback, retry, tool execution or automatic action. The narrow supported SSE subset is UTF-8 data fields (including multi-line data), comments and blank event separators, one indexed assistant text choice, stop/length finish reason followed by [DONE]. Unsupported event fields, tools, malformed JSON, unexpected roles or choices, incomplete lines, missing finish or completion, and non-200 status are rejected. Usage-only extra events are not supported. Text yielded before normal completion is provisional; failure exits nonzero rather than representing a partial answer as successful.

Limits on the length, time and cost of an answer are for paid models only (founder direction, 2026-12-24). A local model may write and stay silent as long as it needs; a person ends it with Stop or Ctrl+C, which closes the connection at once. What stays bounded: 32 KiB prompt text, 64 KiB per wire line, 1 MiB of answer text (about 250,000 tokens; the wrapping around each word does not count), 8192 lines in a row without text, and 30 seconds for connecting and sending. The generator closes its HTTP connection on normal completion, failure or explicit close. Closing does not guarantee cancellation of provider computation. CLI flushes individual text fragments and escapes nonprintable control characters. Stream output is not a trusted terminal command or privileged instruction. No persisted partial stream state, model service, live native integration or production authentication.

Tests exercise real synthetic loopback HTTP fixtures, incremental output before provider completion, UTF-8, incomplete streams, malformed or unsupported events, wrong status/type, size/event bounds, connection closure and private CLI routing. No live model streaming endpoint was used. Existing history validation now validates all supplied pairs before choosing the bounded contiguous suffix.

## Explicit persistent streaming
With --conversation, read the selected account conversation revision before transport. With --resume, include the bounded recent complete-turn suffix using the existing gateway validation; otherwise send only the new prompt. Buffer raw text fragments in bounded process memory, display escaped text incrementally, and append exactly one complete turn only after successful finish and DONE, using the original revision in the existing transactional compare-and-append. Transport failure, premature termination or concurrent revision change does not append the response. Already displayed text may remain visible even if saving fails; a nonzero exit indicates failure. No automatic retry, conflict merge or retention of partial output. Saved history remains plaintext owner-local development state, not authenticated tenant isolation. Model provider retention and cancellation remain unverified.

Completed saved streams preserve the requested model and selected alias in the same revision-checked transaction. Registered alternate models may be selected for saved and resumed requests. Private mode remains unsaved. Failed or stale streams do not record a turn or provenance.

## Opt-in account-scoped streaming deadlines

For private or personal conversation streaming, specify
`--stream --stream-deadline-seconds N` with an integer from 1 to 300.
The deadline starts when the bounded stream iterator is created, not at
process startup or stdin reading. Explicit personal history replay uses
the existing bounded suffix selection; without --resume no saved turns
are transmitted. The account and selected model alias are rechecked before
streaming, before displaying each fragment and after normal exhaustion.
These snapshot checks do not establish atomic revocation or interrupt a
blocked request. The original conversation revision still governs append.

Only normal stream completion with a valid finish reason and DONE can
reach the existing save path. Timeout or incomplete stream rejects the
turn; previously printed text is provisional. KeyboardInterrupt during
bounded iteration closes the iterator and returns 130 without saving.
Private requests remain unsaved. The deadline does not bound a subsequent
database commit. The new option rejects nonstreaming requests before transmission.
Existing unbounded callers are unchanged. No automatic
provider cancellation or live-model qualification is implied.


### Explicit project context and conversation streaming

The deadline option also supports the existing explicitly reviewed
project-context and project-conversation selection. Project instructions,
items and sources remain opt-in; the existing bounded history replay,
model preferences, and provenance rules remain in force. No automatic
source retrieval or personal-history mixing is introduced. Before the
stream, each fragment display, and completion acceptance, recheck the
reviewed project revision and model preference, plus the conversation
revision for a selected project conversation. An observed change rejects
the result. The existing transactional append independently checks
project/chat revisions, selected source digests and project model.
Snapshot checks do not establish atomic revocation, a deadline on database
operations, or provider-side cancellation. No new persistence schema is
introduced. Unsaved project-context streams do not append a turn.
