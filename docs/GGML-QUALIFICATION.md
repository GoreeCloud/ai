# GGML CPU qualification — development evidence

2026-12-14. Candidate only; no new upstream source or binary admitted into this repository. Original smoke harness: tools/qualification/ggml_cpu_smoke.cpp. The selected release v1.1.1 was verified against its annotated tag and commit 1579b02545274244eb159d204218d8dfab37baf0 in ggml-org/llama.cpp. GitHub reported verified commit signature. It precedes the earlier inspection pin e1d0e16f7e9c7cc7917258709e21989f0ecfd093 by 300 commits; prefer release lineage for reproducible evaluation. Actual root license is MIT, Copyright (c) 2023–2026 The ggml authors. Dependency closure and all applicable notices remain to be reviewed before admission.

Archive fetched through authenticated GitHub CLI by commit; SHA256 2514d1e9627f4e474ff4694488f3405b0f65af9d886a2db4684790f0997cd8bb. 39 MiB compressed; 5411 archive members extracted using Python data filter in a private temporary audit workspace. Full snapshot was for inspection and upstream build context only, not product inclusion. No model weights fetched. Host 4 CPUs, 7.3 GiB RAM, GNU 13.3.0, CMake 3.28.3, Ninja. No installation or service started. Temporary server-local workspace required for isolated build; production shared storage has not been qualified.

Network-isolated bubblewrap smoke check passed. Build used unshared namespaces, cleared environment, read-only source and toolchain paths, temporary HOME, writable audit build directory only, no host credentials, bounded runtime, two jobs and per-process memory limit. First standalone ggml configuration failed because ggml/ggml.pc.in was absent; use supported top-level CMake configuration instead. Configured flags:

```
-DCMAKE_BUILD_TYPE=Release
-DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF
-DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF
-DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_CONNECT=OFF
-DLLAMA_OPENSSL=OFF -DLLAMA_SUBPROCESS=OFF -DLLAMA_BUILD_MTMD=OFF
-DGGML_NATIVE=OFF -DGGML_CCACHE=OFF -DGGML_CPU=ON -DGGML_BACKEND_DL=OFF
-DGGML_BLAS=OFF -DGGML_OPENMP=OFF -DGGML_OPENMP_FETCH=OFF
-DGGML_LLAMAFILE=OFF -DGGML_CPU_KLEIDIAI=OFF -DGGML_BUILD_TESTS=OFF
-DGGML_BUILD_EXAMPLES=OFF -DGGML_METAL=OFF -DGGML_CUDA=OFF -DGGML_VULKAN=OFF
-DFETCHCONTENT_FULLY_DISCONNECTED=ON
```

Use CMake with Ninja at upstream root and build target ggml only, parallel 2. CPU backend enabled SSE4.2, F16C, FMA, BMI2, AVX and AVX2; not universally portable. All 33 build steps completed. Initial smoke compilation stopped because c++ alias was unavailable inside isolated filesystem; use verified /usr/bin/g++ instead, with upstream ggml/include and built bin library path, linking ggml, ggml-cpu and ggml-base; execute with LD_LIBRARY_PATH pointing to isolated build bin. Harness checks float32 tensor addition [1,2,3] + [4,5,6] = [5,7,9], graph status success, exit zero. Actual output GGML_CPU_SMOKE_PASS: [5, 7, 9] (literal backslash-n in print formatting).

Observed artifact SHA256 (not reproducibility claims):
- libggml-cpu.so.1.2.0: 07575a9037ca50535f5b1b5557e1a4ff2cba768cc0327daf73da6cf251b099f1
- libggml-base.so.1.2.0: de22d4d26470e0ec2f31cf92eee17b48fd28ef871cc0c3ce4baa8e78d25a4910
- libggml.so.1.2.0: 89bb00ecaf3c9fc9ec00274e98ecf633d4c48c091264f13746eb12aacbea5905
- smoke.cpp: b76855161189604e3156a96ebffcd7ca9a8104d23508a4ef7697487815f765fd
- smoke executable: a204104b70d126686388442eeb7c3f3e2f0a54dfe74ef48e85560b39d058ecac

Upstream advisory inventory includes historical high and critical issues. A complete applicable fix mapping, dependency inventory, CPU portability tests, sanitizer tests, upstream retained tests, repeated build comparison, exact essential import boundary, model license and actual inference qualification are outstanding. Do not interpret one synthetic computation as engine admission, model inference or production security qualification. No upstream UI, server, model, or model provider was executed. No production data, release or deployment.

## Core llama.cpp and model candidate follow-up — 2026-12-14

The same verified v1.1.1 source archive and existing isolated root build configuration were reused, with no source or engine binaries admitted. Network-isolated bubblewrap build of target llama with two jobs and 2.5 GB per-process virtual-memory limit completed all 47 steps, producing libllama.so.1.1.1, SHA256 49120315716680ea00aa7c1c0b6ee5c7819b497326f5c925e593bda13bd53349. Original tools/qualification/llama_tokenizer_smoke.cpp SHA256 45f4c6145e4e4823e4eb79fa6c78f52c244917415e0a2717d82ff845e84d8bcf. The initial linker argument -llama did not resolve the library; corrected by linking the exact library filename with rpath-link to the isolated build bin. Loaded only the upstream ggml-vocab-llama-spm.gguf fixture (SHA256 16c3724582d59aa8bf84711894e833f916ee46a31d80e21312759c48bf8d0e69) with vocab_only=true and n_gpu_layers=0; 32000-token vocabulary. Original synthetic text "GoreeCloud AI local test" round-tripped exactly: LLAMA_VOCAB_ROUNDTRIP_PASS tokens=8 bytes=24. Executable SHA256 9055ffe80a1472c80229a0618ac6fc7dee7dcbd1a9b0c2665e93bb4ec6972a1f. No real model weights loaded, inference context, token generation, model service or installation. Fixture redistribution rights not qualified; not imported.

Model candidate: https://huggingface.co/HuggingFaceTB/SmolLM2-135M-Instruct original revision 12fd25f77366fa6b3b4b768ec3050bf629380bac, card blob d168166639f4dec33a0d0bb5f8e7d4e20d9d52ac; https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF conversion revision 09816acd5d99df7be770d85ea30822623dab342c, card blob 21ee370e26e197f591ef3e1d288b9d91eb8ce3e7, both cards and metadata declare Apache-2.0. Cards retrieved by exact revision and Git blob hashes checked; conversion card identifies original publisher and llama.cpp b3991 quantization. Candidate file SmolLM2-135M-Instruct-Q4_K_M.gguf, 105454432 bytes; published LFS SHA256 2e8040ceae7815abe0dcb3540b9995eaa1fa0d2ca9e797d0a635ae4433c68c2d. Public artifact retrieval failed at CDN DNS (curl exit 6). No verified weights obtained. Model file/license/notice obligations and artifact integrity must be verified before inference; no redistribution or production use. Resolve host networking through authorized normal administration, not bypass. This small model is a smoke-test candidate, not quality-qualified assistant. Engine advisories and source closure, retained tests, reproducible build and admission remain open.
