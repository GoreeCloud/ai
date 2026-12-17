# Native Android development preview

Internal document revision: rev.2. Last edited: 2026-12-17.

Platform priority: Android, web, Linux. This is a clean-slate native Android
SDK Java implementation in `android/`, not an import of the retired client.
Application ID `com.goreecloud.ai.preview` deliberately avoids the historical
production package. Version 0.1.0-dev, min API 26, target/compile API 36.

## Current behavior

Create local projects, edit independent name, description, instructions,
model preference, glyph label, RGB accent and system/light/dark theme, and
explicitly save/read/remove conversation drafts. SQLite is app-private and
project-scoped; settings use revision-checked updates. Android backup and
device transfer are excluded. Input and record counts are bounded. No
Internet permission or provider routes, credentials, real AI replies, sync,
MCP execution, account authentication or cloud fallback. Only synthetic test
data until encryption, authentication and recovery are qualified. Glyphs are
labels in this initial slice, not the desktop graphical catalog. Unsaved text
can be lost on system activity recreation/back navigation. No migration of
legacy state or production installation.

## Build and validation

Use a reviewed JDK 21, Gradle 8.13, Android Gradle Plugin 8.13.2,
SDK 36 and build tools 36.0.0. Native SDK widgets, no third-party runtime
dependencies; JUnit 4.13.2 for host tests only. Build plugin dependency graph
and SDK provenance/vulnerability qualification remain open for release.
From the Android directory:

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
foreground; Android 13 and newer receive a monochrome layer for launcher
color theming. All foreground geometry stays inside the adaptive safe area.
The app ID, permissions, storage, and runtime behavior are unchanged. Verify
circle, squircle and rounded-square masks, themed icons, and launcher
recognition at small sizes on API 26 and API 33+ devices before promotion.
Rollback through a protected revert of the icon resource changes; no data
migration is necessary. This is original vector source, not a licensed
third-party asset or evidence of qualified GoreeCloud UI integration.
