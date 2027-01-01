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
trap 'rm -f "$tmp/ordinary.xml" "$tmp/candidate.xml" "$tmp/network.txt"; rmdir "$tmp"' EXIT
# Only the connected package contains InteractiveUI, for 64-bit phones and aligned for 16 KiB pages.
if unzip -Z1 "$ordinary" | grep -F interactiveui; then echo 'InteractiveUI in the ordinary package'; exit 1; fi
if unzip -Z1 "$ordinary" | grep -E 'sherpa|assets/hey/'; then echo 'The recognizer in the ordinary package'; exit 1; fi
test "$(unzip -Z1 "$candidate" | grep -E 'sherpa|onnxruntime|assets/hey/' | sort | tr '\n' ' ')" = 'assets/hey/decoder.onnx assets/hey/encoder.onnx assets/hey/joiner.onnx assets/hey/tokens.txt lib/arm64-v8a/libsherpa-onnx-jni.so lib/x86_64/libsherpa-onnx-jni.so '
test "$(unzip -Z1 "$candidate" 'lib/*' | grep -F interactiveui | sort | tr '\n' ' ')" = 'lib/arm64-v8a/libinteractiveui.so lib/x86_64/libinteractiveui.so '
if unzip -Z1 "$candidate" 'lib/*' | grep -vE '^lib/(arm64-v8a|x86_64)/'; then echo 'Unexpected processor type'; exit 1; fi
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 "$candidate"
"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print "$ordinary" > "$tmp/ordinary.xml"
"$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print "$candidate" > "$tmp/candidate.xml"
# Nothing unencrypted leaves the phone: only its own address is exempt, and no other certificates are trusted.
# The finished package shortens file names, so the name is looked up first.
rules=$("$ANDROID_HOME/build-tools/36.0.0/aapt2" dump resources "$candidate" | grep -A1 ' xml/network$' | sed -n 's/.*(file) \([^ ]*\).*/\1/p')
test -n "$rules"
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump xmltree "$candidate" --file "$rules" > "$tmp/network.txt"
python3 - "$tmp/network.txt" <<'PY_NETWORK'
import re, sys
text = open(sys.argv[1]).read()
assert re.findall(r"E: ([a-z-]+)", text) == ["network-security-config", "base-config", "domain-config", "domain", "domain"], text
assert re.findall(r"cleartextTrafficPermitted=(\w+)", text) == ["false", "true"], text
assert re.findall(r"includeSubdomains=(\w+)", text) == ["false", "false"], text
assert re.findall(r"T: '([^']+)'", text) == ["localhost", "127.0.0.1"], text
PY_NETWORK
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
        ("INTERNET","FOREGROUND_SERVICE","POST_NOTIFICATIONS","RECEIVE_BOOT_COMPLETED","ACCESS_NETWORK_STATE","RECORD_AUDIO","FOREGROUND_SERVICE_MICROPHONE")] if connected else [])), requested
    # The app also works on a device without a microphone.
    assert all(n.get(a+"required")=="false" for n in manifest.findall("uses-feature")), [n.attrib for n in manifest.findall("uses-feature")]
    declared = manifest.findall("permission")
    assert len(declared)==1 and declared[0].get(a+"name")==guard
    assert declared[0].get(a+"protectionLevel") in ("signature","0x2","0x00000002","2")
    app = manifest.find("application")
    assert app is not None and app.get(a+"allowBackup")=="false"
    assert app.get(a+"usesCleartextTraffic")=="false"
    assert (app.get(a+"networkSecurityConfig") is not None)==connected
    services = app.findall("service")
    if connected:
        # One private service limited by Android to short work, two only Android itself may start for scheduled tasks and for keeping accounts on a server, and the four
        # of "Hey GoreeCloud": a private one that listens, two only Android's assistant part may reach, and one for speech that asks for the microphone right.
        named = {n.get(a+"name").rsplit(".",1)[1]:n for n in services}
        assert sorted(named)==["HeyAssistant","HeyListening","HeyRecognition","HeySessions","KeepJob","ReplyService","TaskJob"] and len(services)==7, list(named)
        assert all(named[n].get(a+"exported")=="false" and not named[n].findall("intent-filter") for n in ("ReplyService","TaskJob","KeepJob","HeyListening"))
        assert named["HeyListening"].get(a+"foregroundServiceType") in ("microphone","0x80","128"), named["HeyListening"].attrib
        for name, right, actions in (("HeyAssistant","android.permission.BIND_VOICE_INTERACTION",["android.service.voice.VoiceInteractionService"]),
                ("HeySessions","android.permission.BIND_VOICE_INTERACTION",[]),("HeyRecognition","android.permission.RECORD_AUDIO",["android.speech.RecognitionService"])):
            assert named[name].get(a+"permission")==right and [x.get(a+"name") for x in named[name].iter("action")]==actions, name
        assert named["ReplyService"].get(a+"foregroundServiceType") in ("shortService","0x800","2048"), named["ReplyService"].attrib
        assert all(named[n].get(a+"permission")=="android.permission.BIND_JOB_SERVICE" and named[n].get(a+"foregroundServiceType") is None for n in ("TaskJob","KeepJob"))
        # Hears only from Android: a restart, an update of this app, and changes to the clock.
        alarm = [n for n in app.findall("receiver") if n.get(a+"name")=="com.goreecloud.ai.preview.TaskAlarm"]
        assert len(alarm)==1 and alarm[0].get(a+"exported")=="false"
        assert sorted(n.get(a+"name") for n in alarm[0].iter("action"))==["android.intent.action."+n for n in ("BOOT_COMPLETED","MY_PACKAGE_REPLACED","TIMEZONE_CHANGED","TIME_SET")]
        # Three widgets, which only Android itself can reach, and nothing else that listens.
        widgets = {n.get(a+"name").rsplit(".",1)[1]:n for n in app.findall("receiver") if any(x.get(a+"name")=="android.appwidget.action.APPWIDGET_UPDATE" for x in n.iter("action"))}
        assert sorted(widgets)==["AnswerWidget","AskWidget","TodayWidget"], list(widgets)
        assert all(n.get(a+"exported")=="false" and len(list(n.iter("action")))==1 and [m.get(a+"name") for m in n.findall("meta-data")]==["android.appwidget.provider"] for n in widgets.values())
        asks = [n for n in app.findall("activity") if n.get(a+"name")=="com.goreecloud.ai.preview.AnswerWidgetActivity"]
        assert len(asks)==1 and asks[0].get(a+"exported")=="false" and [x.get(a+"name") for x in asks[0].iter("action")]==["android.appwidget.action.APPWIDGET_CONFIGURE"]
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
        hey = activities.get("com.goreecloud.ai.preview.HeyActivity")
        assert hey is not None and hey.get(a+"exported")=="false" and not hey.findall("intent-filter")
        # Other apps can open the app itself and hand over the answer of a sign-in, under the name of this package only. Nothing else.
        assert sorted(n.rsplit(".",1)[-1] for n,x in activities.items() if x.get(a+"exported")=="true")==["MainActivity","SignInBack"], sorted(activities)
        way = activities["com.goreecloud.ai.preview.SignInBack"].findall("intent-filter")
        assert len(way)==1 and [x.get(a+"name") for x in way[0].iter("action")]==["android.intent.action.VIEW"] and [dict(x.attrib) for x in way[0].iter("data")]==[{a+"scheme":package}]
    else:
        assert chat is None and mcp is None and "com.goreecloud.ai.preview.SignInBack" not in activities
    print("PASS:", package, "exact permission and internal activity boundary")
PY_MANIFEST
