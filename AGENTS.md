# Agent and contributor guide

Scope: the entire GoreeCloud AI repository. Follow the maintainer's current authorized requirements and any more specific repository instructions. This guide does not grant access to external systems or authorize production changes.

## Architecture and boundaries

- Read [README.md](README.md), [ARCHITECTURE.md](ARCHITECTURE.md), [CONTRIBUTING.md](CONTRIBUTING.md), and [SECURITY.md](SECURITY.md) before changing behavior.
- `goreecloud_ai/` owns the Python application and local model gateway; `tests/` owns its regression coverage. `android/` owns the Android apps: the offline preview and the connected app. `desktop/` owns the Context window, `deploy/` the server container. Keep client, storage and transport contracts explicit.
- Preserve local-first operation, explicit save/context selection, account/project scope and user-controlled consent. Local profiles are not authenticated tenants. Use synthetic fixtures only until production privacy and identity controls are qualified.
- Do not enable implicit cloud fallback, tool execution, model downloads, public endpoints, credential logging, or automatic context disclosure. Treat model output and imported content as untrusted data.
- Retain original-source licensing and imported component provenance; review [IMPORTS.md](IMPORTS.md) before changing dependencies or vendored code.

## Validation

Use the commands and pinned dependencies from the workflow files at the actual candidate revision. Do not substitute a newer dependency to make a failed build pass.

- Python: on Linux with Python 3.12 and an isolated environment, install test dependencies from `requirements-test.txt` with the hash requirements in [validation.yml](.github/workflows/validation.yml). Verify vendor checksums with `(cd engines/pgvector_python && sha256sum -c SHA256SUMS)`. Run `PYTHONPATH=engines/pgvector_python:. xvfb-run -a python3 -m pytest -q`. Require a nonempty complete suite without skipped graphical cases.
- Android: [android.yml](.github/workflows/android.yml) names the exact JDK, Gradle, SDK and build tasks. Two public sources are built in: check out GoreeCloud UI and InteractiveUI at the revisions in `android/settings.gradle`, set `GC_UI_SOURCE` and `INTERACTIVE_UI_SOURCE` to them, and build the native part of InteractiveUI as [docs/ANDROID.md](docs/ANDROID.md) says. Then run from `android/`: `gradle --no-daemon --max-workers=2 :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`, and for the connected app `:app:assembleConnectedCandidate` with `scripts/android-connected-package-gate.sh`. Do not treat a compile or an APK as runtime acceptance.
- State that Compose reads and a background thread may also create has to exist before the first page is drawn. See `settleStates` in the connected app.
- Use a disposable emulator and synthetic state for runtime, upgrade and UI checks. Verify the target before any reset. Do not clear or modify a physical device or family data as part of automated testing.
- Run `git diff --check` and review the exact change. Never remove or weaken a failing test, required check, permission boundary or signing safeguard merely to pass CI.

## Change and release discipline

- Inspect the current repository, remote, branch, clean state, open pull requests and required checks. Use isolated feature branches, scoped commits and reviewable pull requests. Preserve concurrent work; do not force-push or bypass protected main.
- Add positive, negative and regression tests for behavior changes. Update the owning documentation and changelog when relevant. Record observed failures, repair, verification and remaining gaps without private paths, credentials, or personal data.
- Distinguish source changes, local tests, hosted CI, emulator tests, physical-device tests, publication and production acceptance. Do not report a release or completed integration without exact-revision evidence.
- Assess applicable GoreeCloud UI, Mesh, Identity, Open Sync, Wardveil and GoreeShield integrations against their maintained contracts; preserve explicit gaps. No Stable or Anchor claim based on this guide.
- Keep artifact publication separate from compilation. Use the maintainer's approved retention and signing procedure; never publish or retire existing APKs as an incidental build step.
