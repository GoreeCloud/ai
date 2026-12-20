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
