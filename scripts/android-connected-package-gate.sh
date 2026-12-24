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
# Only the connected package contains InteractiveUI, for 64-bit phones and aligned for 16 KiB pages.
if unzip -Z1 "$ordinary" | grep -F interactiveui; then echo 'InteractiveUI in the ordinary package'; exit 1; fi
test "$(unzip -Z1 "$candidate" 'lib/*' | grep -F interactiveui | sort | tr '\n' ' ')" = 'lib/arm64-v8a/libinteractiveui.so lib/x86_64/libinteractiveui.so '
if unzip -Z1 "$candidate" 'lib/*' | grep -vE '^lib/(arm64-v8a|x86_64)/'; then echo 'Unexpected processor type'; exit 1; fi
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 "$candidate"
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
    assert sorted(requested) == sorted([guard]+(["android.permission." + n for n in
        ("INTERNET","FOREGROUND_SERVICE","POST_NOTIFICATIONS")] if connected else [])), requested
    declared = manifest.findall("permission")
    assert len(declared)==1 and declared[0].get(a+"name")==guard
    assert declared[0].get(a+"protectionLevel") in ("signature","0x2","0x00000002","2")
    app = manifest.find("application")
    assert app is not None and app.get(a+"allowBackup")=="false"
    assert app.get(a+"usesCleartextTraffic")=="false"
    services = app.findall("service")
    if connected:
        # One private service, limited by Android to short work.
        assert len(services)==1 and services[0].get(a+"name")=="com.goreecloud.ai.preview.ReplyService"
        assert services[0].get(a+"exported")=="false" and not services[0].findall("intent-filter")
        assert services[0].get(a+"foregroundServiceType") in ("shortService","0x800","2048"), services[0].attrib
    else:
        assert not services
    providers = {n.get(a+"name"):n for n in app.findall("provider")}
    assert all(n.get(a+"exported")=="false" for n in providers.values()), list(providers)
    photos = providers.get("androidx.core.content.FileProvider")
    if connected:
        # Hands the camera app one address at a time. Nothing else can ask for a file.
        assert photos is not None and photos.get(a+"authorities")==package+".photos" and photos.get(a+"grantUriPermissions")=="true"
    else:
        assert photos is None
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
