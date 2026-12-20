# Bounded local reasoning (development)

The account-scoped CLI exposes an explicit, unsaved reasoning workflow using
the selected profile's existing numeric-loopback endpoint, configured default
model, and account-specific token. No separate inference engine, credential
fallback, tool grant, external provider, or model download is introduced.

    printf '%s' 'Compare two approaches and identify assumptions.' | python3 -m goreecloud_ai accounts --state-dir "$HOME/.gcai-accounts" reason --id personal --effort high

The profile and its endpoint must already be explicitly configured. Supply the
profile's existing protected environment token as documented in ACCOUNTS.md.
The command does not create or modify a profile.

| Effort | Model requests | Workflow |
|---|---:|---|
| low | 1 | Direct answer |
| medium | 2 | Provisional draft, revision |
| high | 3 | Provisional draft, critique, revision |

The command writes one ASCII-safe JSON object only upon successful completion:
effort, passes_completed, requested_model, answer, and verification
(model-assisted-only). The requested model is not proof of actual model
weights or provider identity. Intermediate responses are transient and are
not printed or retained by the client; the provider may have its own logs.
Model-generated text is data, not authorization or executable instructions.
The workflow has no tool or file execution, web access, saved-memory selection,
history replay, project-context selection or persistence. Profile equality is
rechecked before and after each request. This is local profile scoping, not
authenticated multiuser isolation or live token revocation.

Question input is bounded to 12 KiB UTF-8, each intermediate response to 8 KiB,
the final response to 32 KiB, and each composed prompt to the existing 32 KiB
gateway ceiling. JSON framing can increase the size; oversized stages fail
rather than silently truncating reference content. The existing bounded
gateway response and socket timeout apply; the timeout is not a strict
end-to-end deadline. Errors, invalid data, profile changes and oversize
responses stop the workflow without retries, partial answer output or fallback.
Operator interruption can stop the CLI but is not verified provider-side
cancellation.

The first implementation only supports Low, Medium and High. Instant, Extra
High, Maximum, native model-specific reasoning controls, streaming reasoning,
model selection beyond the profile default, total execution deadlines,
provider-side cancellation, native client integration and real-model quality
evaluation remain future work. A critique from the same model is not an
independent fact check, nor evidence that higher effort improves accuracy.
The test fixture verifies orchestration and real local HTTP transport with
synthetic responses; it does not measure reasoning ability.

## Caller-declared context budgets

An operator may narrow the existing limits with `--prompt-budget-bytes`,
`--intermediate-budget-bytes`, and `--final-budget-bytes`. Each accepts a
positive integer up to its original ceiling (32768, 8192, and 32768,
respectively). Omit the flags to retain the original limits.

Example for a separately qualified endpoint with a 512-byte prompt limit:

    printf '%s' 'What is 7 + 5?' | python3 -m goreecloud_ai accounts --state-dir "$HOME/.gcai-accounts" reason --id personal --effort high --prompt-budget-bytes 512

Before any inference, the client checks every planned stage using the shortest
possible nonempty reference placeholders. This rejects workflows that cannot
fit even their minimum text framing. Before each actual request it measures
the entire composed prompt, including JSON escaping and UTF-8 encoding.
If a real intermediate response makes a later stage too large, the client
stops without truncating text, changing effort, sending the oversized stage,
or returning a partial result. Intermediate/final response budgets constrain
accepted response text after receipt, not provider generation or HTTP body
size. The original gateway transport bounds still apply.

These are caller-declared byte ceilings, not automatic capability discovery,
token counts, provider output controls, or an end-to-end timeout. The 512-byte
example does not establish the native qualification API's 128-token limit,
model compatibility, or permission to start a qualification session.


## Cooperative execution controller

Optionally specify `--acceptance-deadline-seconds N` (integer 1–300) to
reject results at or beyond the shared monotonic acceptance deadline,
starting before stage preflight. Each workflow has a fixed request-step
budget equal to its selected effort. The internal caller can supply a
cancellation event; no external cancellation service is introduced. Before
and after each synchronous completion and at final acceptance, the controller
checks its boundary. A late or cancelled result is discarded and further
steps stop; no partial answer, retry or fallback. A scope check is still
required before and after inference. The controller is single-owner and
does not launch threads or execute model-selected operations.

`--execution-receipt` adds a successful result's execution_receipt object
with schema, status, request limit, attempted and accepted step counts,
configured acceptance seconds, elapsed milliseconds and deadline semantics.
The existing output format is unchanged without this flag. No prompts,
provider identity, endpoint, token or intermediate output are recorded
in the receipt. Errors still produce no result JSON. The CLI handles
KeyboardInterrupt during reasoning with a sanitized error and exit 130.

**This is cooperative acceptance, not a hard wall-clock timeout.**
A synchronous provider call can remain blocked past the deadline until the
existing transport returns or fails. Cancellation is observed only at
checkpoints; it does not guarantee that provider generation stops. The
deadline covers the reasoning call, not stdin reading or process startup.
The current socket inactivity timeout is unchanged. A hard transport
deadline, disconnect handling and provider-side cancellation need separate
implementation and qualification.


## Opt-in shared transport deadline

Combine --acceptance-deadline-seconds N with --shared-transport-deadline
to propagate the controller's single absolute monotonic deadline through
all nonstreaming model calls. The original deadline starts before stage
preflight and is never reset when another stage begins. The gateway
validates the same absolute deadline and recomputes remaining time at
each raw socket operation. Scope checks and request/byte limits remain.
A transport expiration is terminal and classified as deadline-exceeded.
No partial answer, fallback or retry is accepted. Missing acceptance
budget or unsupported gateway fails before inference.

With --execution-receipt the successful receipt identifies
deadline_semantics as shared-transport. Without the new flag, the
cooperative-checkpoint behavior and receipt format remain unchanged.
This does not bound stdin reading or process startup, guarantee
real-time CPU scheduling, interrupt a cancellation event during blocked
I/O, establish streaming deadline behavior, or prove provider termination.
Only a trusted same-process monotonic timestamp may be passed to
ModelGateway.chat_until; never interpret it as a Unix timestamp.
