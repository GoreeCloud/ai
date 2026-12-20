# Local model qualification

Internal document revision: rev.1. Last edited: 2026-12-18T06:57:37+00:00. External edition: not assigned.

Development-only operator-run check of the existing numeric-loopback gateway. This is not a model installer, download manager, service, authentication audit or deployment.

## Candidate admission

Prioritize an approved Qwen model for the next CPU smoke trial. Official Qwen2.5-0.5B-Instruct-GGUF Q4_K_M candidate, publisher-declared Apache-2.0, approximately 491 MB, pinned repository revision 12145bd1d629190a4d44254073650877954d02c9; published file SHA256 74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db. [Model card](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF), [pinned artifact metadata](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/blob/12145bd1d629190a4d44254073650877954d02c9/qwen2.5-0.5b-instruct-q4_k_m.gguf). This is an ordinary instruction model, not a verified abliterated variant. Candidate metadata only: verify bytes, rights, provenance and engine compatibility before isolated execution. Not a quality recommendation or default model.

Preserve [prior native qualification](GGML-QUALIFICATION.md) and [source admission boundary](NATIVE-IMPORT-BOUNDARY.md). Earlier generation with a separate smoke model is not proof of a qualified approved-family model API. Resolve relevant engine advisory applicability, dependency and notice review before admitting a runtime. Prefer a reviewed, constrained CPU candidate; no public listeners, tools, remote downloads at inference time, privileged execution, shared secrets or production data. Qualified GoreeCloud Containers first where applicable; assess available alternatives under host policy. Do not install or start a service with this probe.

## Run

After separately admitting and starting a test runtime with a configured bearer token on numeric loopback, run from the checkout with the operator-supplied GCAI_LOCAL_TOKEN already set through approved secret handling:

```sh
timeout 120s python3 -m goreecloud_ai.qualification --endpoint http://127.0.0.1:8080 --model MODEL_ID --confirm-local
```

The probe uses one fixed harmless synthetic arithmetic prompt, first nonstreaming then streaming. It reports response byte counts, elapsed milliseconds, first text arrival, chunk count and strict answer checks without emitting raw model output, prompt, token, endpoint or model identifier. Exit 0 means both complete requests returned the expected digit; 2 means completed requests but answer mismatch; 1 means request failure. External timeout is required for an overall bound; gateway socket timeout is inactivity-based. No retries, fallback, history, memory, external calls by the client, state files or new dependency. Configure provider-side resource and output caps separately. Client loopback and token use do not attest service identity, engine provenance, actual weights, provider egress, cancellation or retention. A synthetic HTTP fixture can pass; label fixture results as transport evidence, not real AI inference. Record exact source, runtime/model digests, hardware, isolation and observed output quality in the private engineering evidence separately. Actual generation, repeated cold/warm measurements, provider cancellation, authorization negative tests, privacy and production qualification remain outstanding.

## Fixed multi-task evaluation

The separate development evaluator runs six fixed synthetic exact-answer cases
in a versioned order: arithmetic, deductive logic, ordering, instruction
following, correction, and uncertainty. No operator prompt, saved context,
model-selected tool, history, or external destination is accepted. It sends at
most six direct completion requests through the existing authenticated
numeric-loopback gateway. It stops on the first request or encoding failure;
a completed mismatch is scored rather than retried.

After independently admitting and starting a suitable test runtime and
configuring its existing protected GCAI_LOCAL_TOKEN environment variable:

    timeout 240s python3 -m goreecloud_ai.evaluation --endpoint http://127.0.0.1:8080 --model MODEL_ID --confirm-local

The evaluator does not start or install a runtime. The external timeout
bounds the CLI process, not provider-side work; the gateway socket timeout
is not an end-to-end deadline. Do not use production or private data.
All six direct prompts fit the existing 512-byte native qualification text
ceiling, but token fit, actual generation, runtime resources and admission
must be verified separately. A fixed-prompt-only endpoint is insufficient;
use a separately approved compatible bounded test session.

Suite: local-exact-answer-v1. SHA-256 of compact ASCII JSON encoding of the
ordered [id, prompt, expected] triples:
2f00a64f5ba87f7479302171cd6e1c0aad1d58d9c453a2ccdabda54ff014a986.
The regression test pins this digest; change suite identity for a corpus
change. Only exact text after trimming surrounding whitespace counts.
Report JSON contains case IDs, completion status, elapsed milliseconds,
response byte counts, totals, suite identity and digest. Raw replies,
prompts, model identifier, endpoint, token and exception details are not
included. A completed run returns 0 for all exact matches or 2 for any
mismatch; request failure returns 1 and is explicitly incomplete.
Configuration failure has a minimal failure report.

The internal evaluate(complete) adapter supports later comparison of the
same corpus across separately reviewed reasoning workflows. This CLI only
runs direct completion; it does not depend on pending reasoning changes.
One short fixed public suite is a regression signal, not broad reasoning
ability, independent validation, a statistically representative benchmark,
a model ranking or a production admission. For an actual comparison record
model and runtime hashes, exact source revision, hardware, settings,
isolation, repeat count and provider limits separately; compare identical
cases and conditions and distinguish failures from wrong answers. Synthetic
provider tests do not establish actual intelligence quality.
