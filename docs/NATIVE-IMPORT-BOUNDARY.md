# Native inference candidate boundary

2026-12-14 — qualification, not admission. Candidate upstream llama.cpp v1.1.1, immutable commit 1579b02545274244eb159d204218d8dfab37baf0, verified archive digest 2514d1e9627f4e474ff4694488f3405b0f65af9d886a2db4684790f0997cd8bb. See GGML-QUALIFICATION.md for toolchain, flags, isolation, tokenizer and generation evidence.

## Observed source selection

[Candidate file manifest](provenance/llama-cpu-candidate.json) records original relative paths, digests, sizes and selection basis, not imported source. From the native build's compiler dependency records (318 distinct upstream inputs), CMake configure inputs (22), three retained numerical tests and applicable notice candidates, the first union contained 345 files. The isolated subset configure initially failed for missing declared hbm.h and vendor hash sources. Added 13 exact source/notice files from the same pinned snapshot, without modifying upstream files, resulting in 358 files totaling 9272128 bytes. Manifest SHA256 0c0a05ed0aa917a66dd5cbcbf5771846d1e55fb902b22d10747e02fe18096c3d. Independent reduced source configuration succeeded with previously qualified CPU flags. No upstream UI, server, application examples, weights, binaries or unnecessary service source admitted. Configure-declared vendor hash files retained for build completeness even though the qualified llama target does not build that separate library. This is a configuration-specific candidate, not a universal closure; other platform/backend configurations and essential security/recovery/test dependencies require review.

## Numerical tests against original qualified libraries

Ran unmodified pinned upstream test translation units directly with GNU C++17 -O2 and the isolated GGML libraries, assertions not disabled, in an unshared network namespace, cleared environment, no credential access, bounded runtime and memory. test-col2im-1d and test-rope exited zero. The first test-quantize-fns invocation returned nonzero and no diagnostics; a separate bounded verbose diagnostic invocation exited zero and printed 0 tests failed. Do not attribute the first nonzero result to a confirmed cause. Test source SHA256:
- test-quantize-fns.cpp: 7d9ff36c4f59f874516864a9f02e69c628ee712ccbdf876057d14016ef84b72d
- test-col2im-1d.cpp: 8b0b9fec8a5f7177722060fccfa67ddcd4b1073c833e1511bc4106b03f6c8323
- test-rope.cpp: 73cc230a78f38427bed1eaefef679e11a6cc6b61a6aead30942b44f4daa28b7f
Diagnostic quantization log SHA256 91438b58bee6342f87adeced1074bb3879ab94fbf40dabc03b045143013bf9f4. This is selected correctness coverage, not complete upstream tests.

## Rights and security gates

Reviewed candidate root MIT, JSON library MIT notice, rotate-bits MIT, xxHash BSD-2-Clause, SHA-1 and SHA-256 public-domain declarations. Preserve exact notice files and source headers; review full file-level licenses, dependencies, build tooling and distribution obligations before import. Public-domain declarations require jurisdiction-appropriate legal treatment. No claim that the selected vendor libraries are linked into the native artifact.

Public advisory metadata reviewed for 13 records. Verified published fix revision ancestry using GitHub compare for multiple listed fixes. Ancestry evidence is not proof of current applicability, absence of regressions or complete remediation. A critical advisory has no published patched version in the retrieved metadata. Require documented applicability and remediation decision for all relevant advisories, remaining tests, reproducibility, source boundary and notices before admission. Do not load untrusted model files or expose an inference service during qualification. Model artifact remains independently pinned and privately staged; no redistribution rights conclusion.

## Status

Source candidate and isolated evidence only. No model service, production data, new imported source, production deployment or release. No source admission until outstanding gates are satisfied.

## Reduced-source build result

With the 358-file staged source mounted read-only, isolated CMake/Ninja CPU-only build target llama completed all 80 build steps. The original fixed-prompt generation harness ran against the independently built libraries and the same digest-verified SmolLM2 GGUF. It produced the same text, "Two plus two is equal to four.~", 18 prompt tokens, 8 generated tokens, 30 bytes, EOG observed, exit zero; 0.140 seconds for prompt plus generation, excluding loading. Not a benchmark. Reduced-source library SHA256:
- libllama.so.1.1.1: f384f0bec375c20da334caef26f186f6788dc502874c69944f6d6c5a2e3ce4a8
- libggml.so.1.2.0: 9c03a6bb2e4fc5ffccd015cef0cb0e12a862a82bffa22214f91d75b8bbadeede
- libggml-base.so.1.2.0: de22d4d26470e0ec2f31cf92eee17b48fd28ef871cc0c3ce4baa8e78d25a4910
- libggml-cpu.so.1.2.0: cdee08a5f4f3bce6688474aa545eed00d8aa3a4563f2753eaf6ddcfd23db7500

Only ggml-base matched the original binary digest. Three others differed; no verified cause yet. Functional repeatability demonstrated for one prompt, not binary reproducibility. Audit generated flags, version metadata and path dependence and repeat from controlled build inputs before admission. Run retained tests against reduced artifacts and broaden correctness coverage.

All ten resolvable published fix refs inspected (b8146, b7824, c78fb90, 26a48ad, b5721, c33fe8b8, b5662, b3561, b3427, b2740) are ancestors of the candidate, per GitHub compare (behind_by=0). One critical advisory without a listed fix version remains unresolved; ancestry is not proof of security clearance. Maintain no production distribution or service until admission gates are satisfied.
