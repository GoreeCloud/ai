# Native CPU reproducibility qualification

2026-12-14. Candidate only. Pin and scope: docs/NATIVE-IMPORT-BOUNDARY.md and docs/provenance/llama-cpu-candidate.json. Verified all 358 files against manifest and exact directory file inventory; model artifact digest rechecked. No new upstream source or weights admitted.

## Build comparison
The previous full and reduced source builds had different virtual CMake binary directories (/work/root-out and /work/out). ELF readelf dynamic metadata shows the three nonmatching libraries embed the respective absolute RUNPATH; ggml-base has no RUNPATH and matches byte for byte. The ELF build IDs of the three nonmatching libraries differ. Normalizing the generated Ninja build paths yields equal multisets for FLAGS, DEFINES, INCLUDES, LINK_FLAGS and LINK_LIBRARIES. This narrows the observed difference to build-path dependence, subject to controlled rebuild. Original source, binaries and build records preserved.

Toolchain: GNU C++ 13.3.0 (Ubuntu 13.3.0-6ubuntu2~24.04.2), CMake 3.28.3, Ninja 1.11.1. Same pinned CPU options as GGML-QUALIFICATION.md, identical virtual /src and /work/root-out paths, read-only source, network-isolated bubblewrap, cleared environment, bounded runtime and per-process memory, two build jobs. Separate empty physical build directory, never overwrite earlier build. No service or package installation.

Shared-storage-first evaluation: available home storage mount is ext4, rw,nosuid,nodev,noexec; executable qualification on that mount is not suitable without changing its safety policy. Preserve existing mount configuration. Necessary local exception for temporary isolated executable build in existing private audit workspace, not production placement. No large additional upstream download. Production storage placement remains open.

## Acceptance
Compare all four shared-library SHA256 digests against the original build. Run the existing fixed-prompt harness against the rebuilt artifacts and verify output, EOG, token counts and exit status. Run retained upstream tests against reduced artifacts. Record failures honestly. Same-host path-controlled comparison is not portable or independently toolchain-pinned reproducibility; release artifacts require relocatable runtime paths, full toolchain/dependency pinning and independent rebuild qualification. Outstanding advisory applicability, rights and source admission remain separate gates.

## Retained upstream tests on the reduced artifacts
Direct GNU C++17 -O2 builds of the three unmodified upstream test files (assertions enabled), linked against the independently built reduced-source libraries, succeeded. All three exited zero in the isolated environment; the quantization verbose run reported zero failures. Their logs match the previous successful test logs byte for byte:
- test-col2im-1d: 784ba714057664b9250b41a113b8a3ee2e3ddc201159e88b97c0d525aa0e2dde
- test-rope: d98af9b284c5a28666e5302d26c397dc0cb2795331f4c55beaef39607d204693
- test-quantize-fns: 91438b58bee6342f87adeced1074bb3879ab94fbf40dabc03b045143013bf9f4

Enrolled 2 TB ESSD also observed ext4 rw,nosuid,nodev,noexec, so the same temporary executable exception applies. Owner: GoreeCloud engineering; host: authorized home build host; data class: public candidate code and derived disposable qualification executables; estimated additional local workspace under 100 MiB; reassess on completion or storage policy change. No new persistent backup payload and no mount changes. Preserve original evidence; no cleanup or migration performed.

Three completed GGML library comparisons in the fresh path-controlled build already matched their original SHA256 digests exactly. Final llama library comparison and generation test recorded below after completion.

## Additional rights inventory
A keyword scan across the entire candidate inventory, including embedded source notices, returned 13 paths with potential rights declarations. In addition to the notice files and vendor hash declarations already recorded, ggml/src/ggml-cpu/ops.cpp identifies MIT-licensed code attributed to Jeffrey Quesnelle and Bowen Peng (2023); src/llama-sampler.cpp identifies adaptation of a public-domain implementation. Preserve embedded notices and independently review originating code and applicable license terms. The xxHash source headers contain 2012–2023 attribution while its standalone notice lists 2012–2021; preserve both, rather than rewriting upstream attribution. This is a screening inventory, not full file-level rights clearance.

## Final controlled rebuild result
The first bounded invocation reached 74 of 80 build steps before its 150-second limit. Resumed the remaining six steps in the same isolated candidate build directory under a new bounded invocation, with no source or configuration change. All four shared-library digests matched the original full-source artifacts:
- libllama.so.1.1.1: 49120315716680ea00aa7c1c0b6ee5c7819b497326f5c925e593bda13bd53349
- libggml.so.1.2.0: 89bb00ecaf3c9fc9ec00274e98ecf633d4c48c091264f13746eb12aacbea5905
- libggml-base.so.1.2.0: de22d4d26470e0ec2f31cf92eee17b48fd28ef871cc0c3ce4baa8e78d25a4910
- libggml-cpu.so.1.2.0: 07575a9037ca50535f5b1b5557e1a4ff2cba768cc0327daf73da6cf251b099f1

The fixed-prompt harness linked at runtime to the rebuilt candidate libraries, and the verified model returned the same text ("Two plus two is equal to four.~"), 18 prompt tokens, 8 output tokens, 30 bytes, EOG observed, exit zero. Prompt processing plus generation 0.140 seconds, excluding model loading; not a representative benchmark. Additional executable build workspace measured 23 MiB. The observed path-dependent mismatch is resolved for this same-host, same-toolchain, path-controlled candidate. Independent host/toolchain reproducibility and relocatable release artifacts remain unqualified. No native source, binaries or weights admitted. Critical advisory applicability and remediation, rights review, expanded coverage and production integration remain open.
