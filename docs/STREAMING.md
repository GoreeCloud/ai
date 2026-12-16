# Loopback text streaming

Development-only original gateway extension. Account CLI chat accepts --stream for an unsaved request, explicit --private request, or explicitly selected saved conversation. Existing complete-response behavior remains unchanged. Saved-memory selection with streaming is rejected before transport. Private mode rejects history and memory selection. Unsaved streams do not store transcripts or automatically capture memory. The configured provider may retain logs or other state; this is not provider-level no-retention.

The selected profile supplies a previously validated explicit numeric loopback HTTP endpoint, model ID and profile-specific token. POST /v1/chat/completions sets stream=true and requests text/event-stream. No redirect, cloud fallback, retry, tool execution or automatic action. The narrow supported SSE subset is UTF-8 data fields (including multi-line data), comments and blank event separators, one indexed assistant text choice, stop/length finish reason followed by [DONE]. Unsupported event fields, tools, malformed JSON, unexpected roles or choices, incomplete lines, missing finish or completion, and non-200 status are rejected. Usage-only extra events are not supported. Text yielded before normal completion is provisional; failure exits nonzero rather than representing a partial answer as successful.

Bounds: 32 KiB prompt text, 64 KiB per wire line, 1 MiB aggregate wire response, 8192 data events, 30-second socket inactivity timeout. Not a hard overall request deadline. The generator closes its HTTP connection on normal completion, failure or explicit close. Closing does not guarantee cancellation of provider computation. CLI flushes individual text fragments and escapes nonprintable control characters. Stream output is not a trusted terminal command or privileged instruction. No persisted partial stream state, model service, live native integration or production authentication.

Tests exercise real synthetic loopback HTTP fixtures, incremental output before provider completion, UTF-8, incomplete streams, malformed or unsupported events, wrong status/type, size/event bounds, connection closure and private CLI routing. Those automated fixtures do not use a live model. Existing history validation now validates all supplied pairs before choosing the bounded contiguous suffix.

## Explicit persistent streaming
With --conversation, read the selected account conversation revision before transport. With --resume, include the bounded recent complete-turn suffix using the existing gateway validation; otherwise send only the new prompt. Buffer raw text fragments in bounded process memory, display escaped text incrementally, and append exactly one complete turn only after successful finish and DONE, using the original revision in the existing transactional compare-and-append. Transport failure, premature termination or concurrent revision change does not append the response. Already displayed text may remain visible even if saving fails; a nonzero exit indicates failure. No automatic retry, conflict merge or retention of partial output. Saved history remains plaintext owner-local development state, not authenticated tenant isolation. Model provider retention and cancellation remain unverified.

Completed saved streams preserve the requested model and selected alias in the same revision-checked transaction. Registered alternate models may be selected for saved and resumed requests. Private mode remains unsaved. Failed or stale streams do not record a turn or provenance.

## Live local-model smoke test

On 2026-12-16 UTC, two runs from GoreeCloud AI commit
`110c9ed3b73e62ccf5b85256e4513b002f1dfebd` exercised the public account CLI
on Debian 13 x86_64 with Python 3.12.16. The model server was a temporary,
CPU-only [llama.cpp b12977](https://github.com/ggml-org/llama.cpp/releases/tag/b12977)
(commit `1579b0254`) instance on IPv4 loopback. The model was
[SmolLM2-135M-Instruct Q4_K_M](https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF/tree/09816acd5d99df7be770d85ea30822623dab342c).
Both downloads were verified against these SHA-256 values before use:

| File | SHA-256 |
| --- | --- |
| `llama-b12977-bin-ubuntu-x64.tar.gz` | `59087e9af2e630a53bc41949c297b69a34d8c2b5aa6b60e1aa1fe11804d0a76b` |
| `SmolLM2-135M-Instruct-Q4_K_M.gguf` | `2e8040ceae7815abe0dcb3540b9995eaa1fa0d2ca9e797d0a635ae4433c68c2d` |

To repeat, use a disposable private directory, synthetic prompts, and a
separate numeric loopback port. Create an ephemeral bearer key in a private
file (mode 0600); pass its path, not the key, to the server:

```sh
llama-server --host 127.0.0.1 --port "$PORT" --no-webui \
  --api-key-file "$KEY_FILE" -m "$MODEL_FILE" --alias smollm2-smoke \
  -c 512 -n 48 -ngl 0 -np 1 -t 2
```

Wait for loopback `/health` to return HTTP 200. In a second shell, from the
repository root, use a new state directory inside the private directory.
Provide the same temporary key via `GCAI_ACCOUNT_TOKEN_SMOKE` without
printing it or putting it in the shell history.

```sh
acct() { python3 -m goreecloud_ai accounts --state-dir "$STATE_DIR" "$@"; }
acct create --id smoke --name 'Synthetic smoke' \
  --endpoint "http://127.0.0.1:$PORT" --model smollm2-smoke
CID=$(acct history-create --id smoke)
acct history-show --id smoke --conversation "$CID" --include-models
printf '%s' 'What is two plus two?' | acct chat --id smoke
printf '%s' 'Name a fruit.' | acct chat --id smoke --stream --private
acct history-list --id smoke
acct history-show --id smoke --conversation "$CID" --include-models
printf '%s' 'Name a planet.' | acct chat --id smoke --stream --conversation "$CID"
acct history-show --id smoke --conversation "$CID" --include-models
```

Observed acceptance: non-streamed and private-streamed requests produced
nonempty model text while the only conversation stayed at revision 0 with
no turns. The opted-in stream advanced it to revision 1 and persisted one
complete turn with model ID `smollm2-smoke` and local alias `default`. With an intentionally
wrong disposable key, saved attempts returned HTTP 401 with no completion
output, and both empty and already populated history stayed unchanged.
Stop the test server and remove the disposable key and state after testing.

This is one backend and model on one development host. It does not qualify
provider retention, cancellation, model quality, other runtimes, or
production deployment. The engine and model remain external to this repo.
