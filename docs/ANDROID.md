# Native Android development preview

Internal document revision: rev.25. Last edited: 2026-12-26T08:35:35+00:00.

Platform priority: Android, web, Linux. This is a clean-slate native Android
Kotlin/Jetpack Compose implementation in `android/`, not an import of the retired client.
Application ID `com.goreecloud.ai.preview` deliberately avoids the historical
production package. Version 0.1.26-dev (code 27), min API 26, target API 36, compile SDK 37.1.

## Current behavior

Create local projects, edit independent name, description, instructions,
model preference, glyph label, RGB accent and system/light/dark theme, and
explicitly save/read/remove conversation drafts. SQLite is app-private and
project-scoped; settings use revision-checked updates. Android backup and
device transfer are excluded. Input and record counts are bounded. No
Internet permission or provider routes, credentials, real AI replies, sync,
MCP execution, account authentication or cloud fallback. Only synthetic test
data until encryption, authentication and recovery are qualified. Glyphs are
labels in this initial slice, not the desktop graphical catalog. Navigation and back actions confirm discard of unsaved edits; system activity recreation can still discard unsaved text. Only the selected project ID is restored, not unsaved private content. No migration of
legacy state or production installation.

## Build and validation

Use JDK 21, Gradle 9.4.1, AGP 9.2.0, Kotlin Compose plugin 2.4.21, SDK 37.1, and the source-linked GC UI expressive adapter. Pin Compose 1.13.0, Material 3 1.5.0 and Activity Compose 1.13.0 following the existing GC UI interop fixture; JUnit 4.13.2 for host tests. AGP warns that SDK 37.1 is beyond its tested 37.0 range; do not suppress or treat that warning as release qualification. Dependency integrity, license notices and vulnerability review remain open.
Before building, obtain a clean checkout of GoreeCloud/gc-ui at 06e865ca5e75314d2162f3693223fb09f706b7c2 and set GC_UI_SOURCE to its absolute path. CI checks the revision and generated tokens. Do the same with GoreeCloud/interactive-ui at the revision in android/settings.gradle and INTERACTIVE_UI_SOURCE, and run node scripts/build-android.mjs arm64-v8a x86_64 there. From the Android directory:

```sh
gradle --offline --max-workers=2 --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

Offline requires existing qualified caches. CI uses pinned setup actions and
records source SHA, tree, APK digest and debug signature verification.
Debug certificates may differ between runners and local builds; do not
overwrite another signing identity or uninstall an existing package with data.
Inspect the artifact before controlled installation. No emulator or physical
device test is implied by assembly or host unit tests. The six MIPS are
outstanding, including GoreeCloud UI qualification. Next: instrumented
storage/UI tests, independent Android installation and launch, source and
connection management, authenticated backend with reviewed transport,
then actual inference and streaming. No Stable/Anchor designation.

## Launcher icon

The original interlocking-path and central-spark mark replaces the initial
single star. The adaptive icon uses a navy background and mint/periwinkle
foreground. One adaptive resource declares the same mark as a monochrome
layer for Android 13+ launcher theming; older adaptive-icon implementations
ignore that layer. The installed-icon runtime fixture checks both color layers
and, on API 33+, the monochrome layer. All foreground geometry stays inside the adaptive safe area.
The app ID, permissions, storage, and runtime behavior are unchanged. Verify
circle, squircle and rounded-square masks, themed icons, and launcher
recognition at small sizes on API 26 and API 33+ devices before promotion.
Rollback through a protected revert of the icon resource changes; no data
migration is necessary. This is original vector source, not a licensed
third-party asset or evidence of qualified GoreeCloud UI integration.

## Compose migration

The Compose activity replaces the previous SDK-widget UI while retaining the package, SQLite database name and schema, validation and icon resources. Project colors and appearances feed the shared expressive theme; wallpaper-derived colors remain off. The app reads the Android animator setting for reduced-motion selection at composition. Project and draft lists are lazy. Explicit draft saves, scoped deletion, stale-revision rejection and settings review remain. Rollback via protected source revert; do not downgrade a device or remove its data. Existing independently signed 0.1.1-dev installations require compatible signing/recovery qualification. No Android runtime, accessibility, full MIPS or release compliance is established by compilation alone.

The Compose dependency graph adds the AndroidX package-local signature-only dynamic receiver guard. CI requires that exact declaration and request and rejects all platform permissions and any additional permission. No Internet permission is introduced.

## Disposable runtime test gate

The hosted Android job builds an instrumentation APK and creates an isolated API 36 emulator on a fresh GitHub-hosted runner. It rejects any pre-existing device or application installation. The synthetic test exercises actual SQLite project isolation, revision conflicts, scoped draft deletion, invalid inputs and persistence after closing/reopening. The runtime script verifies the installed APK digest, instrumentation success, force-stop/relaunch and both synthetic project labels through Android accessibility XML. The screenshot contains only synthetic data; it is not evidence of visual approval. Never run against a personal installation. No production data or new app permission is introduced. Local compilation is not a runtime pass.

## Physical-device acceptance (not run in CI)

Use a spare device dedicated to QA and synthetic data. Before installing,
record the device model/API, APK SHA-256, source revision, package ID, version
code, and signing-certificate SHA-256. A clean-install check requires the
preview package to be absent. Stop if an existing install is newer,
differently signed, or of unknown provenance. Do not uninstall, clear data,
or downgrade to make a test pass.

- **TalkBack and large text:** On the project list, create and open a test
  project using TalkBack. Check that controls announce useful labels, focus
  follows the visual order, and confirmation dialogs announce their purpose.
  Cancel a pending action and check that focus returns to a usable control.
  Repeat at the largest supported text size and verify controls remain
  reachable without relying on color alone.
- **Offline and project isolation:** In airplane mode, make two synthetic
  projects with different appearances. In the first, use **Save draft
  locally**; verify the draft is absent in the second. Cancel a pending
  **Remove saved draft** action and verify it remains. Relaunch, confirm the
  saved state persists, and verify **Project settings** still show separate
  values. Unsaved text restoration is not part of this check.
- **Compatible upgrade (separate run):** Begin with a verified build 2
  installation that contains only synthetic projects and drafts. Verify the
  build 3 package ID and signing certificate match build 2 and the version
  code increases. Use the normal in-place update, then verify the projects,
  drafts, and appearance settings are retained. If compatible artifacts are
  unavailable or the platform rejects the update, report it as blocked;
  do not bypass the installer or alter signing keys.

Record each check as passed, failed, or not run, with its exact APK digest.
The hosted emulator test does not establish physical accessibility,
compatible upgrade behavior, or byte identity with a separately built APK.

## Build 4 development preview (historical)

The delivered founder-test artifact uses version code 4 and 0.1.3-dev. Do not overwrite the delivered build 3 or infer signer compatibility from version metadata. The unchanged-draft editor explicitly displays its clean state; the hosted test targets the save/update control itself through a stable Compose accessibility resource ID, checks disabled and enabled states, and verifies a disabled tap does not open confirmation. Failure captures are restricted to the disposable synthetic emulator. The build-4 source passed hosted verification and its separately signed local APK was delivered. Physical-device upgrade acceptance remains separate.

## Hosted same-signer upgrade gate

CI checks out exact previously delivered build-3 source 597a00721e866a5dd61aa8e15bddd7ffa99df5ce in a separate directory and builds it with the disposable runner's debug signer. A second isolated API 36 emulator starts only after the fresh-install gate. The package, version codes, all three signing certificate digests and installed APK hashes are checked. Instrumentation seeds two synthetic projects with distinct settings and drafts while build 3 is installed; the normal in-place build 4 update is followed by readback of all stored fields, IDs, revisions, cross-project denial and actual workspace launch. No clearing, downgrade or uninstall is permitted. This qualifies the tested source-pair and runner signing identity only, not the separately signed OpenCloud binaries, an actual phone or arbitrary historical builds. Do not publish another APK solely for test-infrastructure changes.

## Build 5 conversation-oriented home

The default landing presents a local draft composer, explicit project selection, offline preview status and navigation to the existing project workspace. New users create a project before saving. Drafts never send requests; changing a selected destination with text requires confirmation, and leaving unsaved text requires discard confirmation. The prior storage schema and package/signing contract remain unchanged. Hosted fresh-install tests navigate from Home to Projects and exercise local draft save; the upgrade test now pins delivered build-4 source 40e9f180c0799429e2d849e3c560152c14258e2e and verifies a normal upgrade to build 5. The prior build-3 to build-4 hosted pass is historical evidence, not a substitute for the new gate. Real inference, global conversations and MCP connections remain unimplemented.

## Build 6 visual workspace correction

Founder rejected build 5 visual quality. Build 6 changes hierarchy, compact header, bottom-aligned local composer when content fits; scrollable fallback for compact screens and IME, graphical project cards, original native vector glyphs, visual glyph/color selection, shared theme segments and persistent settings save action. No schema, package, permission or signing identity change. Offline-only remains explicit. Fresh hosted QA exercises selected icon/color persistence and captures synthetic screen evidence. Upgrade baseline is the delivered build-5 source. Passing CI is not visual acceptance: inspect actual screenshots and obtain founder acceptance before claiming UI quality.

## Build 6 runtime corrections

The hosted 320x640 screenshots and accessibility trees revealed a split icon label/checkable state and poor system bar contrast in a dark project. The composer was below the first viewport. The corrected implementation uses a single labeled, selectable radio node per appearance option, moves the composer before recent projects, removes the repeated decorative glyph, and synchronizes system bar appearance with the current project/system theme. The test requires the same accessible node to expose its label and selected state, and verifies the old selection clears. This is a source correction pending rendered verification. No data migration, new permission, package or version change.

## Adaptive appearance review correction

Both hosted runtime and 15-state review matrix passed on corrected source 9123b15/7752205. Actual renders still showed mid-word app title wrapping at 1.5x font, narrow glyph labels and poor light-mode navigation-button contrast. The adaptive correction stacks offline status below the brand at enlarged font sizes, uses two-column appearance grids above 1.2x font scale, gives settings title full remaining width via labeled icon navigation, and explicitly sets Android window-insets icon appearance. These changes require another actual render and runtime review. No new version or data change.

## Independent personal drafts (development)

Open Personal drafts · No project from Home. Explicitly save, edit, filter or remove bounded local text without choosing a project. This uses a separate app-private SQLite database, leaving the existing project database schema unchanged. Update/removal requires the reviewed revision; no automatic transfer or inference. Saved records survive reopen. Personal and project active editor text and selected edit identity are held in separate ViewModels across configuration changes, never in saved-state Bundles; process death still discards unsaved content. Explicitly leaving a workspace clears its editor after any required discard confirmation. Hosted rotation and persistence tests must qualify this source. Storage is plaintext and owner-local, not authenticated identity or secure erase. Older preview builds ignore the separate database; uninstalling can destroy both. Synthetic data only. Runtime, upgrade, accessibility and release qualification remain separate.

## Personal conversation storage foundation

Separate native SQLite database personal-conversations.db; explicit create, append completed pair, scoped read, rename and remove. 32 conversations, 64 pairs per conversation, 4096 UTF-8 bytes per prompt and 16384 per reply; revision-checked operations, transactional capacity checks and scoped cascading deletion. Existing drafts and projects unchanged. No automatic turn persistence, account identity, network or synchronization. The caller must confirm completed turns and removals. Existing app backup exclusions apply; logical removal is not a secure-erasure guarantee. Device-side synthetic acceptance runs in the disposable hosted runtime fixture. No claim of actual user conversation support until UI, access controls and release gates are qualified.

The personal conversations preview is reachable from Home. Explicit confirmation is required to create or rename a title and remove the selected conversation. Existing completed exchanges can be read; no live assistant or completed-turn save call site is enabled. Draft title and selected detail are volatile; only the library page flag is restored on recreation. Synthetic data only; no account admission or secure erasure claim.

### Completed-turn save review foundation

One CompletedTurnSave gate per volatile LocalTurnSession binds a completed response to an explicitly selected conversation ID and revision. Preparing never writes. Confirming the exact current review calls the revision-checked store once; cancellation, replaced/stale reviews, incomplete turns and invalid storage bounds are rejected. A failed write attempt is not silently retried. This is a source controller with synthetic JVM and device fixtures, not an enabled assistant UI save action, durable idempotency protocol, provider/account attestation or real model connection. Callers must manage review lifecycle and account ownership separately.

The reusable Compose review dialog shows the exact selected destination, full prompt and completed response before invoking the gate. Dismissal revokes only its own review; a failed confirmation is not automatically retried. The component has a synthetic in-memory test-APK-only UI harness; it is not enabled in the ordinary application until a qualified response source and account boundary exist. No mock replies are exposed by normal app navigation.

The optional AssistantSaveBinding ties the reusable pane to one caller-selected conversation ID and revision-aware read/write callbacks. It reads the destination only when the user requests review, never automatically persists responses, and cannot save incomplete or already attempted turns. Replacing the binding disposes the prior session/review. The original volatile-only pane remains supported. The combined synthetic test fixture is confined to the instrumentation APK; normal app navigation does not enable a provider or save binding. Caller authorization and production off-main storage I/O remain required.

### Save-flow storage dispatch

Selected destination reads and confirmed writes are dispatched to Dispatchers.IO, with loading/saving state and disabled duplicate controls. A brief reservation validates the exact review under the gate/session monitors; database callbacks run after releasing both monitors. Concurrent confirmation reports in progress without another write. Once reserved, leaving or recreating the view is not a guarantee that a database transaction was cancelled: reopen the selected conversation to verify an unknown outcome. No automatic retry or durable idempotency. Callers must provide thread-safe storage lifetime and account authorization; real database integration and runtime/rotation qualification remain required.

The combined assistant-save instrumentation now requires the exact prior disposable Synthetic B fixture before creating a new test destination. It exercises real SQLite read/append callbacks on the I/O dispatcher, verifies no committed pair before explicit confirmation or after cancellation, reopens a separate helper to verify the persisted pair and revision, and removes only its own test row. The pre-existing synthetic reference record must remain unchanged. No live provider or user-data migration is exercised.

### Optional durable save receipts (storage foundation)

Conversation schema version 2 adds a receipt table referencing saved turns with cascading deletion. Version 1 migrates additively inside SQLiteOpenHelper's transaction, preserving existing IDs, revisions and text. Unknown upgrades and downgrades fail closed. A caller may supply a canonical random UUID v4 with one explicitly confirmed write; the receipt and saved pair commit in the same transaction. Scoped read-only lookup returns the original turn ID and committed revision. Duplicate receipt writes fail and roll back, including across conversations. A missing receipt is not proof a write did not occur (it may be in flight or the record may have been deleted). No automatic retry, receipt enumeration, prompt duplication or new network permission. Existing append callers remain supported. Receipt ownership, client retention across process death, authorization and visible recovery remain unimplemented; this storage foundation is not yet wired to the assistant gate. The disposable Android fixture exercises actual v1-to-v2 migration, scoped lookup, duplicate rollback and cascade removal.

### Restart recovery record (unreleased storage foundation)

The not-yet-admitted schema v2 also creates save_attempts. The optional appendRecoverable API is called only after explicit approval. It validates input and selected revision, commits only a random receipt ID, destination ID and expected revision, then attempts the revision-checked receipt-backed save once. No prompt or response is written in the recovery journal. At most eight records per conversation (256 across the current library bound); full recovery history blocks this optional path rather than dropping unknown records. Conversation-scoped read-only inspection returns positive commit evidence or unknown, and only explicit acknowledgment of a committed receipt removes its journal entry without deleting the exchange. Conversation deletion cascades all its recovery metadata. No automatic replay, permanent dedup after deletion, unknown-outcome dismiss workflow, normal-app call site, account authorization or real process-kill qualification. The receipt/journal schema is still a single unpublished v2 candidate; no intermediate v2 version is admitted or migrated. Android fixtures extend the legacy migration and receipt checks with bounded unknown records, no-write rollback, reopen/acknowledgment and unrelated-conversation preservation.

## Conversation-first shell and local connection configuration candidate

The conversation-first Home candidate moves personal history, drafts, projects
and connection configuration into an explicit Material navigation drawer.
The welcome and integrated composer use a continuous canvas; the composer
occupies the bottom when content fits and stays in one composition during
editing and IME changes. The project picker is still isolated from the editor.
The original app mark is used in the compact toolbar and the navigation bars
follow the active appearance. Existing reviewed saves, discard, project
selection and personal-history draft preservation are retained.

Models and connections is available for Personal and from saved project
settings. The additive app-private MCP database stores only bounded synthetic
HTTPS definitions, with independent scope revisions, explicit add/remove
review, a 32-definition scope limit and cross-scope rejection. Definitions
are not live connections, tool discoveries, grants or synchronization. Do
not enter credentials in URLs or labels. This follows the existing
`docs/WEB-SEARCH-AND-MCP.md` metadata constraints; authenticated accounts and
Mesh admission remain separate.

OpenRouter credential-storage qualification accepts only explicitly synthetic
`gcai-test-` fixtures, rejects real provider keys, masks input, requests a
secure dialog window, and uses a scope-specific Android Keystore AES-GCM key,
authenticated scope binding and atomic ciphertext in the no-backup directory.
The UI reports status without revealing a stored value. Replacement and
revocation remain explicit; deletion is not a general secure-erasure claim.
No new permission, endpoint contact, model selection or inference is added.
This is not qualified custody of actual credentials. The app remains
synthetic-only; do not enter a real key. Runtime verification, key recovery,
Identity, consent and provider transport must be qualified before real-key
admission. The connected implementation should use the documented OpenRouter
HTTPS bearer authentication and explicit model selection, with no automatic
fallback or tool grant.

Source build/test evidence does not establish physical-device, accessibility
or visual fidelity acceptance. Keep the existing package, version, signing,
backup and permission contracts. Roll back through a protected source revert;
do not clear app data. Additive metadata and encrypted fixture records remain
on disk and are ignored by older code; do not downgrade an installed APK.
