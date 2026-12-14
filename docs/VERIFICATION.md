# Development verification

2026-12-14: Python 3.12.3 on Linux; pytest 7.4.4, optional NumPy 1.26.4. Command: PYTHONPATH=engines/pgvector_python:. python3 -m pytest -q. Initial outcome: 59 passed. Upstream source digest check passed. Original CLI help executed. Initial git diff --cached --check flagged extra blank lines at EOF in original files; cause: shell writer appended a newline to already newline-terminated content. Removed only surplus whitespace from original files; upstream source left byte-identical. Repeat tests, digest and diff checks before publication. No live model, deployment, CI or MIPS verification.

Dependency/advisory assessment, lockfiles, reproducible CI, performance, independent installation, native UI, data persistence, multiuser auth, recovery and actual inference remain open. Local working-tree rollback: use reviewed commit; do not modify historical project.

## Account context development
2026-12-14: first negative permission fixture unexpectedly passed creation because the shell umask 077 converted its requested mode 0755 to 0700. Corrected fixture to explicitly chmod 0755; no permission check bypass or production change. Re-run: 73 tests passed. Verified multiple named profiles, independent endpoint/model, explicit account token selection, no fallback, duplicate rejection, symlink and permission denial, identity mismatch, and CLI creation/list. No actual authenticated session or production account data established.

Local account transport fixture: two ephemeral loopback model servers exercised real HTTP request routing, separate prompts/models/tokens, missing-token rejection without a request, and incorrect-token rejection without fallback. 74 tests passed. Synthetic server responses only; not a real inference engine or authenticated multiuser isolation.

CI foundation: isolated hash-locked test installation and upstream digest checks, with read-only GitHub Actions permissions. Local baseline verification passed; hosted execution and main protection acceptance require readback.

CI correction: the prior no-job run was invalid YAML (unquoted colon in the pip option). Block-scalar repair passed actionlint 1.7.12 and hosted Python validation, including 59 tests, run 49283243505. Main CI admitted through protected PR #2 at d305d37; required status check and administrator enforcement verified. Account branch integration preserves both histories; hosted account validation pending.

## Opt-in local history verification

2026-12-14: 81 tests passed on Python 3.12 with SQLite 3.45.1. Seven new synthetic tests cover persistent reopen, account-scoped list/read/write, wrong account denial, stale revision, unknown account, malformed ID/turn, mode/symlink denial, CLI opt-in and failed-turn behavior. Upstream hashes and Actionlint passed. No real user data, server storage placement or model inference; plaintext owner-local development only. No additional Python packages or imported code, root Apache-2.0 and upstream MIT notices unchanged; SQLite is provided by the Python standard library on the tested host. Production encryption, backup/recovery, migration and authenticated isolation remain open.

## Multi-turn context verification
2026-12-14: 88 local tests passed (7 new). Synthetic request capture verifies chronological roles, contiguous suffix byte budget including the new prompt, invalid context rejection, eight-turn cap, explicit resume, account-scoped selection and unchanged single-turn behavior. No actual model or production data used; token budgets, real inference, streaming and authenticated isolation remain unqualified. No new upstream source or dependency, license unchanged.

## Conversation branching and export verification
2026-12-14: 95 local tests passed (7 new). Synthetic tests verify original preservation, independent branch continuation, lineage, zero-turn branch, wrong-account rejection, prefix and byte bounds without partial creation or truncation, complete versioned JSON, and CLI routing. No new dependency or upstream source; root and vendored license unchanged. No actual user data, import/restore, authenticated isolation or deployment.

## Cache and memory foundation
2026-12-14: 110 local synthetic tests passed (15 new), including expiry, LRU and size limits, namespace/revision separation, scoped clear, TTL rejection, explicit persistence, account-scoped removal, capacity and CLI management. Upstream hashes and Actionlint passed. No new imported dependencies, license changes, live cache callers, automatic memory injection, actual data or production deployment.

## Memory review and retention
2026-12-14: 119 local synthetic tests passed (9 new). Tests cover legacy schema migration, preserved creation metadata, expiry boundary, category and Unicode search, stale and cross-profile edits, retention preservation/clearing, invalid retention, and CLI routing. No new dependency or upstream import. Host-clock expiry, no automatic physical purge, no live model retrieval or production data; production migration/recovery remains unqualified.

## Memory portability and cache controls
2026-12-14: 130 local synthetic tests passed (11 new). Tests verify metadata-preserving recovery, rejection of conflicting IDs, wrong profile labels, expired snapshots, duplicate fields/IDs, invalid revisions/source/timestamps, no partial restoration, scoped cache counts, expiration and targeted invalidation, and CLI routing. No live data, signed backup, authenticated provenance, physical erasure, new dependency, model use or production deployment.

## Explicit memory context and consent
2026-12-14: 139 local synthetic tests passed (9 new). Initial collection failed due to newline escaping in prompt construction; corrected before commit. Tests cover default deny, policy persistence and profile scope, selected revisions, expiry, duplicates, category revocation, selected-only user-role context, oversized request rejection before transport, unavailable selection denial and incompatible private/history options. No real inference, provider retention guarantee, in-flight revocation or authenticated isolation. No new dependency or upstream source.

## Memory recommendations and cache metrics
2026-12-14: 149 local synthetic tests passed (10 new). Tests cover profile and consent filtering, expiry, lexical rank and Unicode matching, revision recheck, input limits, no model transport, empty-payload hits, expiry and revision misses, metrics isolation, reset, counter saturation and bounded metric profiles. No semantic model, actual inference, live cache integration, new dependency or deployment.

## Persistent cache and duplicate review
2026-12-14: 160 local synthetic tests passed (11 new). Verified reopen, profile/category/revision isolation, TTL and backward-clock invalidation, LRU and payload bounds, scoped clear, separate authoritative memory, private file mode, symlink denial, invalid TTL, and non-mutating duplicate review with CLI routing. No live cache integration, semantic conflict detection, production shared-storage placement, encryption, new dependencies or actual data.

## Cache routing and consolidation review
2026-12-14: 167 local synthetic tests passed (7 new). Verified default-off behavior, explicit persistent enablement, independent tier routing, profile and revision separation, scoped invalidation/clear, disk error without fallback, duplicate review revision/scope/expiry checks, retention differences and CLI routing. No live caller, atomic cross-tier invalidation, automatic tiering, semantic consolidation, dependency addition, production data or deployment.

## Vector similarity and GGML candidate qualification
2026-12-14: 181 local synthetic regression tests passed (14 new), including numeric cosine results, invalid vectors/options, actual cache compute avoidance and scope/revision separation, invalid cache rejection and no disk access during similarity requests. GGML candidate release v1.1.1 CPU target compiled in isolated audit workspace, 33 build steps and float32 tensor addition smoke succeeded; see docs/GGML-QUALIFICATION.md for pins, flags, digests, corrected configuration/compiler-alias failures and remaining gates. No new upstream source, dependency, actual LLM inference, performance measurement, production data or deployment.

## Core library follow-up
2026-12-14: isolated llama target completed 47 steps; vocabulary-only round-trip 8 tokens/24 bytes passed. Initial linker argument corrected. Candidate model metadata/cards verified but weights unavailable due to CDN DNS. See docs/GGML-QUALIFICATION.md.

## Native generation qualification
2026-12-14: model artifact retrieval succeeded on normal DNS retry and matched published size/SHA256. Native isolated fixed-prompt generation passed twice, 18 prompt tokens, 8 output tokens, EOG observed; 0.192 and 0.217 seconds excluding model loading. Original harness and provenance in docs/GGML-QUALIFICATION.md. Existing 181-test Python baseline remains separate from native smoke evidence. No service, new dependency, engine import, release or deployment.

## Reduced-source qualification
2026-12-14: 358-file candidate inventory, isolated configure and independent native build completed (80 steps); fixed-prompt generation passed with matching token/byte counts. Three of four binary hashes differ; reproducibility unverified. Selected upstream numerical tests passed against original libraries, quantization on diagnostic rerun after nonzero first invocation. Existing local 181 Python regression tests and vendor digests passed. See docs/NATIVE-IMPORT-BOUNDARY.md. Admission remains blocked on advisory applicability, licensing closure, reproducible build and expanded tests.

## Native reproducibility follow-up
2026-12-14: all 358 candidate files reverified; path-controlled independent candidate build reproduced four of four original shared-library digests on the same host/toolchain. Initial bounded build timed out at step 74; remaining six completed without source or configuration changes. All three retained upstream tests passed against reduced libraries, with identical logs to prior successful runs. Fixed-prompt generation passed. 181 local Python tests and upstream checksums passed. Full rights/security admission and release reproducibility remain open.

## Loopback streaming
200 local tests passed (19 new), including first fragment before provider completion, transport and bounds, explicit completion, cancellation cleanup, private unsaved routing and validation of discarded context pairs. Vendor digests, Actionlint and diff checks passed. No native-model endpoint, production provider, new dependency or deployment.

## Persistent streaming
208 local tests passed (8 new): exact turn persistence, save-only versus resume, incomplete stream rejection, concurrent revision conflict, cross-account and privacy rejection before transport, and bounded context replay. Synthetic loopback fixtures only.

## Model catalog
218 local tests passed (10 new): scope, reopen, invalid metadata, capacity, duplicate rejection, removal, explicit model and profile credential routing, streaming eligibility, private request and unavailable alias rejection. Synthetic transport only. No new dependency or native engine admission.

## Turn model provenance
233 local tests passed (15 new), including additive legacy schema compatibility, scoped model provenance, atomic stale-revision rejection, branching, versioned export, alternate streaming and complete response persistence, resumed model switching and incomplete stream rejection. Initial regression fixed by validating conversation before stdin. Existing v1 export preserved; synthetic data and transport only.

## Prompt library and portable sharing copies
247 local tests passed (14 new), including prompt CRUD, scope, stale revisions, minimized export, independent import, invalid copy rejection, selected chat-copy content and CLI routing; no model transport. Upstream checksums and Actionlint passed. No live share grants, authenticated memberships, collaboration service or deployment.

## Prompt organization and chat-copy import
267 local tests passed (20 new), including legacy library defaults, revision-checked metadata, scope, Unicode search and filters, metadata cleanup, independent chat imports, schema and size validation and no partial persistence or model transport. Upstream digests and Actionlint passed. No real user accounts, invitations, live access grants or deployment.

## Owner-local project workspaces
281 local regression tests passed (14 new), including profile/project scope, independent prompt and chat snapshots, revision checks, source preservation, capacity and byte-limit rollback, CLI routing and no model transport. Upstream digests, Actionlint and diff passed. No authenticated memberships, live access grants or deployment.

## Project instructions and explicit context
293 local regression tests passed (12 new), including legacy defaults, scoped revision checks, instruction bounds, explicit snapshot selection, excluded personal data, privacy-mode conflicts, combined prompt limits, complete and streaming gateway routing, and a real synthetic loopback HTTP stream verifying user-role payload and selected profile credential. No automatic persistence or production provider. Upstream digests, Actionlint and diff checks passed.

## Persistent project conversations
304 local tests passed (11 new), including separate project/history scope, completed streaming and complete-response persistence, explicit model/context metadata, project-only resume over synthetic loopback HTTP, stale project/chat revision rejection, incomplete streams and capacity rollback. Initial capacity test exposed a fixed default read limit; corrected to follow the active ceiling and reran the full suite. Upstream digests, Actionlint and diff passed. No authenticated membership, native provider, production migration or deployment.
