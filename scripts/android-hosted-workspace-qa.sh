#!/usr/bin/env bash
# Fresh GitHub-hosted VM only. Never target existing or physical devices.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted &&
   "${GC_HOSTED_ANDROID_QA_ACK:-}" == ephemeral-github-runner-only ]]
: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}"
cd "$(dirname "$0")/.."
adb="$ANDROID_HOME/platform-tools/adb"
emu="$ANDROID_HOME/emulator/emulator"
mode="${1:-fresh}"
case "$mode" in
  fresh) serial=emulator-5556; avd=GoreeCloud_AI_QA_API36 ;;
  upgrade) serial=emulator-5558; avd=GoreeCloud_AI_Upgrade_API36 ;;
  *) echo "Unknown fixture mode"; exit 2 ;;
esac
pkg=com.goreecloud.ai.preview
apk=android/app/build/outputs/apk/debug/app-debug.apk
test_apk=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
out="$RUNNER_TEMP/gcai-android-runtime-evidence"
if [[ "$mode" == upgrade ]]; then out="$RUNNER_TEMP/gcai-android-upgrade-evidence"; fi
mkdir -m 700 "$out"
test -s "$apk"; test -s "$test_apk"
"$adb" start-server
[[ -z "$("$adb" devices | tail -n +2 | tr -d '[:space:]')" ]]
export ANDROID_AVD_HOME="$RUNNER_TEMP/gcai-android-$mode-avds"
mkdir -m 700 "$ANDROID_AVD_HOME"
printf 'no\n' | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" create avd -n "$avd" -k 'system-images;android-36;default;x86_64'
"$emu" -avd "$avd" -port "${serial#emulator-}" -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu software -memory 2048 -cores 2 > "$out/emulator.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true' EXIT
booted=false
for attempt in $(seq 1 90); do
  kill -0 "$pid"
  if [[ "$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then booted=true; break; fi
  sleep 3
done
[[ "$booted" == true ]]
[[ "$("$adb" -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$("$adb" -s "$serial" emu avd name | head -1 | tr -d '\r')" == "$avd" ]]
[[ -z "$("$adb" -s "$serial" shell pm list packages "$pkg" | tr -d '\r')" ]]
if [[ "$mode" == upgrade ]]; then
  : "${GC_UPGRADE_BASELINE_APK:?}"
  baseline="$GC_UPGRADE_BASELINE_APK"
  test -s "$baseline"
  tools="$ANDROID_HOME/build-tools/36.0.0"
  "$tools/aapt" dump badging "$baseline" > "$out/baseline-badging.txt"
  "$tools/aapt" dump badging "$apk" > "$out/candidate-badging.txt"
  grep -F "package: name='com.goreecloud.ai.preview' versionCode='5' versionName='0.1.4-dev'" "$out/baseline-badging.txt"
  grep -F "package: name='com.goreecloud.ai.preview' versionCode='6' versionName='0.1.5-dev'" "$out/candidate-badging.txt"
  for f in "$baseline" "$apk" "$test_apk"; do
    "$tools/apksigner" verify --print-certs "$f" | grep -F 'certificate SHA-256 digest:'
  done > "$out/signers.txt"
  [[ "$(wc -l < "$out/signers.txt")" == 3 ]]
  [[ "$(sort -u "$out/signers.txt" | wc -l)" == 1 ]]
  sha256sum "$baseline" "$apk" "$test_apk" > "$out/apk-sha256.txt"
  installed_hash() {
    local installed
    installed="$("$adb" -s "$serial" shell pm path "$pkg" | tr -d '\r')"
    [[ "$installed" =~ ^package:/data/app/[a-zA-Z0-9_~./=+-]+/base\.apk$ ]]
    "$adb" -s "$serial" shell sha256sum "${installed#package:}" | cut -d' ' -f1
  }
  verify_upgrade_test() {
    local method="$1"
    "$adb" -s "$serial" shell am instrument -w -r \
      -e class "$pkg.WorkspaceUpgradeTest#$method" \
      -e gcUpgradeFixture disposable-build5-to-build6 \
      "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/$method.txt"
    grep -F 'OK (1 test)' "$out/$method.txt"
    if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/$method.txt"; then exit 1; fi
  }
  "$adb" -s "$serial" install "$baseline"
  [[ "$(installed_hash)" == "$(sha256sum "$baseline" | cut -d' ' -f1)" ]]
  "$adb" -s "$serial" install "$test_apk"
  verify_upgrade_test seedBuild5
  "$adb" -s "$serial" shell am force-stop "$pkg"
  "$adb" -s "$serial" install -r "$apk" | tee "$out/upgrade-install.txt"
  grep -Fx Success "$out/upgrade-install.txt"
  [[ "$(installed_hash)" == "$(sha256sum "$apk" | cut -d' ' -f1)" ]]
  verify_upgrade_test verifyBuild6
  "$adb" -s "$serial" shell am force-stop "$pkg"
  "$adb" -s "$serial" shell am start -W -n "$pkg/.MainActivity" | tee "$out/upgrade-launch.txt"
  grep -F 'Status: ok' "$out/upgrade-launch.txt"
  export QA_ADB="$adb" QA_SERIAL="$serial"
  python3 - <<'PY_UPGRADE'
import os, subprocess, time, xml.etree.ElementTree as ET
adb=[os.environ["QA_ADB"],"-s",os.environ["QA_SERIAL"]]
remote="/sdcard/gcai-upgrade-qa.xml"
for _ in range(10):
    try:
        subprocess.check_output(adb+["shell","uiautomator","dump",remote],timeout=30)
        nodes=ET.fromstring(subprocess.check_output(adb+["exec-out","cat",remote],timeout=30))
        app_nodes=[n for n in nodes.iter("node") if n.get("package")=="com.goreecloud.ai.preview"]
        labels=[n.get("text","") for n in app_nodes]
        nav=next((n for n in app_nodes if n.get("text")=="Projects"),None)
        if nav is not None:
            import re
            x1,y1,x2,y2=map(int,re.findall(r"\d+",nav.get("bounds","")))
            subprocess.check_output(adb+["shell","input","tap",str((x1+x2)//2),str((y1+y2)//2)],timeout=30)
            time.sleep(1)
            continue
        assert any("Upgrade Alpha" in x for x in labels) and any("Upgrade Beta" in x for x in labels)
        break
    except (AssertionError,subprocess.SubprocessError,ET.ParseError):
        time.sleep(2)
else:
    raise SystemExit("Upgraded workspace labels not visible")
print("PASS: same-signer normal upgrade retains both project records, settings and drafts")
PY_UPGRADE
  "$adb" -s "$serial" exec-out screencap -p > "$out/upgraded-workspace.png"
  exit 0
fi
"$adb" -s "$serial" install "$apk"
"$adb" -s "$serial" install "$test_apk"
expected="$(sha256sum "$apk" | cut -d' ' -f1)"
installed="$("$adb" -s "$serial" shell pm path "$pkg" | tr -d '\r')"
[[ "$installed" =~ ^package:/data/app/[a-zA-Z0-9_~./=+-]+/base\.apk$ ]]
[[ "$("$adb" -s "$serial" shell sha256sum "${installed#package:}" | cut -d' ' -f1)" == "$expected" ]]
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.WorkspaceRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/instrumentation.txt"
grep -F 'OK (1 test)' "$out/instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/instrumentation.txt"; then
  echo 'Instrumentation reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am force-stop "$pkg"
"$adb" -s "$serial" shell am start -W -n "$pkg/.MainActivity" | tee "$out/launch.txt"
grep -F 'Status: ok' "$out/launch.txt"
export QA_ADB="$adb" QA_SERIAL="$serial" QA_OUT="$out"
python3 - <<'PY_UI'
import os, re, subprocess, time, xml.etree.ElementTree as ET
from pathlib import Path
adb=[os.environ["QA_ADB"],"-s",os.environ["QA_SERIAL"]]
pkg="com.goreecloud.ai.preview"
remote="/sdcard/gcai-runtime-qa.xml"
def call(*args):
    return subprocess.check_output(adb+list(args),timeout=30)
for _ in range(10):
    try:
        rows=[r for r in call("shell","dumpsys","activity","activities").decode().splitlines() if "topResumedActivity=" in r]
        assert any(pkg+"/" in r and "MainActivity" in r for r in rows)
        call("shell","uiautomator","dump",remote)
        tree=ET.fromstring(call("exec-out","cat",remote))
        app_nodes=[n for n in tree.iter("node") if n.get("package")==pkg]
        labels=[n.get("text","") for n in app_nodes]
        nav=next((n for n in app_nodes if n.get("text")=="Projects"),None)
        if nav is not None:
            assert any("What would you like to work on?" in x for x in labels)
            assert any("Offline preview" in x for x in labels)
            Path(os.environ["QA_OUT"],"home-screen.png").write_bytes(call("exec-out","screencap","-p"))
            x1,y1,x2,y2=map(int,re.findall(r"\d+",nav.get("bounds","")))
            call("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
            time.sleep(1)
            continue
        assert any("GoreeCloud AI" in x for x in labels)
        assert any("QA Alpha" in x for x in labels) and any("QA Beta" in x for x in labels)
        break
    except (AssertionError,subprocess.SubprocessError,ET.ParseError):
        time.sleep(2)
else:
    raise SystemExit("Fresh Compose launch or persisted fixture projects not verified")
print("PASS: real SQLite persistence, fresh Android launch and both project labels")
def workspace_nodes():
    call("shell","uiautomator","dump",remote)
    return [n for n in ET.fromstring(call("exec-out","cat",remote)).iter("node")
            if n.get("package")==pkg]

def wait_node(predicate, description, swipe=None):
    for _ in range(8):
        try:
            node=next((n for n in workspace_nodes() if predicate(n)),None)
            if node is not None:
                return node
            if swipe:
                call("shell","input","swipe",*swipe)
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    # This disposable fixture contains only synthetic data. Capture the actual
    # accessibility tree on failure rather than guessing at selector semantics.
    try:
        call("shell","uiautomator","dump",remote)
        Path(os.environ["QA_OUT"],"failed-ui.xml").write_bytes(call("exec-out","cat",remote))
        Path(os.environ["QA_OUT"],"failed-ui.png").write_bytes(call("exec-out","screencap","-p"))
    except (subprocess.SubprocessError, OSError):
        pass
    raise SystemExit("Workspace UI not verified: "+description)

def tap(node):
    x1,y1,x2,y2=map(int,re.findall(r"\d+",node.get("bounds","")))
    assert x2>x1 and y2>y1
    call("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))

size=call("shell","wm","size").decode().strip().splitlines()[-1]
width,height=map(int,re.search(r"(\d+)x(\d+)$",size).groups())
down=(str(width//2),str(height*3//4),str(width//2),str(height*2//5),"350")
up=(down[0],down[3],down[2],down[1],down[4])

tap(wait_node(lambda n:n.get("class")=="android.widget.EditText",
              "project filter field"))
call("shell","input","text","NoSuchProject")
wait_node(lambda n:n.get("text")=="No matching projects.","filtered empty result",down)
tap(wait_node(lambda n:n.get("text")=="Clear filter","clear filter control",up))
wait_node(lambda n:n.get("text","").startswith("QA Alpha"),"clear restores first project",down)
print("PASS: project name filter and clear restore project list")
tap(wait_node(lambda n:n.get("text","").startswith("QA Beta"),"open fixture project"))
tap(wait_node(lambda n:n.get("text")=="Copy to draft editor","copy action",down))
wait_node(lambda n:n.get("class")=="android.widget.EditText" and
          "Synthetic Beta draft" in n.get("text",""),"saved draft copied into editor",up)
print("PASS: saved draft copied into editable composer")

def draft_field_contains_seed(n):
    return n.get("class")=="android.widget.EditText" and "Synthetic Beta draft" in n.get("text","")

def open_clear_editor_dialog():
    tap(wait_node(lambda n:n.get("text")=="Clear draft editor","clear editor action",down))
    wait_node(lambda n:n.get("text")=="Clear the draft editor?","clear editor confirmation")

open_clear_editor_dialog()
tap(wait_node(lambda n:n.get("text")=="Cancel","cancel clear"))
wait_node(draft_field_contains_seed,"cancel preserves editor text",up)
open_clear_editor_dialog()
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm clear"))
wait_node(lambda n:n.get("class")=="android.widget.EditText" and
          not draft_field_contains_seed(n),"confirmed clear empties editor",up)
tap(wait_node(lambda n:n.get("text")=="Copy to draft editor","saved draft survives clear",down))
wait_node(draft_field_contains_seed,"saved draft still copies after clearing",up)
print("PASS: cancel preserves editor text and confirmed clear preserves saved draft")
tap(wait_node(lambda n:n.get("text")=="Edit saved draft","edit saved draft action",down))
wait_node(lambda n:n.get("text")=="Editing a saved draft","edit mode banner",up)
wait_node(lambda n:n.get("text")=="No unsaved changes",
          "unchanged edit state",down)
def draft_save_control(n):
    return n.get("resource-id","").split("/")[-1]=="draft-save-action"
disabled=wait_node(lambda n:draft_save_control(n) and n.get("enabled")=="false",
                   "unchanged draft cannot be resaved",down)
tap(disabled)
wait_node(lambda n:draft_save_control(n) and n.get("enabled")=="false",
          "disabled update remains disabled after tap")
assert not any(n.get("text")=="Update saved draft?" for n in workspace_nodes()), "Disabled update opened confirmation"
tap(wait_node(draft_field_contains_seed,"saved text prefilled for edit",up))
call("shell","input","keyevent","KEYCODE_MOVE_END")
call("shell","input","text","%sedited")
wait_node(lambda n:n.get("class")=="android.widget.EditText" and
          "Synthetic Beta draft edited" in n.get("text",""),"updated safety fixture in editor",up)
tap(wait_node(lambda n:draft_save_control(n) and n.get("enabled")=="true","enabled update action",down))
wait_node(lambda n:n.get("text")=="Update saved draft?","update confirmation")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm update"))
wait_node(lambda n:n.get("text")=="Synthetic Beta draft edited" and
          n.get("class")!="android.widget.EditText","updated saved row",down)
print("PASS: saved draft edited in place through the local composer")
tap(wait_node(lambda n:n.get("text")=="Filter saved drafts","saved draft filter field",up))
call("shell","input","text","NoSuchDraft")
wait_node(lambda n:n.get("text")=="No matching saved drafts.","empty saved draft filter results",down)
tap(wait_node(lambda n:n.get("text")=="Clear draft filter","clear draft filter action",up))
wait_node(lambda n:n.get("text")=="Synthetic Beta draft edited" and
          n.get("class")!="android.widget.EditText","clear reveals saved draft again",down)
print("PASS: saved draft filter and clear restore the saved row")
tap(wait_node(lambda n:n.get("text")=="Edit saved draft","reopen saved draft",down))
tap(wait_node(lambda n:n.get("text")=="All projects","leave unchanged edit",up))
wait_node(lambda n:n.get("text")=="Your local projects","unchanged edit exits without a discard dialog",up)
print("PASS: unchanged edit disables update and exits without discarding")
tap(wait_node(lambda n:n.get("text")=="Home","return to landing",up))
wait_node(lambda n:n.get("text")=="New conversation draft","conversation landing",down)
def tagged(n, tag): return n.get("resource-id","").split("/")[-1]==tag
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"explicit destination selector",down))
tap(wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
              "destination project filter",down))
call("shell","input","text","NoSuchDestination")
wait_node(lambda n:n.get("text")=="No matching destination projects.",
          "unmatched destination",down)
assert not any(n.get("resource-id","").split("/")[-1].startswith("home-destination-option-")
               for n in workspace_nodes()), "Unexpected selectable destination"
tap(wait_node(lambda n:tagged(n,"home-clear-destination-filter"),
              "clear unmatched destination filter",up))
def destination(n, name):
    return (n.get("resource-id","").split("/")[-1].startswith("home-destination-option-") and
            n.get("clickable")=="true" and
            any(child.get("text")==name for child in n.iter("node")))
wait_node(lambda n:destination(n,"QA Alpha"),"clear restores first destination",down)
wait_node(lambda n:destination(n,"QA Beta"),"clear restores second destination",down)
tap(wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
              "filter remains reachable after clear",up))
call("shell","input","text","aLpHa")
print("PASS: clear destination filter restores both options without selecting one")
alpha=wait_node(lambda n:destination(n,"QA Alpha"),
                "mixed-case search reveals the matching destination",down)
assert not any(destination(n,"QA Beta") for n in workspace_nodes())
tap(alpha)
print("PASS: home destination search narrows choices before explicit selection")
tap(wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText","landing composer",down))
call("shell","input","text","Landing%ssynthetic%sdraft")
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reopen picker with pending draft",down))
wait_node(lambda n:tagged(n,"home-close-destination-picker"),"explicit close project picker",down)
picker_nodes=workspace_nodes()
assert any(tagged(n,"home-destination-filter") for n in picker_nodes)
assert any(n.get("text")=="Your draft text is kept while you choose." for n in picker_nodes)
assert not any(tagged(n,"home-draft-editor") or tagged(n,"home-save-draft") for n in picker_nodes)
Path(os.environ["QA_OUT"],"focused-destination-picker.png").write_bytes(call("exec-out","screencap","-p"))
call("shell","input","keyevent","KEYCODE_BACK")
time.sleep(.5)
assert not any(tagged(n,"home-close-destination-picker") for n in workspace_nodes())
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reopen picker after Android Back",up))
tap(wait_node(lambda n:tagged(n,"home-close-destination-picker"),"close picker explicitly",down))
wait_node(lambda n:tagged(n,"home-draft-editor") and "Landing synthetic draft" in n.get("text",""),
          "both dismiss paths preserve draft text",up)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true",
          "dismissal preserves explicitly selected destination",down)
print("PASS: dismissing destination picker preserves the draft and selected project")
tap(wait_node(lambda n:tagged(n,"home-clear-project"),"clear destination without discarding text",down))
wait_node(lambda n:tagged(n,"home-draft-editor") and "Landing synthetic draft" in n.get("text",""),
          "clear project preserves the home draft",up)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="false",
          "saving disabled until explicit destination chosen",down)
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reselect project after clear",up))
tap(wait_node(lambda n:destination(n,"QA Alpha"),"select destination for preserved text",down))
print("PASS: clearing the home destination preserves text and blocks save until reselected")
tap(wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true","save landing draft",down))
wait_node(lambda n:n.get("text")=="Save local draft?","landing save confirmation")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm landing save"))
wait_node(lambda n:n.get("text")=="Landing synthetic draft" and n.get("class")!="android.widget.EditText","saved landing draft in selected project",down)
print("PASS: conversation home saves a draft in its explicitly selected project")
tap(wait_node(lambda n:n.get("text")=="Project settings","open visual project settings",up))
wait_node(lambda n:tagged(n,"appearance-glyph-folder") and n.get("content-desc")=="Folder icon","visual glyph grid",down)
def selected_appearance(tag, label, description, swipe=None):
    try:
        return wait_node(lambda n:tagged(n,tag) and n.get("content-desc")==label and
                         (n.get("selected")=="true" or n.get("checked")=="true"),description,swipe)
    except SystemExit:
        try:
            call("shell","uiautomator","dump",remote)
            Path(os.environ["QA_OUT"],"appearance-selection-failure.xml").write_bytes(call("exec-out","cat",remote))
            Path(os.environ["QA_OUT"],"appearance-selection-failure.png").write_bytes(call("exec-out","screencap","-p"))
        except (OSError,subprocess.SubprocessError):
            pass
        raise
tap(wait_node(lambda n:tagged(n,"appearance-glyph-code") and n.get("clickable")=="true",
              "select visual code glyph",up))
selected_appearance("appearance-glyph-code","Code icon","selected code glyph semantics")
wait_node(lambda n:tagged(n,"appearance-glyph-brain") and n.get("checked")=="false" and n.get("selected")=="false","previous glyph deselected")
Path(os.environ["QA_OUT"],"visual-glyph-picker.png").write_bytes(call("exec-out","screencap","-p"))
tap(wait_node(lambda n:tagged(n,"appearance-color-teal") and n.get("clickable")=="true","select visual teal color",down))
selected_appearance("appearance-color-teal","Teal color","selected color semantics")
Path(os.environ["QA_OUT"],"visual-color-picker.png").write_bytes(call("exec-out","screencap","-p"))
tap(wait_node(lambda n:tagged(n,"project-settings-save") and n.get("enabled")=="true","persistent settings action"))
wait_node(lambda n:n.get("text")=="Save this project's settings?","appearance save confirmation")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm appearance save"))
wait_node(lambda n:n.get("text")=="QA Alpha","return to saved project",up)
tap(wait_node(lambda n:n.get("text")=="Project settings","reopen visual settings",up))
selected_appearance("appearance-glyph-code","Code icon","persisted code glyph",down)
selected_appearance("appearance-color-teal","Teal color","persisted teal color",down)
print("PASS: graphical appearance selection persists after reopening settings")
# Visual evidence only: the entire script is admitted solely on a fresh
# GitHub-hosted emulator. Never run these configuration changes on a phone.
# Preserve the existing interaction assertions and add representative renders.
def capture_review(name, required):
    nodes=workspace_nodes()
    for tag in required:
        matches=[n for n in nodes if tagged(n,tag)]
        assert matches, "Missing visible control: "+tag
        x1,y1,x2,y2=map(int,re.findall(r"\d+",matches[0].get("bounds","")))
        assert 0<=x1<x2<=width and 0<=y1<y2<=height, (tag, matches[0].get("bounds"))
    image=call("exec-out","screencap","-p")
    assert image[:8]==b"\x89PNG\r\n\x1a\n"
    import struct
    assert struct.unpack(">II",image[16:24])==(width,height)
    target=Path(os.environ["QA_OUT"])
    (target/(name+".png")).write_bytes(image)
    (target/(name+".xml")).write_bytes(call("exec-out","cat",remote))

# QA Alpha was seeded with an explicit dark theme. Change it to System
# through the real settings UI so all review states inherit the test mode.
tap(wait_node(lambda n:n.get("text")=="System","system appearance selection",down))
tap(wait_node(lambda n:tagged(n,"project-settings-save") and n.get("enabled")=="true",
              "save system appearance"))
wait_node(lambda n:n.get("text")=="Save this project's settings?","system appearance confirmation")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm system appearance"))
wait_node(lambda n:n.get("text")=="QA Alpha","return to project after theme save",up)
original_font=call("shell","settings","get","system","font_scale").decode().strip()
# System appearance is intentionally selected only on the synthetic fixture.
# Its entire AVD is destroyed by the parent script on exit.
try:
    for mode,scale in (("light","1.0"),("dark","1.0"),("light-large-text","1.5")):
        night="yes" if mode=="dark" else "no"
        call("shell","cmd","uimode","night",night)
        receipt=call("shell","cmd","uimode","night")
        assert receipt.decode().strip().endswith(night), receipt
        (Path(os.environ["QA_OUT"])/(mode+"-night-mode.txt")).write_bytes(receipt)
        call("shell","settings","put","system","font_scale",scale)
        assert float(call("shell","settings","get","system","font_scale").decode().strip())==float(scale)
        call("shell","am","force-stop",pkg)
        launch=call("shell","am","start","-W","-n",pkg+"/.MainActivity").decode()
        assert "Status: ok" in launch, launch
        wait_node(lambda n:tagged(n,"open-projects"),mode+" home navigation",up)
        capture_review(mode+"-home",["open-projects"])
        if scale=="1.0":
            assert any(tagged(n,"home-draft-editor") for n in workspace_nodes()), "Composer not in first viewport"
        wait_node(lambda n:tagged(n,"home-draft-editor"),mode+" composer reachable",down)
        capture_review(mode+"-composer",["home-draft-editor"])
        # Capture the expanded picker without invoking the keyboard or
        # changing the selected destination. Use synthetic project names only.
        tap(wait_node(lambda n:tagged(n,"home-draft-project"),
                      mode+" expand destination picker",down))
        picker_filter=wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
                                mode+" destination filter in view without scrolling")
        first_choice=wait_node(lambda n:destination(n,"QA Alpha"),mode+" first destination in view without scrolling")
        # This 320x640 three-button fixture reserves the final 32 px for the OS bar.
        if (width,height)==(320,640):
            for node in (picker_filter,first_choice):
                assert int(re.findall(r"\d+",node.get("bounds",""))[-1])<=height-32, node.attrib
        capture_review(mode+"-destination-picker",["home-destination-filter"])
        tap(wait_node(lambda n:tagged(n,"home-close-destination-picker"),
                      mode+" close destination picker",up))
        wait_node(lambda n:tagged(n,"home-draft-project"),mode+" destination selector restored",up)
        assert not any(tagged(n,"home-destination-filter") for n in workspace_nodes()), "Picker did not close"
        tap(wait_node(lambda n:tagged(n,"open-projects"),mode+" projects navigation",up))
        wait_node(lambda n:n.get("text")=="Your local projects",mode+" project list")
        tap(wait_node(lambda n:n.get("text","").startswith("QA Alpha"),mode+" open fixture project",down))
        tap(wait_node(lambda n:n.get("text")=="Project settings",mode+" settings navigation",up))
        wait_node(lambda n:tagged(n,"project-settings-save"),mode+" settings action reachable")
        capture_review(mode+"-settings",["project-settings-save"])
        selected_appearance("appearance-glyph-code","Code icon",mode+" persisted icon reachable",down)
        capture_review(mode+"-glyphs",["appearance-glyph-code"])
        selected_appearance("appearance-color-teal","Teal color",mode+" persisted color reachable",down)
        capture_review(mode+"-colors",["appearance-color-teal"])
        print("PASS: "+mode+" visual capture and control reachability")
finally:
    if original_font=="null":
        call("shell","settings","delete","system","font_scale")
    else:
        call("shell","settings","put","system","font_scale",original_font)
    call("shell","cmd","uimode","night","no")

PY_UI
"$adb" -s "$serial" exec-out screencap -p > "$out/compose-workspace.png"
printf '%s\n' "$expected" > "$out/installed-apk-sha256.txt"
