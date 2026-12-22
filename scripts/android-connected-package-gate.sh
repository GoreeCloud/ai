#!/usr/bin/env bash
# Checks built bytes; no device, credentials, provider call, or publication.
set -euo pipefail
: "${ANDROID_HOME:?}"
cd "$(dirname "$0")/.."
ordinary=android/app/build/outputs/apk/debug/app-debug.apk
candidate=android/app/build/outputs/apk/connectedCandidate/app-connectedCandidate.apk
for apk in "$ordinary" "$candidate"; do
  test -s "$apk"
  "$ANDROID_HOME/build-tools/36.0.0/apksigner" verify "$apk"
done
tmp=$(mktemp -d)
trap 'rm -f "$tmp/ordinary.xml" "$tmp/candidate.xml"; rmdir "$tmp"' EXIT
"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print "$ordinary" > "$tmp/ordinary.xml"
"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print "$candidate" > "$tmp/candidate.xml"
python3 - "$tmp/ordinary.xml" "$tmp/candidate.xml" <<'PY_MANIFEST'
import sys
from xml.etree import ElementTree as ET
a = "{http://schemas.android.com/apk/res/android}"
for path, connected in zip(sys.argv[1:], (False, True)):
    manifest = ET.parse(path).getroot()
    package = "com.goreecloud.ai.preview" + (".connected" if connected else "")
    guard = package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    assert manifest.get("package") == package
    requested = [n.get(a+"name") for n in manifest if n.tag.startswith("uses-permission")]
    assert sorted(requested) == sorted([guard]+(["android.permission.INTERNET"] if connected else [])), requested
    declared = manifest.findall("permission")
    assert len(declared)==1 and declared[0].get(a+"name")==guard
    assert declared[0].get(a+"protectionLevel") in ("signature","0x2","0x00000002","2")
    app = manifest.find("application")
    assert app is not None and app.get(a+"allowBackup")=="false"
    assert app.get(a+"usesCleartextTraffic")=="false"
    activities = {n.get(a+"name"):n for n in app.findall("activity")}
    chat = activities.get("com.goreecloud.ai.preview.ConnectedChatActivity")
    mcp = activities.get("com.goreecloud.ai.preview.McpInventoryActivity")
    if connected:
        assert app.get(a+"debuggable", "false") == "false"
        assert chat is not None and chat.get(a+"exported")=="false" and not chat.findall("intent-filter")
        assert mcp is not None and mcp.get(a+"exported")=="false" and not mcp.findall("intent-filter")
    else:
        assert chat is None and mcp is None
    print("PASS:", package, "exact permission and internal activity boundary")
PY_MANIFEST
