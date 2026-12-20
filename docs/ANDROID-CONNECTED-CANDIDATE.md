# Android connected development candidate

This is a separate development package, not a release or upgrade of the ordinary
offline preview. The ordinary application remains `com.goreecloud.ai.preview`
with its existing offline manifest, app-private storage and version. The new
`connectedCandidate` build type uses `com.goreecloud.ai.preview.connected`, a
distinct launcher label, a development signer and a non-debuggable application.
Only that package requests Internet access, and only its internal chat activity
has the new connected UI route. Neither package permits cleartext or app backup.

## Implemented test workflow

From the candidate's navigation drawer, open OpenRouter test conversation.
Manually enter the exact model identifier, provider slug, output-token limit and
a synthetic test message. API key input uses a fully obscured secure text field;
a disposable single-use RAM lease provides the credential to the existing
transport only after a user reviews the destination, prompt and account-charge
acknowledgment. No key is saved to disk, copied into project settings, synced,
included in a request body, or shown in the review. Leaving the activity or
submitting clears the field; leaving requests a stop and closes an unused lease.
The transport sends only the approved text to the fixed OpenRouter endpoint and
requests no provider fallback and zero-retention routing. The upstream policy,
price, model compatibility and cancellation behavior still require qualification.
The user can also explicitly load a bounded model catalog using a separate
one-use key and choose a returned model ID. The catalog is memory-only and
search is local. The provider remains manual; choosing a model clears the old
provider. Catalog token prices are indicative USD per million tokens, not a
quote or budget. The catalog requests text modalities and ZDR metadata, not
verified account entitlement or endpoint compatibility. No prompt or project
context is sent in the catalog GET. No automatic refresh or fallback. The secure screen is not a
guarantee against a compromised OS or keyboard, or of memory erasure.

## Verification and limitations

Build with the existing pinned GC UI composite checkout and toolchain:
```sh
gradle -p android --offline --no-daemon --max-workers=2 :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :app:assembleConnectedCandidate :app:lintConnectedCandidate
bash scripts/android-connected-package-gate.sh
```
The gate inspects the signed APK manifests for exact package-specific permissions,
disabled backup and cleartext, and the non-exported connected activity. The
ordinary debug and upgrade tests remain mandatory. The separate hosted smoke mode
boots only a new disposable emulator, enables airplane mode, verifies the installed
candidate bytes, launches the internal screen, checks that empty submission is
disabled, and returns to the local workspace. It never supplies a real key or
presses Send. The connected APK is not uploaded by the workflow.

This development source requires the existing UI and transport changes from
PRs #119 and #120. Do not merge the dependent work until the combined checks and
admission review are complete. No live inference, persistent actual-key custody,
authenticated accounts, model discovery, MCP discovery/execution, multi-turn
context, project transmission, physical-device qualification, production
deployment or release authorization is established by this work. Do not distribute
this candidate or enter actual keys until the remaining security and device gates
are qualified. The existing offline installation is not modified. Roll back via
protected source revert, not device-data deletion.

## Reviewed follow-up context (development only)

The connected Personal test session retains up to eight completed exchanges,
with a 64 KiB UTF-8 aggregate text limit including a new prompt when context is
selected. History is RAM-only; no saved workspace, other project, instructions,
tools, attachments, or partial failed/stopped reply enters the request. Each
send defaults to a new message only. A user may explicitly select earlier
completed exchanges; the review displays all exact outgoing messages in order
with model, provider and destination before charge acknowledgment. Context
selection is cleared on submission and backgrounding. If a completed exchange
exceeds retention bounds, the last reply remains visible and a new chat is
required rather than silently truncating context. New chat confirms clearing
local session content, not remote deletion. This is not persistent history or
authenticated multi-account support. Keys remain one-use and memory-only.
