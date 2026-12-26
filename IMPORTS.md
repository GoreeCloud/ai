# Imports and provenance

## Admitted development slice: pgvector-python dense vector codec

Upstream: https://github.com/pgvector/pgvector-python
Pinned revision: c9907627de80651efe37b8127f14e21686072c07
License: MIT, Copyright (c) 2021-2026 Andrew Kane; full upstream LICENSE.txt retained.
Included unmodified: pgvector/vector.py, pgvector/_utils.py, tests/test_vector.py, tests/conftest.py, LICENSE.txt. Local package initializer exposes Vector only; not upstream initializer.
Purpose: portable dense embedding text/binary encoding for future pgvector-backed retrieval. No database server or client integration imported.
Dependency closure: standard library for list path; optional NumPy for ndarray paths. No automatic NumPy installation. Pytest is a test-only tool. Excluded: other types, ORM/database integrations, examples, frontends, CI and unrelated files. Source files and tests fetched by immutable commit. SHA256 manifest retained.
Review: inspected vector and helper implementation and license; upstream tests exercised locally. The GoreeCloud wrapper validates bounded nonempty finite vectors and exposes only controlled encoding. Do not accept arbitrary untrusted binary vectors without validation. Full dependency/vulnerability and database integration qualification remains open.
Maintenance: re-review exact pin and license before update, rerun unchanged upstream tests and wrapper tests, compare bytes, record change and rollback commit.

## Icons in the Android app

Path data only, in `android/app/src/main/assets/project_icons.tsv`. All solid shapes, converted to one drawing area of 256 units. No program code.

| Source | Revision | License | Names in the list |
| --- | --- | --- | --- |
| [Phosphor Icons](https://github.com/phosphor-icons/core), filled | not recorded | MIT, Copyright (c) 2023 Phosphor Icons | the original name without hyphens |
| [Tabler Icons](https://github.com/tabler/tabler-icons), filled | `169bd1f5f60ebfd2db9c9f74b8eb0f10fd860621` | MIT, Copyright (c) 2020-2026 Paweł Kuna | `t` and the original name |
| [Material Symbols](https://github.com/google/material-design-icons), rounded and filled | `10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7` | Apache-2.0, Google | `m` and the original name |

The licenses travel in the app beside the list. A unit test checks that every name has one picture.

## Candidate engines (not imported)
LiteLLM: provider adapters/routing, inspect OSS versus enterprise license boundaries. llama.cpp: local inference, audit build, licenses and model-weight obligations. Pydantic AI: typed agent contracts. Docling: document parsing, isolate parser workers. pgvector: PostgreSQL extension separately qualified. MCP Python SDK: scoped connectors. LibreChat: only justified backend components, no upstream UI. whisper.cpp: speech; vLLM: optional GPU serving; ComfyUI: optional image engine, licensing/isolation review first. All exact source pins, dependency closures, security reviews and release tests pending except the selected codec. Open WebUI branding/license constraints, and AnythingLLM, Jan and LobeHub alternatives require separate reviews.

No upstream application frontend, model weights, API keys, private source or historical GoreeCloud AI implementation is included.

## GGML CPU candidate qualification
See [GGML-QUALIFICATION.md](docs/GGML-QUALIFICATION.md): pinned llama.cpp release v1.1.1 commit 1579b02545274244eb159d204218d8dfab37baf0, isolated CPU-only GGML build and synthetic computation passed. No GGML source or binary admitted; full dependency/security, notices, reproducibility, retained tests and actual model inference remain outstanding.

- llama.cpp core candidate compiled and vocabulary-only tokenization round-trip passed; see docs/GGML-QUALIFICATION.md. Model retrieval failed at CDN DNS. No new engine admission or text generation.

- Native llama.cpp text generation candidate verified twice using digest-matched SmolLM2 GGUF; original fixed-prompt harness only admitted as qualification evidence, not upstream source or model distribution. See docs/GGML-QUALIFICATION.md.

- CPU-only reduced-source candidate: 358 pinned files, independently configured and built all 80 steps; fixed-prompt generation passed. Exact manifest and outstanding admission gates: docs/NATIVE-IMPORT-BOUNDARY.md. No native upstream source imported.

- Controlled native candidate rebuild reproduced all four original shared-library SHA256 digests; three retained upstream tests passed against reduced artifacts and native generation passed. See docs/NATIVE-REPRODUCIBILITY.md. No native source admission.
