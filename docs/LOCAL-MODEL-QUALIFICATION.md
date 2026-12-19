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

## Android transport qualification (disposable emulator only)

The normal Android preview still has no Internet permission. The separate `-PgcLocalQualification=true` Gradle opt-in creates `com.goreecloud.ai.preview.qualification` and its instrumentation APK, with no launcher, no backup and no release path. Its network policy permits cleartext only for numeric IPv4 loopback; the existing qualification client binds requests to that endpoint and does not follow redirects. This is not a general egress sandbox. Do not publish the qualification APK or install it on a user device.

Hosted Android checks build the opt-in package separately and run a fixed, synthetic HTTP event stream on the fresh emulator. The test checks the scoped Android network policy, bearer header, bounded prompt, parsed stream completion and absence of databases. It does not run weights or prove real inference, provider cancellation or a provider’s retention behavior. A later live test needs a separately admitted model/runtime and a dedicated disposable runner route.
