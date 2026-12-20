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

### Android request encoder interoperability

Run `timeout 75s python3 -m tools.qualification.android_request_interop` from the repository root with JDK 17 or newer. It compiles the actual Android request encoder, connects from a host JVM to the real Python gateway on numeric loopback, and verifies the bytes delivered to a synthetic worker. It covers UTF-8, explicit history, no implicit replay, authorization refusal and the request limit. This check does not run the Android UI/SSE parser or model weights; keep the separate emulator and native-model qualifications.

### Android native descriptor preflight

The standalone qualification probe also accepts `--model-fd-stdin` for a single
synthetic prompt. It requires a separately admitted model, provided as an
exclusively handed-off, read-only regular file on descriptor 3 at offset zero.
It checks the file size and GGUF marker before calling the pinned native
loader, without falling back to a path. This check does not admit an artifact
or make a mutable file safe. The existing Linux path modes are unchanged.
This mode is not enabled in the Android application and does not grant new
file or network access.

The Android debug qualification intake can verify a fixed model slot in a
caller-controlled app-private directory. It receives a separately trusted byte
count and SHA-256 pin, requires a regular file with no write bits, does not
follow a final symlink, and returns a read-only descriptor for the same open file
at offset zero. Digest verification runs off the UI thread and is interruptible
between reads. This debug-only entry requires API 30 for explicit atomic close-on-exec
on both open and duplication, and declines on older Android versions before opening the file.
The ordinary app minimum is unchanged. The caller must exclude writers for the full descriptor lifetime;
these checks do not freeze a file or defend against an already-open writer.
The Android framework primitives are documented in [Os](https://developer.android.com/reference/android/system/Os)
and [ParcelFileDescriptor](https://developer.android.com/reference/android/os/ParcelFileDescriptor).

The hosted Android test uses only synthetic bytes and proves that a later path
replacement does not redirect the verified descriptor. No UI, JNI handoff,
system permission, model admission, engine invocation, or device inference is
enabled by this layer.

The disposable hosted run also builds a tiny JNI fixture from repository source
using the runner's preinstalled NDK. Only the instrumentation APK contains its
library. It calls the same native descriptor gate as the standalone probe, reads
a synthetic byte without moving the original offset, and checks that the gate
rejects a descriptor after the caller has advanced it. A successful test is not
evidence of JNI runtime integration in the normal APK, engine admission, or
model execution.

In the combined qualification checkout, the native fixture is confined to the
ordinary app's instrumentation APK; the separate loopback package and its
instrumentation APK do not carry it.
