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
part="${2:-all}"  # The connected walk only: all, chats or server.
[[ "$part" =~ ^(all|chats|server)$ ]]
case "$mode" in
  fresh) serial=emulator-5556; avd=GoreeCloud_AI_QA_API36 ;;
  upgrade) serial=emulator-5558; avd=GoreeCloud_AI_Upgrade_API36 ;;
  connected) serial=emulator-5560; avd=GoreeCloud_AI_Connected_API36 ;;
  *) echo "Unknown fixture mode"; exit 2 ;;
esac
pkg=com.goreecloud.ai.preview
apk=android/app/build/outputs/apk/debug/app-debug.apk
test_apk=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
out="$RUNNER_TEMP/gcai-android-runtime-evidence"
if [[ "$mode" == upgrade ]]; then out="$RUNNER_TEMP/gcai-android-upgrade-evidence"; fi
if [[ "$mode" == connected ]]; then
  pkg=com.goreecloud.ai.preview.connected
  apk=android/app/build/outputs/apk/connectedCandidate/app-connectedCandidate.apk
  seed_apk=android/app/build/outputs/apk/androidTest/connectedCandidate/app-connectedCandidate-androidTest.apk
  out="$RUNNER_TEMP/gcai-android-connected-evidence"
fi
mkdir -m 700 "$out"
test -s "$apk"; if [[ "$mode" != connected ]]; then test -s "$test_apk"; fi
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
if [[ "$mode" == connected ]]; then
  # Never grant credentials or send a provider request in CI. Only this disposable
  # emulator may be changed, and its candidate package cannot replace the ordinary APK.
  "$adb" -s "$serial" shell cmd connectivity airplane-mode enable
  [[ "$("$adb" -s "$serial" shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
  "$adb" -s "$serial" install "$apk"
  installed="$("$adb" -s "$serial" shell pm path "$pkg" | tr -d '\r')"
  [[ "$installed" =~ ^package:/data/app/[a-zA-Z0-9_~./=+-]+/base\.apk$ ]]
  [[ "$("$adb" -s "$serial" shell sha256sum "${installed#package:}" | cut -d' ' -f1)" == "$(sha256sum "$apk" | cut -d' ' -f1)" ]]
  # Synthetic chats only, through the real encrypted store, before the first launch.
  test -s "$seed_apk"
  "$adb" -s "$serial" install "$seed_apk"
  "$adb" -s "$serial" shell am instrument -w -r -e class com.goreecloud.ai.preview.ConnectedChatSeedTest \
    -e gcConnectedFixture disposable-connected-chats "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/seed.txt"
  grep -F 'OK (1 test)' "$out/seed.txt"
  if [[ "$part" != server ]]; then
  # The widgets, drawn by Android from the same views that a home screen gets, with those synthetic chats behind them.
  "$adb" -s "$serial" shell am instrument -w -r -e class com.goreecloud.ai.preview.WidgetLookTest \
    -e gcConnectedFixture disposable-connected-chats "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/widgets.txt"
  for theme in light dark large; do "$adb" -s "$serial" pull "/sdcard/Android/data/$pkg/files/widgets/$theme.png" "$out/widgets-$theme.png" || true; done
  "$adb" -s "$serial" shell rm -rf "/sdcard/Android/data/$pkg/files/widgets"
  grep -F 'OK (3 tests)' "$out/widgets.txt"
  fi
  "$adb" -s "$serial" uninstall "$pkg.test"
  "$adb" -s "$serial" shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$pkg/com.goreecloud.ai.preview.MainActivity" | tee "$out/launch.txt"
  grep -F 'Status: ok' "$out/launch.txt"
  export QA_ADB="$adb" QA_SERIAL="$serial" QA_PACKAGE="$pkg" QA_OUT="$out" QA_APK="$apk"
  python3 scripts/qa_walk_part.py "$part" <<'PY_CONNECTED'
import os, re, subprocess, time
from pathlib import Path
from xml.etree import ElementTree as ET
adb = [os.environ["QA_ADB"], "-s", os.environ["QA_SERIAL"]]
package = os.environ["QA_PACKAGE"]
remote = "/sdcard/gcai-connected-qa.xml"
def call(*args):
    return subprocess.check_output(adb + list(args), timeout=30)
def nodes():
    call("shell", "uiautomator", "dump", remote)
    raw = call("exec-out", "cat", remote)
    return [n for n in ET.fromstring(raw).iter("node") if n.get("package") == package]
def failure(label):
    # Only a fresh synthetic disposable emulator; retain precise failure evidence.
    out = Path(os.environ["QA_OUT"])
    for name,args in [("failure.png",("exec-out","screencap","-p")),
                      ("failure-activity.txt",("shell","dumpsys","activity","activities")),
                      ("failure-crash.txt",("logcat","-b","crash","-d")),
                      ("failure-ime.txt",("shell","dumpsys","input_method"))]:
        try: (out/name).write_bytes(call(*args))
        except (OSError,subprocess.SubprocessError): pass
    try:
        call("shell","uiautomator","dump",remote)
        (out/"failure.xml").write_bytes(call("exec-out","cat",remote))
    except (OSError,subprocess.SubprocessError): pass
    raise SystemExit("Connected candidate control not verified: " + label)
def wait(predicate, label):
    for _ in range(10):
        try:
            n = next((n for n in nodes() if predicate(n)), None)
            if n is not None:
                return n
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    failure(label)
def tagged(n, name):
    return n.get("resource-id", "").split("/")[-1] == name
def dialog_action(n, label):
    # M3 Expressive exposes a clickable parent and a non-clickable TextView.
    # Require the actual enabled click target, not merely matching text.
    return (n.get("clickable")=="true" and n.get("enabled")=="true"
            and any(c.get("text")==label and c.get("enabled")=="true" for c in n.iter("node")))
def tap(n):
    x1,y1,x2,y2 = map(int,re.findall(r"\d+",n.get("bounds","")))
    assert x2>x1 and y2>y1
    call("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
size = call("shell","wm","size").decode().strip().splitlines()[-1]
width,height = map(int,re.search(r"(\d+)x(\d+)",size).groups())
def scroll(down):
    # Use the current application viewport, not the keyboard-covered display.
    seen = nodes()
    viewport = next((n for n in seen if tagged(n,"composer-tray")), None) or next((n for n in seen if any(tagged(n,name) for name in ("mode-sheet","screens-sheet","room-sheet","connections-screen","connected-transcript","hub-screen","connected-home","project-page","project-editor","recent-page","projects-page","prompts-page","pinned-page","plugins-page","server-page","doc-page","tasks-page","task-page","report-page"))), None)
    if viewport is not None:
        left,top,right,bottom=map(int,re.findall(r"\d+",viewport.get("bounds","")))
    else:
        left,top,right,bottom=0,0,width,height
    # Pages scroll beneath the message box, but a swipe that starts on the box moves nothing.
    box = next((n for n in seen if tagged(n,"connected-prompt") or tagged(n,"project-new-chat")), None)
    if box is not None and viewport is not None:
        edge = int(re.findall(r"\d+",box.get("bounds","")).pop(1)) - 24
        if edge > top + 100: bottom = min(bottom, edge)
    if bottom-top < 100 or right-left < 80:
        failure("scrollable viewport too small")
    x=str((left+right)//2)
    upper,lower=str(top+(bottom-top)*2//10),str(top+(bottom-top)*8//10)
    # Settings is long and has no list of its own. A quick swipe there would fly past a whole group.
    call("shell","input","swipe",x,lower if down else upper,x,upper if down else lower,"300" if viewport is not None else "1100")
def clear_of_box(predicate, label):
    # A page continues under the message box. A tap there would reach the box, so bring the control above it first.
    for _ in range(8):
        n = find_visible(predicate, label); seen = nodes()
        box = next((b for b in seen if tagged(b,"connected-prompt")), None)
        x1,y1,x2,y2 = map(int,re.findall(r"\d+",n.get("bounds","")))
        if box is None or y2 < int(re.findall(r"\d+",box.get("bounds",""))[1]) - 40: return n
        call("shell","input","swipe",str(width//2),str(height//2),str(width//2),str(height//2 - height//8),"600"); time.sleep(1)
    failure("Control stays under the message box: " + label)
def find_visible(predicate, label, down=True):
    seen_at = None
    for _ in range(14):
        seen = nodes()
        match = next((n for n in seen if predicate(n)), None)
        # The height that was asked for is not always the one that the emulator shows, so the page itself is measured.
        floor = max((int(re.findall(r"\d+",n.get("bounds","0"))[-1]) for n in seen if n.get("bounds")), default=height)
        # A page goes on under the buttons of Android. A tap on a row there would reach Home and leave the app, so it is
        # brought up a little, without letting go fast: a whole swipe could carry a short list past it. If it does not
        # move, that is where it belongs.
        if match is not None and (match.get("bounds") == seen_at or int(re.findall(r"\d+",match.get("bounds","0"))[-1]) <= floor - 48*density//160):
            return match
        if match is not None:
            seen_at = match.get("bounds")
            call("shell","input","swipe",str(width//2),str(floor//2),str(width//2),str(floor//2 - floor//8),"900"); time.sleep(1)
            continue
        seen_at = None
        scroll(down)
        time.sleep(0.5)
    failure("Missing visible connected control: " + label)
# The first launch finds a synthetic key, never a credential, in the store that builds up to 22 used. It must keep working
# without being entered again. Airplane mode is on, and nothing is sent to a provider.
def hide_ime():
    ime = call("shell","dumpsys","input_method").decode(errors="replace")
    if re.search(r"\bmInputShown=true\b|\bmIsInputViewShown=true\b",ime):
        call("shell","input","keyevent","KEYCODE_BACK")
        time.sleep(1)
home = lambda n: tagged(n,"connected-home")
back = lambda: call("shell","input","keyevent","KEYCODE_BACK")
def starts(text): return lambda n: n.get("text","").startswith(text)
def holds(text): return lambda n: text in n.get("text","")
def button(label): return lambda n: dialog_action(n,label)
wait(home, "the key of an earlier version is kept")
wait(lambda n: tagged(n,"connected-talk") and n.get("enabled")=="true", "ready without entering a key")
assert not any(tagged(n,"connect-ai") or tagged(n,"guide-welcome") for n in nodes())
def described(label):
    return lambda n: n.get("content-desc")==label and n.get("enabled")=="true"
def launch():
    call("shell","am","start","-W","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER",
         "-f","0x10200000","-n",package+"/com.goreecloud.ai.preview.MainActivity")
def go_home():
    for _ in range(6):
        try:
            if any(home(n) for n in nodes()): break
        except (subprocess.SubprocessError, ET.ParseError): pass
        back(); time.sleep(1)
    else: failure("home")
    for _ in range(8):
        if any(tagged(n,"home-hero") for n in nodes()): return
        scroll(False); time.sleep(0.4)
    failure("top of home")
def row(title): return lambda n: tagged(n,"connected-chat-row") and any(c.get("text")==title for c in n.iter("node"))
def show_menu():
    for _ in range(6):
        button_seen = next((n for n in nodes() if tagged(n,"connected-menu")), None)
        if button_seen is not None: break
        back(); time.sleep(1)
    else: failure("menu button")
    tap(button_seen); wait(lambda n: tagged(n,"menu-router"), "sidebar"); time.sleep(0.6)
def pick(item, across):
    # A short screen needs a scroll to reach the last items. Wait until the item is in full view.
    for _ in range(14):
        found = next((n for n in nodes() if tagged(n,"menu-"+item)), None)
        if found is not None:
            x1,y1,x2,y2 = map(int,re.findall(r"\d+",found.get("bounds","")))
            if y2-y1 >= 40*density//160: tap(found); time.sleep(0.8); return
        call("shell","input","swipe",str(across),str(height*6//10),str(across),str(height*4//10),"400"); time.sleep(0.7)
    failure("menu item " + item)
density = int(re.findall(r"\d+",call("shell","wm","density").decode())[-1])
def show_panel(name): show_menu(); pick("panel-"+name, 40*density//160); wait(lambda n: tagged(n,name+"-panel"), name + " panel")
def open_menu(item):
    if item in ("new-chat","private","pinned","recent"): show_panel("chats"); pick(item, 200*density//160)
    elif item == "projects": show_panel("projects"); pick(item, 200*density//160)
    else: show_menu(); pick(item, 40*density//160)
def recent(): open_menu("recent"); wait(lambda n: tagged(n,"recent-page"), "recent chats")
def open_row(title): recent(); tap(find_visible(row(title), title))
def hold(n):
    x1,y1,x2,y2 = map(int,re.findall(r"\d+",n.get("bounds","")))
    x,y = str((x1+x2)//2),str((y1+y2)//2)
    call("shell","input","swipe",x,y,x,y,"900"); time.sleep(0.6)
def chat_option(title, action):
    recent(); hold(find_visible(row(title), "options for " + title))
    tap(wait(button(action), action + " option"))
def leave_app():
    back()
    for _ in range(10):
        try:
            if not nodes(): return
        except (subprocess.SubprocessError, ET.ParseError): pass
        time.sleep(1)
    failure("back leaves the app")
def settings():
    open_menu("settings")
    wait(lambda n: tagged(n,"connected-ai"), "settings page")
def says(text): return lambda n: n.get("text")==text
def ai_page(): settings(); tap(wait(lambda n: tagged(n,"connected-ai"), "AI in settings")); wait(lambda n: n.get("content-desc")=="Back", "AI page"); time.sleep(1)
def field(number):
    # The shared AI page names its fields for people, not for tests.
    found = [n for n in nodes() if n.get("class")=="android.widget.EditText"]
    if len(found)<=number: failure("field %d of the AI page" % number)
    tap(found[number]); time.sleep(1)
def clear_field(n):
    tap(n); time.sleep(1)
    # A busy emulator can miss "select all" once. Only the emptying is repeated, never the check that follows it.
    left = len(n.get("text","")); call("shell","input","keycombination","113","29"); time.sleep(0.4)
    call("shell","input","keyevent","KEYCODE_DEL"); time.sleep(0.5)
    call("shell","input","keyevent","KEYCODE_MOVE_END",*["KEYCODE_DEL"]*left); time.sleep(0.5)
prompt = lambda n: tagged(n,"connected-prompt")
# Back leaves the app from Home. The key must survive that; nothing else needs setup.
leave_app(); launch()
wait(home, "launch opens home")
wait(lambda n: tagged(n,"connected-talk"), "saved key reopened")
tap(wait(prompt, "message box")); time.sleep(1)
call("shell","input","text","tides"); time.sleep(1)
wait(lambda n: tagged(n,"connected-send") and n.get("enabled")=="true", "typing allows sending")
clear_field(wait(prompt, "message box again")); hide_ime()
wait(lambda n: tagged(n,"connected-talk"), "cleared, nothing sent")
# Saved chats: open, rename, pin, delete, and survive leaving. Text is synthetic and nothing is sent.
recent(); find_visible(row("Legacy synthetic question"), "older saved chat moved in")
open_row("Alpha plan")
wait(lambda n: n.get("text")=="Alpha synthetic answer", "saved chat opened")
wait(lambda n: tagged(n,"connected-talk"), "opening a chat sends nothing")
call("shell","input","keyevent","KEYCODE_HOME"); time.sleep(2); launch()
wait(lambda n: n.get("text")=="Alpha synthetic answer", "same chat after Home")
chat_option("Beta notes","Rename")
wait(lambda n: n.get("text")=="Rename chat", "rename dialog")
tap(wait(lambda n: n.get("class")=="android.widget.EditText" and n.get("text")=="Beta notes", "rename field"))
wait(lambda n: n.get("class")=="android.widget.EditText" and n.get("focused")=="true", "rename field focused")
call("shell","input","keyevent","KEYCODE_MOVE_END"); call("shell","input","text","%stwo")
wait(lambda n: n.get("class")=="android.widget.EditText" and n.get("text")=="Beta notes two", "new name entered")
hide_ime(); tap(wait(button("Save name"), "save name"))
recent(); find_visible(row("Beta notes two"), "renamed chat")
chat_option("Alpha plan","Pin"); time.sleep(1); recent()
find_visible(lambda n: row("Alpha plan")(n) and any(c.get("content-desc")=="Pinned" for c in n.iter("node")), "pinned chat")
chat_option("Legacy synthetic question","Delete")
wait(lambda n: n.get("text")=="Delete this chat?", "delete review")
tap(wait(button("Delete chat"), "confirm delete")); time.sleep(1)
go_home(); leave_app(); launch(); go_home(); recent()
find_visible(lambda n: row("Alpha plan")(n) and any(c.get("content-desc")=="Pinned" for c in n.iter("node")), "pin survived leaving")
find_visible(row("Beta notes two"), "rename survived leaving")
assert not any(row("Legacy synthetic question")(n) for n in nodes())
# A formatted reply keeps its exact original and shows what it took.
open_row("Compare battery types")
tap(find_visible(lambda n: tagged(n,"connected-run"), "details button"))
find_visible(lambda n: n.get("text")=="synthetic/example-model", "exact model in details")
tap(find_visible(lambda n: tagged(n,"connected-response-source"), "original text"))
find_visible(lambda n: "| Type | Cycles |" in n.get("text",""), "exact original text", down=False)
tap(find_visible(lambda n: tagged(n,"connected-response-source"), "formatted again"))
find_visible(described("Ask again"), "ask again", down=False)
# Real captures at phone size, in both themes. A secure window would make screencap fail or return black.
def shot(name):
    time.sleep(1.2)
    data = call("exec-out","screencap","-p")
    assert data[:8]==b"\x89PNG\r\n\x1a\n" and len(data)>20_000, "screenshot blocked: " + name
    Path(os.environ["QA_OUT"],name+".png").write_bytes(data)
call("shell","wm","size","1080x2280"); call("shell","wm","density","420")
width,height,density = 1080,2280,420
project_row = lambda name: lambda n: tagged(n,"home-project") and any(c.get("text")==name for c in n.iter("node"))
def projects(): open_menu("projects"); wait(lambda n: tagged(n,"projects-page"), "projects page")
def above_dock(predicate, label, dock):
    # The list of a page goes on under what stands at its lower edge. A tap there would reach that instead.
    edges = lambda n: list(map(int,re.findall(r"\d+",n.get("bounds",""))))
    for _ in range(6):
        n = find_visible(predicate, label); top = next((edges(d)[1] for d in nodes() if tagged(d,dock)), height)
        if edges(n)[3] <= top: return n
        scroll(True); time.sleep(0.8)
    failure(label + " above the dock")
def project(name): projects(); tap(find_visible(project_row(name), name)); wait(lambda n: tagged(n,"project-name"), name + " page")
def tab(name): tap(wait(lambda n: tagged(n,"project-tab-"+name), name + " tab")); time.sleep(0.6)
for theme in ("light","dark"):
    call("shell","cmd","uimode","night","yes" if theme=="dark" else "no"); time.sleep(2)
    go_home(); shot(theme+"-home")
    [scroll(True) for _ in range(3)]; shot(theme+"-home-end"); go_home()
    for name in ("chats","projects","artifacts","files","images"): show_panel(name); shot(theme+"-side-"+name); back(); time.sleep(1)
    tap(wait(lambda n: tagged(n,"connected-add"), "add")); wait(lambda n: tagged(n,"add-photos"), "tray"); shot(theme+"-tray"); back(); time.sleep(1)
    open_row("Tile for the backsplash"); wait(lambda n: tagged(n,"given-picture"), "picture in its chat"); time.sleep(1); shot(theme+"-picture-chat")
    open_row("Paint for the hallway"); wait(lambda n: tagged(n,"connected-tool"), "interactive answer"); shot(theme+"-interactive")
    projects(); shot(theme+"-projects")
    open_row("Compare battery types"); wait(lambda n: tagged(n,"connected-run"), "reply for capture")
    for _ in range(4): scroll(True)
    shot(theme+"-reply-end")
    for _ in range(5): scroll(False)
    shot(theme+"-reply")
    project("Kitchen remodel"); shot(theme+"-project")
    tap(above_dock(row("Counter height"), "project chat", "project-new-chat")); wait(lambda n: n.get("text")=="Synthetic height answer", "project chat"); shot(theme+"-project-chat")
    back(); wait(lambda n: tagged(n,"project-name"), "back to its project")
    tab("files"); wait(lambda n: tagged(n,"project-file"), "files listed"); shot(theme+"-project-files")
    tap(wait(lambda n: tagged(n,"connected-back"), "back to the project")); time.sleep(0.6)
    tab("instructions"); wait(lambda n: tagged(n,"project-instructions"), "instructions"); shot(theme+"-project-instructions")
    projects(); tap(wait(lambda n: tagged(n,"home-new-project"), "new project")); wait(lambda n: tagged(n,"project-editor"), "editor"); shot(theme+"-new-project")
    settings(); shot(theme+"-settings")
    tap(find_visible(lambda n: tagged(n,"connected-model-settings"), "model settings")); wait(lambda n: tagged(n,"router-mode"), "router page"); shot(theme+"-router"); tap(wait(lambda n: tagged(n,"router-mode"), "change")); wait(lambda n: tagged(n,"mode-pick") and n.get("checked")=="true", "picked by the app at first"); shot(theme+"-modes"); back(); time.sleep(1)
    for _ in range(3): scroll(True)
    shot(theme+"-router-learned")
    open_menu("private"); wait(lambda n: tagged(n,"private-blank"), "private chat"); shot(theme+"-private")
    open_menu("new-chat"); wait(lambda n: tagged(n,"chat-blank"), "new chat"); shot(theme+"-new-chat")
    open_menu("prompts"); wait(lambda n: tagged(n,"prompts-page"), "prompts"); shot(theme+"-prompts")
project("Spring trip"); shot("dark-project-bright"); call("shell","cmd","uimode","night","no"); time.sleep(2); shot("light-project-bright")
# How full a chat is: quiet with room, a warning before the end, and a clear word once older messages are left out.
ring = lambda said: lambda n: tagged(n,"room-ring") and n.get("content-desc")=="Room in this chat: "+said
told = lambda words: lambda n: tagged(n,"room-notice") and any(words in c.get("text","") for c in n.iter("node"))
def inside(n):
    x1,y1,x2,y2 = map(int,re.findall(r"\d+",n.get("bounds",""))); return 0<=x1<x2<=width and 0<=y1<y2<=height and x2-x1>=44*density//160 and y2-y1>=44*density//160
open_row("Compare battery types"); wait(lambda n: tagged(n,"room-ring") and re.fullmatch(r"Room in this chat: \d% used",n.get("content-desc","")), "plenty of room"); assert not any(tagged(n,"room-notice") or tagged(n,"room-line") for n in nodes()); shot("light-room")
open_row("Greenhouse plan"); wait(ring("almost full, 84% used"), "almost full"); wait(told("This chat is almost full."), "says so"); assert not any(tagged(n,"room-line") for n in nodes()); shot("light-room-almost")
call("shell","cmd","uimode","night","yes"); time.sleep(2); wait(ring("almost full, 84% used"), "almost full in the dark"); shot("dark-room-almost")
tap(wait(ring("almost full, 84% used"), "the ring")); wait(lambda n: tagged(n,"room-percent") and n.get("text")=="84%", "what fills it"); shot("dark-room-sheet"); back(); time.sleep(1); call("shell","cmd","uimode","night","no"); time.sleep(2)
tap(wait(ring("almost full, 84% used"), "the ring")); wait(lambda n: tagged(n,"room-sheet"), "what fills it"); find_visible(lambda n: n.get("text")=="About 6,900 of 8,200 tokens", "in tokens"); shot("light-room-sheet"); back(); time.sleep(1)
open_row("Greenhouse from the start"); wait(ring("full"), "full"); wait(told("no longer sees the first 6 messages"), "how many"); find_visible(lambda n: tagged(n,"room-line"), "where it begins", down=False)
# The page goes on beneath the title. Bring the line clear of it, where a person sees it, and see that it is one line.
def edges(tag): return next((tuple(map(int,re.findall(r"\d+",n.get("bounds","")))) for n in nodes() if tagged(n,tag)), None)
for _ in range(8):
    line, title = edges("room-line"), edges("connected-chat-options")
    if line and title and line[1] > title[3]: break
    call("shell","input","swipe",str(width//2),str(height*4//10),str(width//2),str(height*4//10 + height//10),"600"); time.sleep(1)
else: failure("line in view")
assert line[3]-line[1] <= 30*density//160, line; shot("light-room-full")
# With very large words, everything in the box still fits and can be tapped.
call("shell","settings","put","system","font_scale","2.0"); time.sleep(3); assert all(inside(wait(p, "in reach")) for p in (ring("full"),lambda n: tagged(n,"connected-talk"),lambda n: tagged(n,"connected-add"))); shot("light-room-large"); call("shell","settings","put","system","font_scale","1.0"); time.sleep(3)
# What was typed comes along to the new chat, and the full one stays.
tap(wait(prompt, "message box")); time.sleep(1); call("shell","input","text","tides"); time.sleep(1); hide_ime()
tap(wait(ring("full"), "the ring")); find_visible(lambda n: tagged(n,"room-left"), "what no longer fits"); tap(find_visible(lambda n: tagged(n,"room-new-chat"), "start a new chat")); wait(lambda n: tagged(n,"chat-blank"), "an empty chat"); wait(lambda n: prompt(n) and n.get("text")=="tides", "the words came along")
assert not any(tagged(n,"room-ring") for n in nodes()); clear_field(wait(prompt, "message box")); hide_ime(); open_row("Greenhouse from the start"); wait(ring("full"), "still there")
# In a project, its files and instructions are listed apart.
open_row("What to buy this week"); tap(wait(lambda n: tagged(n,"room-ring"), "the ring")); find_visible(lambda n: tagged(n,"room-files"), "its files"); find_visible(lambda n: tagged(n,"room-instructions"), "its instructions"); shot("light-room-project"); back(); time.sleep(1)
# Pinned projects come first, in the order they were pinned, within the number the person allows.
def project_menu(label): tap(wait(lambda n: tagged(n,"project-options"), "project options")); tap(wait(lambda n: n.get("text")==label, label)); time.sleep(1)
for name in ("Kitchen remodel","Spring trip"): project(name); project_menu("Pin project")
def order(): return [next(c.get("text") for c in n.iter("node") if c.get("text")) for n in nodes() if tagged(n,"home-project")]
projects(); wait(lambda n: n.get("text")=="Pinned", "pinned heading"); assert order()[:2]==["Kitchen remodel","Spring trip"], order(); shot("light-pinned"); show_panel("projects"); wait(lambda n: n.get("text")=="Pinned", "pinned in the sidebar"); shot("light-side-pinned"); back(); time.sleep(1)
settings(); find_visible(lambda n: tagged(n,"settings-pins") and n.get("text")=="6", "six at first")
time.sleep(1)
for _ in range(5): tap(wait(lambda n: tagged(n,"settings-pins-less"), "fewer")); time.sleep(0.5)
find_visible(lambda n: tagged(n,"settings-pins") and n.get("text")=="1", "one"); shot("light-settings-pins"); projects(); assert order()[0]=="Kitchen remodel"; shot("light-pinned-one")
settings(); find_visible(lambda n: tagged(n,"settings-pins-more"), "the number"); time.sleep(1)
for _ in range(9): tap(wait(lambda n: tagged(n,"settings-pins-more"), "more")); time.sleep(0.5)
find_visible(lambda n: tagged(n,"settings-pins") and n.get("text")=="10", "ten is the most"); find_visible(lambda n: tagged(n,"settings-pins-more") and n.get("enabled")=="false", "no more than ten")
go_home(); leave_app(); launch(); go_home(); projects(); assert order()[:2]==["Kitchen remodel","Spring trip"], order(); project("Spring trip"); project_menu("Unpin project"); projects(); assert order()[0]=="Kitchen remodel"
# The dashboard: one line about spending, what can be made, and what is worth doing. Each start only prepares something.
start = lambda name: lambda n: tagged(n,"make-"+name)
go_home(); wait(lambda n: tagged(n,"home-spent") and any("today" in c.get("text","") for c in n.iter("node")), "spending on one line"); assert all(any(start(name)(n) for n in nodes()) for name in ("website","picture","document","talk","task")), "all five"
tap(wait(start("website"), "website")); wait(lambda n: prompt(n) and n.get("text")=="Build a website for ", "words to finish"); clear_field(wait(prompt, "message box")); hide_ime(); go_home()
tap(wait(start("picture"), "picture")); wait(lambda n: prompt(n) and n.get("text")=="Draw ", "a picture to describe"); wait(lambda n: tagged(n,"composer-picture"), "as a picture"); tap(wait(lambda n: tagged(n,"composer-picture"), "in words after all")); clear_field(wait(prompt, "message box")); hide_ime(); go_home()
tap(wait(start("task"), "task")); wait(lambda n: tagged(n,"task-words"), "a new task"); back(); time.sleep(1)
if any(button("Keep editing")(n) for n in nodes()): failure("an untouched task asks before leaving")
go_home(); tap(find_visible(lambda n: tagged(n,"home-back-up") and any(c.get("text")=="Nothing is backed up yet" for c in n.iter("node")), "backup is suggested")); wait(lambda n: tagged(n,"connected-phrase"), "backup asks for a passphrase"); back(); time.sleep(1); go_home()
call("shell","settings","put","system","font_scale","2.0"); time.sleep(3); find_visible(start("task"), "everything is there with very large words"); shot("light-home-large"); call("shell","settings","put","system","font_scale","1.0"); time.sleep(3)
# A Router Mode chosen by hand stays, shows in the message box, and can be given back to the app.
def chip(word): return lambda n: tagged(n,"connected-model-choice") and any(c.get("text")==word for c in n.iter("node"))
open_menu("new-chat"); tap(wait(chip("Auto"), "chosen by the app")); tap(wait(lambda n: tagged(n,"mode-free"), "free")); wait(chip("Free"), "free in the message box"); shot("light-mode-free")
go_home(); leave_app(); launch(); go_home(); open_menu("new-chat"); tap(wait(chip("Free"), "kept")); wait(lambda n: tagged(n,"mode-free") and n.get("checked")=="true", "free is chosen"); tap(wait(lambda n: tagged(n,"mode-pick"), "back to the app")); wait(chip("Auto"), "chosen by the app again")
# Screenshots: the page for a key starts blocked, blocking covers the whole app at once, and both can be allowed.
def black():
    data = subprocess.run(adb + ["exec-out","screencap","-p"],capture_output=True).stdout
    return data[:4]!=b"\x89PNG" or len(data)<20_000
def screens(tag): settings(); find_visible(lambda n: tagged(n,"settings-screens"), "screenshots"); time.sleep(1); tap(wait(lambda n: tagged(n,"settings-screens"), "screenshots")); time.sleep(1); tap(find_visible(lambda n: tagged(n,tag), tag)); time.sleep(1)
open_menu("plugins"); tap(wait(lambda n: tagged(n,"server-new"), "add a server")); time.sleep(2); assert black(), "a page for a key could be captured"
screens("screens-block"); assert black(), "blocked, but captured"; back(); go_home(); assert black(), "blocked, but captured on Home"
screens("screens-visit"); assert not black(), "allowed for this visit"; back(); go_home(); leave_app(); launch(); go_home(); assert black(), "the visit is over"
screens("screens-always"); assert not black(); shot("light-screens"); tap(find_visible(lambda n: tagged(n,"screens-keys"), "pages with keys")); time.sleep(1); back(); time.sleep(1); go_home()
# A tool in a saved reply works on the phone. The switch only decides whether every message invites one. Nothing is sent.
settings(); switch = lambda state: lambda n: tagged(n,"connected-interactive") and n.get("checked")==state
tap(find_visible(switch("false"), "interactive answers off")); wait(switch("true"), "interactive answers on")
open_row("Paint for one wall"); find_visible(lambda n: tagged(n,"connected-tool"), "tool drawn")
def liters(amount): return lambda n: (n.get("content-desc","")+" "+" ".join(c.get("text","") for c in n.iter("node"))).find(amount+" liters")>=0 or n.get("text")==amount
find_visible(liters("6"), "first result"); shot("light-tool")
tap(find_visible(button("One more coat"), "button in the tool")); find_visible(liters("9"), "result follows the button")
find_visible(lambda n: n.get("text")=="This assumes a wall 2.5 m high.", "text after the tool")
assert not any(n.get("text","").startswith("```") for n in nodes()), "fence shown"
call("shell","cmd","uimode","night","yes"); time.sleep(2); find_visible(liters("9"), "result kept in dark mode", down=False); shot("dark-tool")
call("shell","cmd","uimode","night","no"); time.sleep(2)
settings(); tap(find_visible(switch("true"), "interactive answers still on")); wait(switch("false"), "interactive answers off again")
# An interactive answer works on the phone, and what was set stays while the chat is open.
open_row("Paint for the hallway"); find_visible(lambda n: "2.7" in n.get("text",""), "first result", down=False)
tap(clear_of_box(lambda n: n.get("checkable")=="true" and n.get("checked")=="false", "ceiling switch")); time.sleep(1)
find_visible(lambda n: "3.8" in n.get("text",""), "result follows the switch", down=False); shot("light-interactive-used")
# On some days Home has more lines above it, and then this row ends under the message box.
go_home(); tap(clear_of_box(lambda n: tagged(n,"home-made") and any(c.get("text")=="Paint for the hallway" for c in n.iter("node")), "made for you")); find_visible(lambda n: "3.8" in n.get("text",""), "setting kept", down=False)
# It also stays when another chat is opened and when the app is ended, and "Start over" is remembered as well.
open_row("Alpha plan"); wait(lambda n: n.get("text")=="Alpha synthetic answer", "another chat"); open_row("Paint for the hallway"); find_visible(lambda n: "3.8" in n.get("text",""), "setting kept after another chat", down=False)
call("shell","input","keyevent","KEYCODE_HOME"); time.sleep(3); call("shell","am","force-stop",package); launch(); wait(home, "home after the app was ended")
open_row("Paint for the hallway"); find_visible(lambda n: "3.8" in n.get("text",""), "setting kept after the app was ended", down=False); shot("light-interactive-kept")
tap(clear_of_box(button("Start over"), "start over")); find_visible(lambda n: "2.7" in n.get("text",""), "started over", down=False)
open_row("Alpha plan"); wait(lambda n: n.get("text")=="Alpha synthetic answer", "another chat again"); open_row("Paint for the hallway"); find_visible(lambda n: "2.7" in n.get("text",""), "start over kept", down=False)
# From the sidebar: a picture opens large and leads back to its chat, a file and a page lead to theirs.
show_panel("images"); tap(wait(lambda n: tagged(n,"image-cell"), "picture in the sidebar")); wait(lambda n: tagged(n,"picture-viewer"), "picture opened"); time.sleep(1); shot("light-viewer")
tap(wait(lambda n: tagged(n,"viewer-open-chat"), "its chat")); wait(lambda n: tagged(n,"connected-chat-title") and n.get("text")=="Tile for the backsplash", "chat of the picture")
show_panel("artifacts"); tap(wait(lambda n: tagged(n,"artifact-row") and any(c.get("text")=="Bake sale" for c in n.iter("node")), "page in the sidebar")); wait(lambda n: tagged(n,"connected-chat-title") and n.get("text")=="Bake sale page", "chat of the page")
show_panel("files"); tap(wait(lambda n: tagged(n,"file-row") and any(c.get("text")=="Measurements.csv" for c in n.iter("node")), "project file in the sidebar")); wait(lambda n: tagged(n,"project-file"), "files of its project")
# Back up, lose chats and a project, refuse a wrong passphrase, restore both. Real system file picker, synthetic text and passphrase.
def anywhere(predicate, label):
    for _ in range(12):
        try:
            call("shell","uiautomator","dump",remote)
            match = next((n for n in ET.fromstring(call("exec-out","cat",remote)).iter("node") if predicate(n)), None)
            if match is not None: return match
        except (subprocess.SubprocessError, ET.ParseError): pass
        time.sleep(1)
    failure(label)
def phrase(tag, value):
    tap(wait(lambda n: tagged(n,tag), tag)); time.sleep(1)
    call("shell","input","text",value); time.sleep(1)
picker = lambda predicate: lambda n: predicate(n) and "documentsui" in n.get("package","")
settings()
tap(find_visible(lambda n: tagged(n,"connected-backup"), "back up"))
wait(lambda n: tagged(n,"connected-backup-start") and n.get("enabled")=="false", "empty passphrase refused")
phrase("connected-phrase","synthetic-words-1"); phrase("connected-phrase-again","synthetic-words")
wait(lambda n: n.get("text")=="These do not match yet.", "mismatch explained")
wait(lambda n: tagged(n,"connected-backup-start") and n.get("enabled")=="false", "mismatch refused")
phrase("connected-phrase-again","-1"); shot("backup-dialog")
tap(wait(lambda n: tagged(n,"connected-backup-start") and n.get("enabled")=="true", "create backup"))
tap(anywhere(picker(lambda n: n.get("text","").upper()=="SAVE" and n.get("enabled")=="true"), "system save button"))
find_visible(holds("The saved file was read back and matches."), "verified backup"); shot("backup-done")
chat_option("Beta notes two","Delete"); tap(wait(button("Delete chat"), "delete before restore")); time.sleep(1)
chat_option("Tile for the backsplash","Delete"); tap(wait(button("Delete chat"), "delete the picture chat")); time.sleep(1); go_home()
show_panel("images"); time.sleep(1); assert sum(tagged(n,"image-cell") for n in nodes())==1, "only the deleted chat loses its picture"; back(); time.sleep(1)
recent(); assert not any(row("Beta notes two")(n) for n in nodes())
project("Kitchen remodel"); tap(wait(lambda n: tagged(n,"project-options"), "kitchen menu")); tap(wait(button("Delete project"), "delete kitchen"))
wait(holds("Its 2 chats will be kept on Home."), "kitchen deletion explained"); tap(wait(button("Delete project"), "confirm kitchen deletion")); wait(lambda n: tagged(n,"projects-page"), "projects without kitchen")
assert not any(project_row("Kitchen remodel")(n) for n in nodes())
settings()
for value, result in (("not-the-passphrase","That passphrase did not open the backup."),("synthetic-words-1","4 chats, 1 project and 2 files restored.")):
    tap(find_visible(lambda n: tagged(n,"connected-restore"), "restore"))
    tap(anywhere(picker(starts("GoreeCloud-AI-backup")), "backup in system picker"))
    phrase("connected-phrase",value)
    tap(wait(lambda n: tagged(n,"connected-restore-start") and n.get("enabled")=="true", "start restore"))
    find_visible(starts(result), result)
shot("restored"); project("Kitchen remodel"); find_visible(row("Counter height"), "chat back in its project"); shot("restored-project")
tab("files"); wait(lambda n: n.get("text")=="Measurements.csv", "file back"); wait(starts("About 1 of 24 pages"), "file still switched on")
tap(wait(lambda n: tagged(n,"connected-back"), "back from restored files")); wait(lambda n: tagged(n,"project-tab-instructions"), "restored project overview")
tab("instructions"); wait(lambda n: n.get("text")=="Answer in short steps. Use metric units.", "instructions back")
open_row("Tile for the backsplash"); wait(lambda n: tagged(n,"given-picture") and any(c.get("content-desc")=="Wall.jpg" for c in n.iter("node")), "restored picture"); wait(lambda n: tagged(n,"given-file"), "restored file")
open_row("Beta notes two"); wait(lambda n: n.get("text")=="Beta synthetic answer", "restored text")
tap(wait(lambda n: tagged(n,"connected-chat-options"), "chat menu")); tap(wait(button("Save as text file"), "save as text"))
tap(anywhere(picker(lambda n: n.get("text","").upper()=="SAVE" and n.get("enabled")=="true"), "save text button"))
wait(starts("Saved as a text file."), "text file saved")
exported = call("shell","cat","/sdcard/Download/Beta*notes*two.md").decode()
assert "Beta synthetic question" in exported and "Beta synthetic answer" in exported
sealed = call("exec-out","sh","-c","cat /sdcard/Download/GoreeCloud-AI-backup-*.gcai")
assert sealed[:8]==b"GCAICHT6" and b"synthetic" not in sealed
# A project from nothing: name, color, a searched icon, instructions, a file, a moved chat, then deletion.
projects(); tap(wait(lambda n: tagged(n,"home-new-project"), "new project"))
wait(lambda n: tagged(n,"project-save") and n.get("enabled")=="false", "a project needs a name")
tap(wait(lambda n: tagged(n,"project-name-field"), "name field")); time.sleep(1)
call("shell","input","text","Book%sclub"); time.sleep(1); hide_ime()
tap(find_visible(lambda n: tagged(n,"project-own-color"), "own color")); wait(lambda n: tagged(n,"own-color-use"), "any color"); strip = wait(lambda n: tagged(n,"own-color-hue"), "color slider"); left, up, right, low = map(int, re.findall(r"\d+", strip.get("bounds")))
call("shell","input","tap",str(left+(right-left)*3//4),str((up+low)//2)); time.sleep(1); shot("light-own-color"); tap(wait(lambda n: tagged(n,"own-color-use"), "use it")); time.sleep(1); shot("light-own-color-used")
tap(find_visible(lambda n: tagged(n,"project-color-rose"), "rose"))
find_visible(lambda n: n.get("text")=="Fits “Book club”", "icons that suit the name"); shot("light-icon-fits")
tap(find_visible(lambda n: tagged(n,"project-icon"), "all icons")); wait(lambda n: tagged(n,"icon-page"), "icon page"); wait(lambda n: n.get("text")=="AI and agents", "first category"); shot("light-icons")
def category(name, icon):
    tap(wait(lambda n: n.get("text")==name and int(re.findall(r"\d+", n.get("bounds"))[1]) < 620, name)); wait(lambda n: tagged(n,icon), "icons for "+name)
category("Homelab","project-icon-harddrives"); category("Tech","project-icon-laptop"); shot("light-icons-tech")
tap(wait(lambda n: tagged(n,"project-icon-search"), "icon search")); time.sleep(1); call("shell","input","text","car"); time.sleep(1); hide_ime()
wait(lambda n: n.get("text")=="Vehicles", "car leads to vehicles"); wait(lambda n: tagged(n,"project-icon-gaspump"), "fuel fits car"); shot("light-icons-car")
tap(wait(lambda n: tagged(n,"line-clear"), "clear the search")); wait(lambda n: n.get("text")=="AI and agents", "all icons again")
tap(wait(lambda n: tagged(n,"project-icon-search"), "icon search")); time.sleep(1); call("shell","input","text","zzzz"); time.sleep(1); hide_ime(); wait(lambda n: tagged(n,"icon-none"), "nothing fits"); tap(wait(lambda n: tagged(n,"line-clear"), "clear again"))
tap(wait(lambda n: tagged(n,"project-icon-search"), "icon search")); time.sleep(1); call("shell","input","text","coffee"); time.sleep(1); hide_ime()
tap(wait(lambda n: tagged(n,"project-icon-coffee"), "coffee icon")); find_visible(lambda n: n.get("text")=="Coffee", "coffee is chosen"); shot("light-project-edit")
tap(wait(lambda n: tagged(n,"project-save") and n.get("enabled")=="true", "create project"))
wait(lambda n: tagged(n,"project-name") and n.get("text")=="Book club", "project created"); shot("light-project-empty")
tab("instructions"); wait(lambda n: tagged(n,"project-save-instructions") and n.get("enabled")=="false", "nothing to save yet")
tap(wait(lambda n: tagged(n,"project-instructions"), "write instructions")); time.sleep(1)
call("shell","input","text","Use%splain%swords."); time.sleep(1); hide_ime()
back(); wait(lambda n: n.get("text")=="Save your changes?", "unsaved instructions are not lost"); tap(wait(button("Save"), "save on leaving"))
wait(lambda n: tagged(n,"project-tab-instructions"), "the project after saving"); tab("instructions")
wait(lambda n: n.get("text")=="Use plain words.", "instructions kept")
back(); time.sleep(1); tab("files"); local = Path(os.environ["QA_OUT"],"Reading-list.txt"); local.write_text("Synthetic chapter one\nSynthetic chapter two\n")
subprocess.check_call(adb+["push",str(local),"/sdcard/Download/Reading-list.txt"])
tap(find_visible(lambda n: tagged(n,"project-add-files"), "add files"))
tap(anywhere(picker(lambda n: n.get("text")=="Reading-list.txt"), "file in system picker"))
item = wait(lambda n: tagged(n,"project-file"), "file added"); wait(lambda n: tagged(n,"project-file-switch") and n.get("checked")=="true", "file switched on")
wait(starts("About 1 of 24 pages"), "size shown"); tap(item)
wait(lambda n: n.get("text")=="Synthetic chapter one\nSynthetic chapter two\n", "exact words shown"); shot("light-file-words")
tap(wait(button("Done"), "close file")); tap(wait(lambda n: tagged(n,"project-file-switch"), "switch"))
wait(lambda n: tagged(n,"project-file-switch") and n.get("checked")=="false", "file switched off"); wait(starts("About 0 of 24 pages"), "nothing sent when off")
chat_option("Beta notes two","Move to a project"); tap(wait(button("Book club"), "move to project")); time.sleep(1)
project("Book club"); find_visible(row("Beta notes two"), "moved chat is in its project")
tap(wait(lambda n: tagged(n,"project-options"), "project menu")); shot("light-project-menu"); tap(wait(button("Delete project"), "delete project"))
wait(holds("Its 1 chat will be kept on Home."), "deletion explained"); shot("light-project-delete")
tap(wait(button("Delete project"), "confirm project deletion")); wait(lambda n: tagged(n,"projects-page"), "projects after deletion")
assert not any(project_row("Book club")(n) for n in nodes()); recent(); find_visible(row("Beta notes two"), "its chat was kept")
go_home(); tap(wait(lambda n: tagged(n,"connected-search"), "search")); tap(wait(lambda n: tagged(n,"connected-search-field"), "search field")); time.sleep(1)
call("shell","input","text","kitchen"); wait(lambda n: n.get("text")=="Kitchen remodel", "project found by name"); hide_ime(); shot("light-search")
# A file and a picture wait beside the message until they are sent or removed. Nothing is sent here.
subprocess.check_call(adb+["push",str(Path(os.environ["QA_OUT"],"light-viewer.png")),"/sdcard/Download/Synthetic-photo.png"])
open_menu("new-chat")
for held in ("Reading-list.txt","Synthetic-photo.png"):
    tap(wait(lambda n: tagged(n,"connected-add") and n.get("enabled")=="true", "add")); tap(wait(lambda n: tagged(n,"add-files"), "files"))
    tap(anywhere(picker(lambda n: n.get("text")==held), held + " in system picker")); wait(described("Remove "+held), held + " attached")
wait(lambda n: tagged(n,"connected-send") and n.get("enabled")=="true", "a picture can be sent without words"); time.sleep(1); shot("light-attached")
for held in ("Reading-list.txt","Synthetic-photo.png"): tap(wait(described("Remove "+held), "remove " + held)); time.sleep(1)
wait(lambda n: tagged(n,"connected-talk"), "nothing left to send")
# Sound, video and the pages of a PDF. All of it is made here, read by the real decoders on the emulator, and nothing is sent.
import math, struct, wave
clip = Path("android/app/src/androidTest/assets/synthetic-clip.mp4"); assert b"+10.0000+020.0000" in clip.read_bytes(), "the clip carries a place that must be left behind"
made = Path(os.environ["QA_OUT"])
with wave.open(str(made/"Barking.wav"),"wb") as w:
    w.setnchannels(2); w.setsampwidth(2); w.setframerate(44100); w.writeframes(b"".join(struct.pack("<hh",v,v) for v in (int(9000*math.sin(i*0.06)*abs(math.sin(i/9000))) for i in range(44100*4))))
def paper(count):
    parts = ["<</Type/Catalog/Pages 2 0 R>>", "<</Type/Pages/Kids[" + " ".join(f"{4+2*i} 0 R" for i in range(count)) + f"]/Count {count}>>", "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>"]
    for i in range(count):
        ink = f"BT /F1 34 Tf 60 690 Td (Synthetic quote, page {i+1}) Tj ET 0.05 0.36 0.25 rg 60 560 {120+90*i} 70 re f"
        parts += [f"<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Resources<</Font<</F1 3 0 R>>>>/Contents {5+2*i} 0 R>>", f"<</Length {len(ink)}>>stream\n{ink}\nendstream"]
    out = b"%PDF-1.4\n"; at = []
    for i, part in enumerate(parts): at.append(len(out)); out += f"{i+1} 0 obj\n{part}\nendobj\n".encode()
    return out + f"xref\n0 {len(parts)+1}\n0000000000 65535 f \n".encode() + b"".join(b"%010d 00000 n \n" % one for one in at) + f"trailer<</Size {len(parts)+1}/Root 1 0 R>>\nstartxref\n{len(out)}\n%%EOF".encode()
(made/"Quote-pages.pdf").write_bytes(paper(3)); (made/"Long-paper.pdf").write_bytes(paper(9)); (made/"Garden.mp4").write_bytes(clip.read_bytes())
for one in ("Barking.wav","Garden.mp4","Quote-pages.pdf","Long-paper.pdf"): subprocess.check_call(adb+["push",str(made/one),"/sdcard/Download/"+one])
def give(name, tag):
    tap(wait(lambda n: tagged(n,"connected-add") and n.get("enabled")=="true", "add")); tap(wait(lambda n: tagged(n,"add-files"), "files"))
    # The system picker opens on recent files until a folder was used once.
    seen = anywhere(picker(lambda n: n.get("text") in (name,"Recent files")), "system picker")
    if seen.get("text")!=name: tap(anywhere(picker(described("Show roots")), "places")); time.sleep(1); tap(anywhere(picker(lambda n: n.get("text")=="Downloads" and n.get("resource-id")=="android:id/title"), "downloads"))
    tap(anywhere(picker(lambda n: n.get("text")==name), name + " in system picker")); return anywhere(lambda n: tagged(n,tag), name + " attached")
open_menu("new-chat"); give("Garden.mp4","attached-video"); wait(lambda n: n.get("text")=="0:04", "how long the video is"); give("Barking.wav","attached-sound"); wait(lambda n: n.get("text")==", 0:04", "how long the sound is")
give("Quote-pages.pdf","attached-page"); wait(lambda n: n.get("text")=="Quote-pages.pdf: 3 pages as pictures.", "pages go as pictures"); time.sleep(1); shot("light-media-attached")
tap(wait(lambda n: tagged(n,"pdf-turn"), "words only")); anywhere(lambda n: n.get("text")=="Quote-pages.pdf: words only.", "only its words"); shot("light-media-words"); tap(wait(lambda n: tagged(n,"pdf-turn") and n.get("text")=="As pictures", "as pictures")); anywhere(lambda n: n.get("text")=="Quote-pages.pdf: 3 pages as pictures.", "pages again")
tap(wait(lambda n: tagged(n,"attached-video"), "play it")); wait(lambda n: tagged(n,"video-screen"), "video"); time.sleep(3); shot("light-video-playing"); assert not any("cannot be played" in n.get("text","") for n in nodes()); tap(wait(lambda n: tagged(n,"viewer-close"), "close"))
tap(wait(lambda n: tagged(n,"attached-sound"), "hear it")); time.sleep(2); assert not any("could not be played" in n.get("text","") for n in nodes())
for held in ("Garden.mp4","Quote-pages.pdf, page 1","Barking.wav"): tap(wait(described("Remove "+held), "remove " + held)); time.sleep(1)
wait(lambda n: tagged(n,"connected-talk"), "nothing left to send"); give("Long-paper.pdf","attached-remove"); wait(lambda n: n.get("text")=="Long-paper.pdf: words only.", "a long one goes as words"); assert not any(tagged(n,"pdf-turn") for n in nodes()); tap(wait(described("Remove Long-paper.pdf"), "remove")); wait(lambda n: tagged(n,"connected-talk"), "empty again")
# The microphone is asked for when it is first needed, and closed again at once.
allow = lambda name: lambda n: n.get("resource-id","").endswith(":id/permission_" + name + "_button")
tap(wait(lambda n: tagged(n,"connected-speak"), "speak")); tap(anywhere(allow("deny"), "Android asks about the microphone")); find_visible(lambda n: "microphone is off" in n.get("text",""), "says how to allow it"); assert not any(tagged(n,"speaking") for n in nodes())
tap(wait(lambda n: tagged(n,"connected-speak"), "speak again")); tap(anywhere(allow("allow_foreground_only"), "only while using the app")); wait(lambda n: tagged(n,"speaking"), "listening"); wait(lambda n: tagged(n,"speaking-send") and n.get("enabled")=="true", "something to send"); time.sleep(2); shot("light-speaking"); assert "RECORD_AUDIO" in call("shell","appops","get",package).decode()
tap(wait(lambda n: tagged(n,"speaking-discard"), "discard")); wait(lambda n: tagged(n,"connected-talk"), "thrown away")
tap(wait(lambda n: tagged(n,"connected-speak"), "speak once more")); wait(lambda n: tagged(n,"speaking"), "listening again"); time.sleep(2); call("shell","input","keyevent","KEYCODE_HOME"); time.sleep(3); assert "running" not in call("shell","appops","get",package,"RECORD_AUDIO").decode().lower(), "the microphone stayed open"; launch(); go_home()
open_menu("new-chat"); tap(wait(lambda n: tagged(n,"connected-talk") and n.get("enabled")=="true", "talk")); seen = anywhere(lambda n: tagged(n,"talk") or "phone has no voice" in n.get("text",""), "talk, or why not"); time.sleep(1); shot("light-talk")
if tagged(seen,"talk"): wait(lambda n: tagged(n,"talk-state"), "what it is doing"); tap(wait(lambda n: tagged(n,"talk-mute"), "mute")); wait(lambda n: n.get("text")=="Muted", "muted"); tap(wait(lambda n: tagged(n,"talk-end"), "end"))
wait(lambda n: tagged(n,"connected-talk"), "back in the chat")
# Kept with its chat: a video, a sound, and the answer that can be read aloud.
for theme in ("light","dark"):
    call("shell","cmd","uimode","night","yes" if theme=="dark" else "no"); time.sleep(2); go_home(); open_row("Noise in the garden"); wait(lambda n: tagged(n,"given-video"), "video kept"); wait(lambda n: tagged(n,"given-sound"), "sound kept"); time.sleep(1); shot(theme+"-heard-and-seen")
tap(find_visible(lambda n: tagged(n,"connected-read"), "read aloud")); anywhere(lambda n: tagged(n,"player") or "phone has no voice" in n.get("text",""), "read aloud, or why not"); shot("dark-read-aloud"); call("shell","cmd","uimode","night","no"); time.sleep(2); go_home()
settings(); tap(find_visible(lambda n: tagged(n,"connected-glass") and n.get("checked")=="true", "frosted glass")); go_home(); shot("light-solid"); show_menu(); shot("light-solid-menu"); back()
settings(); tap(find_visible(lambda n: tagged(n,"connected-glass") and n.get("checked")=="false", "frosted glass again"))
# Tools: every one has its own lasting choice. The server is made up, and nothing leaves the emulator.
tool_row = lambda name, value: lambda n: tagged(n,"tool-row") and {name,value} <= {c.get("text") for c in n.iter("node")}
def choose(name, before, after, tag):
    tap(find_visible(tool_row(name,before), name + " " + before)); wait(lambda n: tagged(n,"permission-sheet"), "choices")
    tap(wait(lambda n: tagged(n,"permission-"+tag), after));
    if tag=="always": shot("light-permission")
    tap(wait(lambda n: tagged(n,"permission-done"), "done")); find_visible(tool_row(name,after), name + " " + after)
def on_page(predicate, label, page):
    # A row that is half below the edge of its page has its middle outside of it, so a tap there reaches nothing. Bring all of it in first.
    low = lambda n: int(re.findall(r"\d+",n.get("bounds",""))[3])
    for _ in range(5):
        n = find_visible(predicate, label); edge = next((low(p) for p in nodes() if tagged(p,page)), height)
        if low(n) <= edge: return n
        scroll(True); time.sleep(0.8)
    failure(label + " as a whole")
def server(): open_menu("plugins"); tap(on_page(lambda n: tagged(n,"server-row") and any(c.get("text")=="Family calendar" for c in n.iter("node")), "tool server", "plugins-page")); wait(lambda n: tagged(n,"server-page"), "server page")
open_menu("plugins"); find_visible(lambda n: n.get("text")=="4 tools: 1 always, 2 ask, 1 never", "how the tools are set"); shot("light-plugins"); server(); shot("light-server")
find_visible(tool_row("Look up events","Always allow"), "seeded choice"); find_visible(tool_row("Delete an event","Never allow"), "seeded refusal", down=False)
choose("Add an event","Ask every time","Always allow","always"); choose("Change an event","Ask every time","Never allow","never")
tap(find_visible(lambda n: tagged(n,"tool-start"), "new tools")); wait(lambda n: tagged(n,"permission-sheet"), "choices for new tools")
assert not any(tagged(n,"permission-always") for n in nodes()), "new tools must not start as allowed"
back(); time.sleep(1); go_home(); leave_app(); launch(); go_home(); server()
find_visible(tool_row("Add an event","Always allow"), "choice kept"); find_visible(tool_row("Change an event","Never allow"), "refusal kept")
choose("Add an event","Always allow","Ask every time","ask")
# Adding one: a plain address is refused, a secure one that cannot be reached says so and can be removed again.
def type_in(tag, encoded): tap(find_visible(lambda n: tagged(n,tag) and n.get("class")=="android.widget.EditText", tag)); time.sleep(1); call("shell","input","text",encoded); time.sleep(1); hide_ime()
open_menu("plugins"); tap(wait(lambda n: tagged(n,"server-new"), "add a server")); type_in("server-name","Shed%slights"); type_in("server-address","http://shed.example.invalid/mcp"); shot("light-server-new")
tap(find_visible(lambda n: tagged(n,"server-add") and n.get("enabled")=="true", "add")); find_visible(lambda n: "HTTPS" in n.get("text",""), "plain address refused")
clear_field(find_visible(lambda n: tagged(n,"server-address") and n.get("class")=="android.widget.EditText", "address")); type_in("server-address","shed.example.invalid/mcp")
tap(find_visible(lambda n: tagged(n,"server-add") and n.get("enabled")=="true", "add")); wait(lambda n: tagged(n,"server-page"), "its own page"); find_visible(lambda n: tagged(n,"server-problem"), "not answering"); shot("light-server-away")
tap(find_visible(lambda n: tagged(n,"server-remove"), "remove")); tap(wait(button("Remove"), "confirm")); wait(lambda n: tagged(n,"plugins-page"), "back to all"); time.sleep(1)
# The end of the list, so that a server that is still there would be seen.
find_visible(lambda n: tagged(n,"connected-open-workspace"), "end of the list"); assert not any(n.get("text")=="Shed lights" for n in nodes()), "removed server still listed"
# What tools did stays with the reply, with what was sent and what came back.
open_row("Tile delivery"); tap(find_visible(lambda n: tagged(n,"tools-asked"), "what was asked", down=False)); tap(find_visible(lambda n: tagged(n,"tool-used") and any(c.get("text")=="Add an event" for c in n.iter("node")), "tool that was used", down=False))
find_visible(lambda n: "2026-12-29T08:00" in n.get("text",""), "what was sent", down=False); find_visible(lambda n: n.get("text")=="Added.", "what came back", down=False); shot("light-tools-used")
# Documents: written, saved by itself, found again, undone, made from a reply, deleted.
line = lambda words: lambda n: tagged(n,"doc-line") and n.get("text","").replace("\u200b","")==words
def type_words(encoded): call("shell","input","text",encoded); time.sleep(0.7)
def key(code): call("shell","input","keyevent",code); time.sleep(0.5)
def document(name): show_panel("files"); tap(wait(lambda n: tagged(n,"document-row") and any(c.get("text")==name for c in n.iter("node")), name)); wait(lambda n: tagged(n,"doc-page"), "document")
show_panel("files"); tap(wait(lambda n: tagged(n,"menu-new-document"), "new document")); wait(lambda n: tagged(n,"doc-page"), "empty document")
tap(wait(lambda n: tagged(n,"doc-title"), "title")); time.sleep(1); type_words("Shopping")
tap(wait(lambda n: tagged(n,"doc-line"), "first line")); time.sleep(1); type_words("For%sSaturday"); key("KEYCODE_ENTER"); type_words("-%sMilk"); key("KEYCODE_ENTER"); type_words("Bread"); key("KEYCODE_ENTER")
key("KEYCODE_ENTER"); type_words("\\#%sLater"); key("KEYCODE_ENTER"); type_words("Paint%sand%sbrushes")
wait(line("Paint and brushes"), "typed lines"); shot("light-document-typing"); hide_ime()
for words in ("For Saturday","Milk","Bread","Later"): wait(line(words), words)
wait(lambda n: tagged(n,"doc-state") and n.get("text")=="Saved on this phone", "saved by itself"); shot("light-document")
back(); go_home(); leave_app(); launch(); go_home(); document("Shopping"); wait(line("Milk"), "document kept")
tap(wait(line("Paint and brushes"), "last line")); time.sleep(1); key("KEYCODE_MOVE_HOME"); key("KEYCODE_DEL"); wait(line("LaterPaint and brushes"), "backspace joins two lines"); hide_ime()
wait(lambda n: tagged(n,"doc-state") and n.get("text")=="Saved on this phone", "saved again"); tap(wait(lambda n: tagged(n,"doc-undo") and n.get("enabled")=="true", "undo")); wait(line("Paint and brushes"), "joined lines are apart again")
type_in("doc-ask","Make%sit%sshorter"); tap(wait(lambda n: tagged(n,"doc-send") and n.get("enabled")=="true", "ask")); wait(lambda n: tagged(n,"doc-problem"), "says it could not reach OpenRouter"); wait(line("Milk"), "document unchanged"); shot("light-document-problem")
open_row("Compare battery types"); tap(find_visible(lambda n: tagged(n,"connected-keep-document"), "save as document")); wait(lambda n: tagged(n,"doc-title") and n.get("text")=="Compare battery types", "document from a reply")
find_visible(lambda n: tagged(n,"doc-table"), "its table"); shot("light-document-table")
tap(wait(lambda n: tagged(n,"doc-options"), "options")); tap(wait(lambda n: n.get("text")=="Delete", "delete")); tap(wait(button("Delete"), "confirm")); time.sleep(1); go_home()
show_panel("files"); wait(lambda n: tagged(n,"document-row"), "the other document"); assert not any(n.get("text")=="Compare battery types" and tagged(n,"document-row") for n in nodes()); back(); time.sleep(1)
document("Shopping"); tap(wait(lambda n: tagged(n,"doc-options"), "options")); tap(wait(lambda n: n.get("text")=="Use in a new chat", "use in a chat")); wait(lambda n: tagged(n,"attached-remove"), "document waits in the message box"); shot("light-document-attached"); tap(wait(lambda n: tagged(n,"attached-remove"), "take it out")); time.sleep(1); hide_ime()
# Pictures: chosen in the message box, offered when the words ask for one, kept with their chat. The emulator is offline, so none is made.
open_menu("new-chat"); tap(wait(prompt, "message box")); time.sleep(1); call("shell","input","text","Draw%sa%spicture%sof%sa%sbarn"); time.sleep(1); hide_ime()
tap(wait(lambda n: tagged(n,"composer-picture-picked"), "the app picked a picture")); tap(wait(lambda n: tagged(n,"composer-picture-offer"), "words instead, picture offered")); wait(lambda n: tagged(n,"composer-picture-picked"), "picture again")
tap(wait(lambda n: tagged(n,"connected-add"), "add")); tap(find_visible(lambda n: tagged(n,"picture-middle"), "balanced")); tap(find_visible(lambda n: tagged(n,"picture-wide"), "wide")); find_visible(lambda n: "about 4 cents" in n.get("text",""), "what it costs"); shot("light-picture-tray"); back(); time.sleep(1)
tap(wait(lambda n: tagged(n,"connected-send") and n.get("enabled")=="true", "send")); tap(anywhere(lambda n: n.get("resource-id","").endswith(":id/permission_deny_button"), "Android asks about notifications on the first message")); time.sleep(1); find_visible(lambda n: "connection failed" in n.get("text",""), "nothing made without a connection"); shot("light-picture-offline")
go_home(); leave_app(); launch(); go_home(); open_menu("new-chat"); tap(wait(lambda n: tagged(n,"connected-add"), "add")); tap(find_visible(lambda n: tagged(n,"answer-picture"), "picture")); find_visible(lambda n: tagged(n,"picture-wide") and n.get("checked")=="true", "shape kept"); tap(find_visible(lambda n: tagged(n,"answer-automatic"), "words again", down=False))
open_row("Tile pattern"); tap(find_visible(lambda n: tagged(n,"drawn-change"), "change it")); wait(lambda n: tagged(n,"attached-remove"), "picture is ready to be changed"); wait(lambda n: tagged(n,"composer-picture"), "as a picture"); shot("light-picture"); tap(wait(lambda n: tagged(n,"attached-remove"), "take it out"))
tap(find_visible(lambda n: tagged(n,"drawn-picture"), "open it")); wait(lambda n: tagged(n,"viewer-save"), "can be saved"); shot("light-picture-large"); tap(wait(lambda n: tagged(n,"viewer-close"), "close")); time.sleep(1); tap(wait(lambda n: tagged(n,"composer-picture"), "words again"))
# Scheduled: made from an example, changed, kept, found again by Android after an update, run without a connection, deleted.
def task_row(title): return lambda n: tagged(n,"task-row") and any(c.get("text")==title for c in n.iter("node"))
def standing(title, words): return lambda n: task_row(title)(n) and any(tagged(c,"task-standing") and words in c.get("text","") for c in n.iter("node"))
def alarms():
    # Only what is waiting now. Android also keeps a history of alarms that are gone.
    text = call("shell","dumpsys","alarm").decode(errors="replace"); Path(os.environ["QA_OUT"],"alarms.txt").write_text(text)
    lines = text.splitlines(); start = next(i for i,l in enumerate(lines) if re.search(r"\d+ pending alarms", l)); found = 0
    for line in lines[start+1:]:
        if not line.startswith("    "): break
        found += "TASK_TIME" in line and "tag=" in line
    return found
open_menu("scheduled"); wait(lambda n: tagged(n,"tasks-page"), "scheduled"); assert alarms()==0, "an alarm without a task"
tap(find_visible(lambda n: tagged(n,"task-example") and any(c.get("text")=="Dinner ideas for the week" for c in n.iter("node")), "an example"))
wait(lambda n: tagged(n,"task-title") and n.get("text")=="Dinner ideas for the week", "filled in"); find_visible(lambda n: tagged(n,"task-day-7") and n.get("checked")=="true", "Sunday"); shot("light-task-new")
tap(find_visible(lambda n: tagged(n,"task-day-3") and n.get("checked")=="false", "Wednesday")); find_visible(lambda n: tagged(n,"task-day-3") and n.get("checked")=="true", "Wednesday chosen")
tap(wait(lambda n: tagged(n,"task-done") and n.get("enabled")=="true", "schedule it")); wait(task_row("Dinner ideas for the week"), "in the list"); find_visible(lambda n: n.get("text") in ("Wednesdays, Sundays, about 9 AM","Wednesdays, Sundays, about 9:00"), "when")
wait(standing("Dinner ideas for the week","Next "), "next time"); time.sleep(1); assert alarms()>=1, "no alarm"
go_home(); find_visible(lambda n: tagged(n,"home-coming") and any(c.get("text")=="Dinner ideas for the week" for c in n.iter("node")), "what comes next is on Home"); assert not any(tagged(n,"home-back-up") for n in nodes()), "a backup made today is suggested again"; shot("light-home-next"); open_menu("scheduled"); wait(task_row("Dinner ideas for the week"), "back in the list")
tap(wait(lambda n: tagged(n,"tasks-new"), "new task")); tap(wait(lambda n: tagged(n,"task-words"), "words")); time.sleep(1); call("shell","input","text","Say%sgood%smorning"); time.sleep(1); hide_ime()
tap(find_visible(lambda n: tagged(n,"task-repeat"), "repeats")); tap(wait(lambda n: n.get("text")=="Every week", "every week")); today = next(i for i in range(1,8) if any(tagged(n,"task-day-%d"%i) and n.get("checked")=="true" for n in nodes()))
tap(wait(lambda n: tagged(n,"task-day-%d"%today), "no day")); wait(lambda n: tagged(n,"task-missing"), "says what is missing"); wait(lambda n: tagged(n,"task-done") and n.get("enabled")=="false", "cannot be saved without a day")
tap(find_visible(lambda n: tagged(n,"task-repeat"), "repeats", down=False)); tap(wait(lambda n: n.get("text")=="Weekdays", "weekdays")); tap(find_visible(lambda n: tagged(n,"task-place"), "place")); tap(wait(lambda n: n.get("text")=="A new chat each time", "a new chat each time")); time.sleep(1)
back(); tap(wait(button("Keep editing"), "unsaved changes are not lost")); tap(wait(lambda n: tagged(n,"task-done") and n.get("enabled")=="true", "schedule it")); wait(task_row("Say good morning"), "named after its words"); shot("light-scheduled")
row_of = find_visible(task_row("Dinner ideas for the week"), "first task", down=False); tap(next(c for c in row_of.iter("node") if tagged(c,"task-switch"))); wait(standing("Dinner ideas for the week","Off"), "off")
row_of = wait(task_row("Say good morning"), "second task"); tap(next(c for c in row_of.iter("node") if tagged(c,"task-switch"))); wait(standing("Say good morning","Off"), "off too"); time.sleep(1); assert alarms()==0, "an alarm is left"
row_of = wait(task_row("Say good morning"), "second task"); tap(next(c for c in row_of.iter("node") if tagged(c,"task-switch"))); wait(standing("Say good morning","Next "), "on again")
# An update of the app drops its alarms. Android tells the app, which sets them again without being opened.
go_home(); leave_app(); call("install","-r",os.environ["QA_APK"])
for _ in range(20):
    if alarms()>=1: break
    time.sleep(1)
else: raise SystemExit("The alarm was not set again after an update")
launch(); go_home(); open_menu("scheduled"); wait(task_row("Say good morning"), "task kept"); wait(standing("Dinner ideas for the week","Off"), "still off")
tap(next(c for c in find_visible(task_row("Say good morning"), "open it").iter("node") if tagged(c,"task-open"))); tap(wait(lambda n: tagged(n,"task-done") and any(c.get("text")=="Run it now" for c in n.iter("node")), "run it now"))
wait(lambda n: tagged(n,"task-busy") and n.get("text")=="Waiting for a connection", "waits without a connection"); call("shell","cmd","jobscheduler","run","-f",package,"19")
find_visible(lambda n: tagged(n,"task-result") and any("connection failed" in c.get("text","") for c in [n]+list(n.iter("node"))), "says why there is no answer"); shot("light-task-failed")
assert not any(row("Say good morning")(n) for n in nodes()); back(); wait(standing("Say good morning","No answer came back"), "problem in the list")
go_home(); find_visible(lambda n: tagged(n,"home-problem") and any(c.get("text")=="No answer came back" for c in n.iter("node")), "and on Home"); shot("light-home-problem"); open_menu("scheduled"); wait(task_row("Say good morning"), "back in the list")
tap(next(c for c in find_visible(task_row("Say good morning"), "open it").iter("node") if tagged(c,"task-open"))); tap(wait(lambda n: tagged(n,"task-options"), "options")); tap(wait(lambda n: n.get("text")=="Delete task", "delete")); tap(wait(button("Delete"), "confirm"))
wait(lambda n: tagged(n,"tasks-page"), "list again"); time.sleep(1); assert not any(task_row("Say good morning")(n) for n in nodes()), "deleted task still listed"; go_home()
# Drafts only fill the message box.
# The prompt library: a new prompt, its blank selected in a new chat, pinned, then deleted. Nothing is sent.
open_menu("prompts"); tap(wait(lambda n: tagged(n,"prompts-new"), "new prompt"))
tap(wait(lambda n: tagged(n,"prompt-title"), "prompt name")); time.sleep(1); call("shell","input","text","Synthetic%sprompt"); time.sleep(1); hide_ime()
tap(wait(lambda n: tagged(n,"prompt-words"), "prompt words")); time.sleep(1); call("shell","input","text","Name%sthree%s[things]"); time.sleep(1); hide_ime(); shot("light-prompt-edit")
tap(find_visible(lambda n: tagged(n,"prompt-pin") and n.get("checked")=="false", "pin it")); tap(find_visible(lambda n: tagged(n,"prompt-save") and n.get("enabled")=="true", "save prompt"))
prompt_row = lambda name: lambda n: tagged(n,"prompt-row") and any(c.get("text")==name for c in n.iter("node"))
wait(lambda n: tagged(n,"prompts-page"), "library again"); open_menu("pinned"); wait(prompt_row("Synthetic prompt"), "pinned prompt"); shot("light-pinned")
tap(wait(prompt_row("Synthetic prompt"), "use the prompt")); wait(lambda n: prompt(n) and n.get("text")=="Name three [things]", "prompt fills the message box")
time.sleep(1); call("shell","input","text","fruits"); wait(lambda n: prompt(n) and n.get("text")=="Name three fruits", "typing replaces the blank"); hide_ime(); shot("light-prompt-used")
clear_field(wait(prompt, "message box")); hide_ime()
open_menu("prompts"); hold(find_visible(prompt_row("Synthetic prompt"), "edit prompt")); tap(find_visible(lambda n: tagged(n,"prompt-delete"), "delete prompt"))
wait(lambda n: tagged(n,"prompts-page"), "library after deletion"); time.sleep(1); assert not any(prompt_row("Synthetic prompt")(n) for n in nodes())
# The router keeps its two limits. A private chat with nothing in it closes without a question.
open_menu("router"); tap(find_visible(lambda n: tagged(n,"router-level-Balanced"), "ceiling")); tap(find_visible(lambda n: tagged(n,"router-limit-$1"), "day limit")); back(); time.sleep(1)
open_menu("private"); wait(lambda n: tagged(n,"private-blank"), "private chat"); tap(wait(lambda n: tagged(n,"private-end"), "end private chat")); wait(home, "home after a private chat")
go_home(); leave_app(); launch(); go_home(); open_menu("router")
for choice in ("router-level-Balanced","router-limit-$1"): find_visible(lambda n: tagged(n,choice) and n.get("checked")=="true", choice + " kept")
for _ in range(6): scroll(True)
tap(find_visible(lambda n: tagged(n,"router-forget"), "forget", down=False)); time.sleep(1); assert not any(tagged(n,"router-forget") for n in nodes())
for page_name in ("agents",): open_menu(page_name); wait(lambda n: tagged(n,page_name+"-page"), page_name + " page"); shot("light-"+page_name)
open_menu("plugins"); tap(find_visible(lambda n: tagged(n,"connected-open-workspace"), "drafts and project connections"))
wait(lambda n: tagged(n,"hub-screen"), "drafts page"); assert not any("not connected" in n.get("text","") for n in nodes()); shot("light-tools-hub")
tap(find_visible(lambda n: tagged(n,"open-personal-drafts"), "drafts"))
tap(wait(lambda n: tagged(n,"personal-draft-editor"), "draft editor")); time.sleep(1)
call("shell","input","text","Synthetic%sdraft%stext"); time.sleep(1); hide_ime()
tap(find_visible(lambda n: tagged(n,"personal-save-draft") and n.get("enabled")=="true", "save draft"))
tap(wait(button("Confirm"), "confirm draft"))
use = find_visible(lambda n: tagged(n,"draft-use-in-chat"), "saved draft"); shot("light-drafts"); tap(use)
wait(home, "draft returns to home"); wait(lambda n: tagged(n,"connected-send") and n.get("enabled")=="true", "draft ready to send")
wait(lambda n: n.get("class")=="android.widget.EditText" and n.get("text","").endswith("Synthetic draft text"), "draft in message box")
clear_field(wait(prompt, "message box")); hide_ime()
wait(lambda n: tagged(n,"connected-talk"), "cleared, nothing sent")
call("shell","wm","size","reset"); call("shell","wm","density","reset")
density = int(re.findall(r"\d+",call("shell","wm","density").decode())[0])
size = call("shell","wm","size").decode().strip().splitlines()[-1]
width,height = map(int,re.search(r"(\d+)x(\d+)",size).groups())
time.sleep(2)
settings()
tap(find_visible(lambda n: tagged(n,"connected-model-settings"), "router settings"))
tap(find_visible(lambda n: tagged(n,"router-mode"), "change")); tap(find_visible(lambda n: tagged(n,"mode-exact"), "one exact model"))
find_visible(lambda n: tagged(n,"connected-model"), "optional model field")
find_visible(lambda n: tagged(n,"connected-provider"), "optional provider field")
tap(find_visible(lambda n: tagged(n,"router-mode"), "change", down=False)); tap(find_visible(lambda n: tagged(n,"mode-pick") and n.get("checked")=="false", "no router in use")); time.sleep(1); assert not any(tagged(n,"connected-model") for n in nodes())
back()
print("PASS: chats, projects, backup, routing and tools")
# == The person's own server, setup, tips and tools ==
# The person's own GoreeCloud AI server: the real server program with a stand-in for the model, reached over this test phone's own address.
import json, sys
helper = subprocess.Popen([sys.executable,"scripts/qa_own_server.py",str(Path(os.environ["RUNNER_TEMP"],"gcai-own-server"))],stdout=subprocess.PIPE,text=True)
port, token = helper.stdout.readline().split(); call("reverse","tcp:8480","tcp:"+port)
heard = lambda: [json.loads(line) for line in Path(os.environ["RUNNER_TEMP"],"gcai-own-server","heard.jsonl").read_text().splitlines()]
def answered(text, label):
    for _ in range(40):
        if any(text in n.get("text","") for n in nodes()): return
        scroll(True); time.sleep(1)
    failure(label)
def ask(text):
    tap(wait(prompt, "message box")); time.sleep(1); call("shell","input","text",text.replace(" ","%s")); time.sleep(1); hide_ime()
    tap(wait(lambda n: tagged(n,"connected-send") and n.get("enabled")=="true", "send to the server"))
call("shell","pm","grant",package,"android.permission.POST_NOTIFICATIONS")
go_home(); ai_page(); wait(says("This app uses OpenRouter."), "the moved key is in use"); shot("ai-openrouter")
# An earlier step may have allowed captures of pages with keys. Turned off again, the page for the token is protected.
settings(); find_visible(lambda n: tagged(n,"settings-screens"), "screenshots"); time.sleep(1); tap(wait(lambda n: tagged(n,"settings-screens"), "screenshots")); time.sleep(1)
if find_visible(lambda n: tagged(n,"screens-keys"), "pages with keys").get("checked")=="true": tap(wait(lambda n: tagged(n,"screens-keys"), "block pages with keys")); wait(lambda n: tagged(n,"screens-keys") and n.get("checked")=="false", "blocked again")
back(); time.sleep(1); go_home(); ai_page(); wait(says("This app uses OpenRouter."), "back on the AI page"); time.sleep(1)
tap(find_visible(says("GoreeCloud AI server"), "own server")); find_visible(says("Test connection"), "server entry"); assert black(), "an access token could be captured"
for _ in range(3): scroll(False)
field(0); call("shell","input","text","http://127.0.0.1:8480"); time.sleep(1); hide_ime(); field(1); call("shell","input","text",token); time.sleep(1); hide_ime()
tap(find_visible(button("Test connection"), "test")); find_visible(says("Connected to your server."), "the server answers the test")
tap(find_visible(button("Save and use server"), "save the server")); wait(says("This app uses your GoreeCloud AI server."), "server in use"); shot("ai-server")
back(); wait(lambda n: tagged(n,"connected-ai"), "settings again"); wait(says("GoreeCloud AI server, connected"), "named in settings"); find_visible(says("Memory on your server"), "its memory"); find_visible(says("Used only when you choose it."), "OpenRouter is second"); shot("ai-server-settings")
open_menu("new-chat"); wait(lambda n: tagged(n,"connected-model-choice"), "whose answer it is"); shot("ai-server-home")
tap(wait(lambda n: tagged(n,"connected-add"), "add")); wait(lambda n: tagged(n,"add-files"), "files can be added"); time.sleep(1); shot("ai-server-tray")
seen = nodes(); assert all(n.get("enabled")=="false" for n in seen if tagged(n,"add-photos") or tagged(n,"add-camera")) and not any(tagged(n,"answer-picture") for n in seen), "only words are offered"; wait(lambda n: tagged(n,"server-words-only"), "and it says why"); back(); time.sleep(1)
ask("What grows in the shade"); wait(lambda n: tagged(n,"server-thinks"), "says that it thinks"); shot("ai-server-thinking"); answered("Ferns and hostas", "the server's answer"); shot("ai-server-chat")
tap(wait(lambda n: tagged(n,"connected-model-choice"), "choose a model")); wait(lambda n: tagged(n,"mode-sheet"), "who answers"); time.sleep(1); shot("ai-server-models"); assert any(tagged(n,"mode-smart") for n in nodes()), "OpenRouter is on the same sheet"
tap([n for n in nodes() if tagged(n,"server-model")][1]); time.sleep(1)
ask("And in the sun"); answered("Lavender", "the second answer")
seen = heard(); assert [one["model"] for one in seen]==["small","large"], seen
assert [m["role"] for m in seen[1]["messages"]][-3:]==["user","assistant","user"] and "in the shade" in json.dumps(seen[1]), "the chat goes along"
ask("This is far too long"); answered("This is longer than the model on your server can keep in view.", "a full model says so")
# The model is still loading, and the server's computer is low on memory. Both are said, and the notice leads to the number.
low = Path(os.environ["RUNNER_TEMP"],"gcai-own-server","low-memory"); low.touch()
ask("Is the model ready yet"); answered("Your server is still loading its model. Try again in a moment.", "a loading model says so"); shot("ai-server-loading")
wait(lambda n: tagged(n,"memory-notice"), "low memory is said in the message box"); time.sleep(1); shot("ai-server-low-memory"); tap(wait(lambda n: tagged(n,"memory-notice"), "see why"))
find_visible(says("Memory on your server"), "the memory"); find_visible(says("7% free"), "how much is left"); shot("ai-server-low-memory-settings"); low.unlink(); back()
# Setup again, from Help. What is saved stays, and choosing both here lets the app pick from now on. The pages for keys are blocked again afterwards.
def keys(shown):
    settings(); tap(raised(lambda n: tagged(n,"settings-screens"), "screenshots")); wait(lambda n: tagged(n,"screens-sheet"), "screenshot settings sheet")
    if find_visible(lambda n: tagged(n,"screens-keys"), "pages with keys").get("checked")!=("true" if shown else "false"):
        tap(raised(lambda n: tagged(n,"screens-keys"), "change it")); wait(lambda n: tagged(n,"screens-keys") and n.get("checked")==("true" if shown else "false"), "changed")
    back(); time.sleep(1); go_home()
def raised(predicate, label):
    # The last row on the screen may lie under the phone's own buttons, where a tap goes to them.
    for _ in range(8):
        n = find_visible(predicate, label)
        if int(re.findall(r"\d+",n.get("bounds",""))[3]) < height*85//100: return n
        call("shell","input","swipe",str(width//2),str(height//2),str(width//2),str(height//2 - height//6),"700"); time.sleep(1)
    failure("Control stays at the edge: " + label)
def help_page(): settings(); tap(raised(lambda n: tagged(n,"settings-help"), "Help in settings")); wait(lambda n: tagged(n,"help-setup"), "Help")
step = lambda text: wait(lambda n: tagged(n,"guide-step") and n.get("text")==text, text)
def on(tag, label): tap(wait(lambda n: tagged(n,tag) and n.get("enabled")=="true", label)); time.sleep(1)
def screen(real):
    # The size of an ordinary phone, to compare with the drawings, or the small screen of this emulator.
    global width, height, density
    call("shell","wm","size","1080x2280" if real else "reset"); call("shell","wm","density","420" if real else "reset"); time.sleep(3)
    density = int(re.findall(r"\d+",call("shell","wm","density").decode())[-1])
    width,height = map(int,re.search(r"(\d+)x(\d+)",call("shell","wm","size").decode().strip().splitlines()[-1]).groups())
# Two accounts on one phone. Nothing of one shows in the other, both are as they were after changing, and removing one leaves the other alone.
def text_of(tag): return wait(lambda n: tagged(n,tag), tag).get("text")
def account_row(name): return lambda n: tagged(n,"account-row") and any(c.get("text")==name for c in n.iter("node"))
def change_to(name): go_home(); on("account-button", "accounts"); wait(lambda n: tagged(n,"accounts-sheet"), "list of accounts"); tap(wait(account_row(name), "the account " + name)); wait(starts("You are in " + name), "now in " + name); time.sleep(1)
def typed(): return wait(lambda n: tagged(n,"connected-prompt") and n.get("class")=="android.widget.EditText", "message box").get("text") or ""
def first_as_it_was(): go_home(); assert text_of("home-hero")==first_chat, "the first account has changed"
def disabled(tag): return wait(lambda n: tagged(n,tag), tag).get("enabled")=="false"
empty = "What would you like to do?"
screen(True); go_home(); first_chat = text_of("home-hero"); assert first_chat!=empty
shot("light-account-home"); on("account-button", "accounts"); wait(account_row("GoreeCloud"), "the first account"); wait(starts("Only on this phone"), "says where it lives"); shot("light-accounts-one")
on("account-add", "add an account"); wait(lambda n: tagged(n,"account-where"), "where it lives"); shot("light-account-where"); on("account-phone", "only here"); on("account-where-next", "continue")
assert disabled("account-alone-next"), "nobody is made to understand"; on("account-sure", "understood"); shot("light-account-alone"); on("account-alone-next", "keep it here"); assert disabled("account-save"), "an account without a name"
type_in("account-name","goreecloud"); on("account-save", "a name that is taken"); wait(lambda n: tagged(n,"account-problem"), "refused"); clear_field(find_visible(lambda n: tagged(n,"account-name"), "name")); hide_ime(); type_in("account-name","Personal")
on("account-color-Purple", "color"); on("account-connections", "take the connections along"); shot("light-account-new"); on("account-save", "add it"); wait(starts("You are in Personal"), "in the new account"); shot("light-account-arrived")
assert text_of("home-hero")==empty, "a new account starts empty"; assert not any(tagged(n,"connect-ai") for n in nodes()), "the connections did not come along"
time.sleep(9); assert not any(tagged(n,"account-arrived") for n in nodes()), "the message goes away"
type_in("connected-prompt","only%sfor%smyself"); change_to("GoreeCloud"); shot("light-account-back"); assert "only for myself" not in typed(), "words went to the other account"; first_as_it_was()
change_to("Personal"); assert typed()=="only for myself", "what was typed is gone"; assert text_of("home-hero")==empty
clear_field(wait(lambda n: tagged(n,"connected-prompt") and n.get("class")=="android.widget.EditText", "message box")); hide_ime()
show_panel("chats"); wait(lambda n: tagged(n,"menu-account"), "account in the sidebar"); assert not any(tagged(n,"menu-chat") for n in nodes()), "a chat of the other account"; shot("light-account-sidebar"); back(); time.sleep(1)
call("shell","am","force-stop",package); launch(); wait(home, "home"); go_home(); on("account-button", "accounts"); wait(lambda n: account_row("Personal")(n) and n.get("checked")=="true", "still in the same account after a restart")
call("shell","cmd","uimode","night","yes"); time.sleep(2); shot("dark-accounts-two"); call("shell","cmd","uimode","night","no"); time.sleep(2)
on("account-manage", "manage"); wait(lambda n: tagged(n,"account-page"), "one account"); shot("light-account-page"); on("account-change", "change"); clear_field(find_visible(lambda n: tagged(n,"account-name"), "name")); hide_ime(); type_in("account-name","Private"); on("account-save", "save"); wait(says("Private"), "the new name")
on("account-remove", "remove"); wait(starts("Remove Private?"), "asked first"); shot("light-account-remove"); on("account-keep", "keep"); on("account-remove", "remove again"); on("account-remove-now", "really")
wait(holds("Private was removed from this phone"), "removed"); first_as_it_was(); on("account-button", "accounts"); wait(account_row("GoreeCloud"), "the first account"); assert not any(account_row("Private")(n) for n in nodes()), "removed account still listed"; back(); time.sleep(1); screen(False)
print("PASS: two accounts")
# "Hey GoreeCloud": off until turned on, and then only as far as Android lets it. This test phone has no recognizer for words, so it says so instead of guessing.
def hey_page(): settings(); tap(raised(lambda n: tagged(n,"settings-hey"), "Hey GoreeCloud in settings")); wait(lambda n: tagged(n,"hey-on"), "its page"); time.sleep(1)
listens = lambda: "HeyListening" in call("shell","dumpsys","activity","services",package).decode(); soon = lambda test: any(test() or time.sleep(1) for _ in range(10))  # Android can tell an app late that it was left.
screen(True); assert not listens(), "it listens before anybody asked for it"; hey_page(); shot("light-hey-off")
call("shell","pm","grant",package,"android.permission.RECORD_AUDIO"); on("hey-on", "turn it on"); wait(lambda n: tagged(n,"hey-assistant"), "what is left to do"); shot("light-hey-assistant"); assert not listens(), "it listens without being the assistant"
tap(find_visible(lambda n: tagged(n,"hey-when-open"), "only while the app is open")); assert soon(lambda: listens()), "it does not listen while the app is open"; shot("light-hey-on")
call("shell","input","keyevent","KEYCODE_HOME"); assert soon(lambda: not listens()), "it goes on after the app was left"
call("shell","cmd","role","add-role-holder","android.app.role.ASSISTANT",package); launch(); wait(lambda n: True, "the app is open again"); time.sleep(2); hey_page(); tap(find_visible(lambda n: tagged(n,"hey-when-always"), "always")); time.sleep(3); wait(lambda n: tagged(n,"hey-on") and n.get("checked")=="true", "on"); assert not any(tagged(n,"hey-needs") for n in nodes()), "something is missing"; assert listens(), "the assistant does not listen"
call("shell","cmd","uimode","night","yes"); time.sleep(2); shot("dark-hey-on"); call("shell","cmd","uimode","night","no"); time.sleep(2)
tap(raised(lambda n: tagged(n,"hey-locked"), "on the locked screen")); wait(lambda n: tagged(n,"hey-locked-sheet"), "the two choices"); time.sleep(1); shot("light-hey-locked"); tap(wait(lambda n: tagged(n,"hey-locked-general"), "general questions")); time.sleep(1)
call("shell","input","keyevent","KEYCODE_HOME"); time.sleep(8); assert listens(), "it stops when the app is left"
call("shell","input","keyevent","KEYCODE_ASSIST"); time.sleep(1); size=call("shell","wm","size").decode().split()[-1].split("x"); seen=next((k for k in (nodes() for _ in range(5)) if any(tagged(n,"hey-state") for n in k)), None); assert seen, "the assistant does not open over other apps"; assert any(tagged(n,"hey") and n.get("bounds")=="[0,0][%s,%s]"%tuple(size) for n in seen), "it does not fill the screen"; call("shell","input","keyevent","KEYCODE_HOME"); time.sleep(2); call("shell","input","keyevent","KEYCODE_ASSIST"); time.sleep(3); (Path(os.environ["QA_OUT"])/"hey-listening.png").write_bytes(call("exec-out","screencap","-p")); time.sleep(12); assert not any(tagged(n,"hey") for n in nodes()), "it stays although nobody speaks"
call("shell","cmd","role","remove-role-holder","android.app.role.ASSISTANT",package); launch(); wait(lambda n: True, "the app is open again"); time.sleep(2); hey_page(); on("hey-on", "turn it off"); assert soon(lambda: not listens()), "it listens after it was turned off"; wait(lambda n: tagged(n,"hey-on") and n.get("checked")=="false", "off"); back(); time.sleep(1); go_home(); screen(False)
print("PASS: Hey GoreeCloud")
keys(True); screen(True); help_page(); shot("help"); on("help-setup", "setup again"); wait(lambda n: tagged(n,"guide-welcome"), "the guide begins"); time.sleep(1.5); shot("guide-welcome")
on("guide-start", "begin"); step("Step 1 of 3"); wait(lambda n: tagged(n,"guide-server") and n.get("checked")=="true", "it knows what is used now"); on("guide-both", "both"); step("Step 1 of 4"); time.sleep(1); shot("guide-who")
on("guide-next", "continue"); step("Step 2 of 4"); wait(lambda n: tagged(n,"guide-connected"), "the saved server is there"); time.sleep(1); shot("guide-server"); assert not any(token in n.get("text","") for n in nodes()), "a saved token is shown"
on("guide-next", "continue"); step("Step 3 of 4"); wait(lambda n: tagged(n,"guide-connected"), "the saved key is there"); time.sleep(1); shot("guide-router")
on("guide-next", "continue"); step("Step 4 of 4"); time.sleep(1); shot("guide-away"); on("guide-next", "continue"); wait(lambda n: tagged(n,"guide-ready"), "ready"); time.sleep(1.5); shot("guide-ready"); on("guide-done", "done"); wait(home, "home after setup")
# The app picks: an everyday question goes to the server, and it says so. What needs a stronger model goes out. Nothing can be reached there, so the server takes over.
open_menu("new-chat"); wait(says("Auto"), "the choice is the app's"); asked = len(heard())
ask("What grows in the shade"); answered("Ferns and hostas", "the server answers an everyday question"); assert len(heard())==asked+1
tap(find_visible(lambda n: tagged(n,"connected-answered-by"), "why")); wait(says("Your server is good enough for this, and it costs nothing."), "why the server"); time.sleep(1); shot("pick-why-home"); back(); time.sleep(1)
tap(wait(lambda n: tagged(n,"connected-model-choice"), "who answers")); wait(lambda n: tagged(n,"pick-for-me") and n.get("checked")=="true", "picked for the person"); time.sleep(1); shot("pick-sheet"); back(); time.sleep(1)
ask("Build a website for a bakery"); answered("Hello.", "the server takes over when OpenRouter cannot be reached"); assert len(heard())==asked+2
for _ in range(2): scroll(True); time.sleep(1)
tap([n for n in nodes() if tagged(n,"connected-answered-by")][-1]); wait(says("OpenRouter could not answer, so your server did."), "why it took over"); time.sleep(1); shot("pick-why-over"); back(); time.sleep(1)
# Tips point at the real buttons, and the buttons keep working.
help_page(); on("help-tips", "tips again"); wait(lambda n: tagged(n,"tip-who"), "the first tip"); time.sleep(1); shot("tip-who"); on("tip-next", "next"); wait(lambda n: tagged(n,"tip-add"), "the second tip"); time.sleep(1); shot("tip-add")
call("shell","cmd","uimode","night","yes"); time.sleep(2); wait(lambda n: tagged(n,"tip-add"), "the tip in the dark"); shot("dark-tip-add"); call("shell","cmd","uimode","night","no"); time.sleep(2)
on("tip-next", "next"); time.sleep(1); assert not any(n.get("resource-id","").split("/")[-1].startswith("tip-") for n in nodes()), "a tip without its button"
open_row("What grows in the shade"); wait(lambda n: tagged(n,"tip-room"), "the third tip waits for a chat"); time.sleep(1); shot("tip-room"); on("tip-next", "done"); assert not any(tagged(n,"tip-room") for n in nodes())
help_page(); on("help-widgets", "widgets"); wait(lambda n: tagged(n,"widget-sheet"), "widgets to add"); time.sleep(1); shot("widget-sheet"); back(); time.sleep(1)
# A problem report: nothing leaves without the person, what looks private is left out, and it stays until it is deleted.
help_page(); find_visible(lambda n: tagged(n,"help-report"), "report a problem"); shot("help-report"); [scroll(True) for _ in range(2)]; wait(lambda n: tagged(n,"help-source"), "the source"); shot("help-end"); on("help-version-copy", "copy the version")
on("help-report", "report a problem"); wait(lambda n: tagged(n,"report-read") and n.get("enabled")=="false", "nothing to read yet"); shot("report-empty")
def write(tag, words):
    tap(find_visible(lambda n: tagged(n,tag), tag)); time.sleep(1); call("shell","input","text",words.replace(" ","%s")); wait(lambda n: tagged(n,tag) and n.get("text")==words, tag + " is written"); hide_ime()
write("report-happened", "The answer stopped in the middle of a recipe"); write("report-before", "Asked on 192.168.1.20 and left the app"); write("report-expected", "The whole answer")
tap(find_visible(lambda n: tagged(n,"report-details"), "technical details")); wait(lambda n: tagged(n,"report-details") and n.get("checked")=="true", "details added"); shot("report")
on("report-read", "read it first"); wait(says("This is the whole report"), "the whole report"); time.sleep(1); shot("report-read"); seen = " ".join(n.get("text","") for n in nodes())
assert "192.168" not in seen and "Asked on [left out] and left the app" in seen and "GoreeCloud AI 0.1.34-dev, build 35" in seen, seen
wait(lambda n: tagged(n,"report-covered"), "says that something was left out")
call("shell","cmd","uimode","night","yes"); time.sleep(2); shot("dark-report-read"); call("shell","cmd","uimode","night","no"); time.sleep(2)
on("report-send", "send with another app"); time.sleep(3); assert not any(tagged(n,"report-send") for n in nodes()), "no app was offered"; back(); time.sleep(1)
if not any(tagged(n,"report-send") for n in nodes()): back(); time.sleep(1)
wait(lambda n: tagged(n,"report-send"), "back at the report"); assert not any("was sent" in n.get("text","") for n in nodes()), "claims that it was sent"
back(); wait(lambda n: tagged(n,"report-happened"), "the questions again"); call("shell","am","force-stop",package); launch(); wait(home, "home"); help_page(); find_visible(says("Yours is still here, not deleted"), "the report is kept"); on("help-report", "report again")
wait(lambda n: tagged(n,"report-happened") and n.get("text")=="The answer stopped in the middle of a recipe", "kept words"); [scroll(True) for _ in range(3)]; time.sleep(1); tap(wait(lambda n: tagged(n,"report-delete"), "delete, clear of the button below")); tap(wait(lambda n: dialog_action(n,"Delete"), "really delete")); find_visible(lambda n: tagged(n,"report-happened") and n.get("text")=="", "deleted", down=False)
back(); wait(says("You see everything before it leaves the phone"), "no report left"); back(); go_home()
screen(False); keys(False)
# Back to the server alone for the rest.
open_menu("new-chat"); tap(wait(lambda n: tagged(n,"connected-model-choice"), "who answers")); wait(lambda n: tagged(n,"pick-for-me"), "who answers"); time.sleep(1); tap([n for n in nodes() if tagged(n,"server-model")][1]); time.sleep(1); wait(says("Home"), "only the server")
# A scheduled task that the server answered is on Home until it is read.
open_menu("scheduled"); wait(lambda n: tagged(n,"tasks-page"), "scheduled")
if not any(task_row("Dinner ideas for the week")(n) for n in nodes()) and any(tagged(n,"task-example") for n in nodes()):
    # The second half runs on a phone of its own, where no task was made yet.
    tap(wait(lambda n: tagged(n,"task-example") and any(c.get("text")=="Dinner ideas for the week" for c in n.iter("node")), "an example")); wait(lambda n: tagged(n,"task-title") and n.get("text")=="Dinner ideas for the week", "filled in")
    tap(wait(lambda n: tagged(n,"task-done") and n.get("enabled")=="true", "schedule it"))
tap(next(c for c in find_visible(task_row("Dinner ideas for the week"), "a task").iter("node") if tagged(c,"task-open"))); tap(wait(lambda n: tagged(n,"task-done") and any(c.get("text")=="Run it now" for c in n.iter("node")), "run it now"))
time.sleep(2); call("shell","cmd","jobscheduler","run","-f",package,"19"); time.sleep(14); go_home(); assert not any(start("picture")(n) for n in nodes()), "a picture that the server cannot make"
tap(find_visible(lambda n: tagged(n,"home-ready") and any(c.get("text")=="Ready to read" for c in n.iter("node")), "ready to read")); find_visible(lambda n: "Hello." in n.get("text",""), "its answer"); go_home(); time.sleep(2); assert not any(tagged(n,"home-ready") for n in nodes()), "still new after it was read"; shot("ai-server-dashboard")
open_menu("new-chat"); wait(lambda n: tagged(n,"chat-blank"), "a new chat")
helper.terminate(); helper.wait(20); call("reverse","--remove-all")
ask("Is anybody there"); answered("Your message was not sent anywhere else.", "an unreachable server is never replaced by another AI"); shot("ai-server-away"); assert not any("OpenRouter could not" in n.get("text","") for n in nodes())
# Trying again stays with the server. OpenRouter is asked only by its own button; here it cannot be reached either.
tap(wait(lambda n: tagged(n,"connected-retry") and n.get("enabled")=="true", "try again")); time.sleep(3); answered("Your message was not sent anywhere else.", "still the server"); wait(says("Home"), "still chosen")
tap(wait(lambda n: tagged(n,"ask-openrouter") and n.get("enabled")=="true", "ask OpenRouter")); wait(says("Auto"), "OpenRouter chosen by the person"); time.sleep(4); shot("ai-asked-openrouter")
# The key is removed for good.
ai_page(); wait(says("This app uses OpenRouter."), "OpenRouter in use again")
tap(find_visible(lambda n: n.get("content-desc")=="Change OpenRouter key", "the key's page")); tap(find_visible(button("Remove from this phone"), "remove key"))
wait(says("Remove your OpenRouter key?"), "removal review"); tap(wait(button("Remove"), "confirm removal"))
wait(says("AI is off"), "nothing takes the key's place by itself"); find_visible(says("GoreeCloud AI server"), "the server stays saved"); shot("ai-off")
go_home(); wait(lambda n: tagged(n,"connect-ai"), "AI is off on Home"); shot("ai-off-home"); assert not any(tagged(n,"connected-talk") and n.get("enabled")=="true" for n in nodes())
leave_app(); launch(); wait(lambda n: tagged(n,"connect-ai"), "the removed key does not come back")
# A new phone: the first page asks for nothing, and everything else works without AI.
call("shell","pm","clear",package); launch(); wait(lambda n: tagged(n,"guide-welcome"), "welcome"); time.sleep(2); shot("welcome")
assert not any(tagged(n,"connected-send") or tagged(n,"connected-model") for n in nodes())
on("guide-start", "begin"); step("Step 1 of 3" if any(tagged(n,"guide-server") and n.get("checked")=="true" for n in nodes()) else "Step 1 of 4"); on("guide-server", "only my server"); on("guide-next", "continue"); step("Step 2 of 3"); assert black(), "an access token could be captured"
# Nothing answers at this address. What was typed stays, and it can wait.
tap(wait(lambda n: tagged(n,"guide-address"), "address")); time.sleep(1); call("shell","input","text","http://127.0.0.1:9"); time.sleep(1); hide_ime(); tap(wait(lambda n: tagged(n,"guide-secret"), "token")); time.sleep(1); call("shell","input","text","not-a-token"); time.sleep(1); hide_ime()
on("guide-connect", "connect"); wait(lambda n: tagged(n,"guide-problem") and any(c.get("text")=="Your server did not answer" for c in n.iter("node")), "says that nothing answered"); wait(lambda n: tagged(n,"guide-address") and "127.0.0.1:9" in n.get("text",""), "what was typed stays")
# The app is closed in between and goes on where it was.
call("shell","am","force-stop",package); launch(); step("Step 2 of 3"); on("guide-back", "back"); step("Step 1 of 3"); on("guide-skip", "decide later"); step("Step 3 of 3")
tap(wait(lambda n: tagged(n,"guide-tell") and n.get("checked")=="true", "notifications")); wait(lambda n: tagged(n,"guide-tell") and n.get("checked")=="false", "not now"); on("guide-next", "continue"); wait(lambda n: tagged(n,"guide-ready"), "ready without an AI"); wait(says("AI is off until you connect your own. Everything else works."), "says that AI is off"); time.sleep(1.5); shot("guide-ready-off"); on("guide-done", "look around")
wait(home, "home"); wait(lambda n: tagged(n,"tip-who"), "tips after setup"); on("tip-skip", "skip tips"); assert not any(tagged(n,"tip-who") for n in nodes()); leave_app(); launch(); wait(home, "the guide does not come back"); assert not any(tagged(n,"tip-who") or tagged(n,"guide-welcome") for n in nodes())
ai_page(); wait(says("Connect one of these"), "both choices"); shot("ai-new"); back(); go_home()
# Drafts and tool servers stay reachable without a key.
settings()
tap(find_visible(lambda n: tagged(n,"connected-open-workspace"), "workspace entry"))
wait(lambda n: tagged(n,"hub-screen"), "drafts and tool servers")
# Exercise the real MCP definition -> review path using a reserved invalid domain.
# Cancel the confirmation; do not dispatch any MCP or provider network request.
tap(find_visible(lambda n: tagged(n,"open-connections") and n.get("clickable")=="true", "tool servers"))
wait(lambda n: n.get("text")=="Tool servers" and tagged(n,"open-connections")==False, "tool servers heading")
wait(lambda n: tagged(n,"connections-screen"), "tool servers page")
def enter_field(tag, encoded, expected):
    edit = lambda n: tagged(n,tag) and n.get("class")=="android.widget.EditText"
    tap(find_visible(edit, tag))
    wait(lambda n: edit(n) and n.get("focused")=="true", tag + " focused")
    call("shell","input","text",encoded)
    wait(lambda n: edit(n) and n.get("text")==expected, tag + " exact entered value")
    # Back may leave the screen when no IME is showing. Only dismiss a visible IME.
    ime = call("shell","dumpsys","input_method").decode(errors="replace")
    if re.search(r"\bmInputShown=true\b|\bmIsInputViewShown=true\b",ime):
        call("shell","input","keyevent","KEYCODE_BACK")
    wait(lambda n: tagged(n,"connections-screen"), tag + " still on connection settings")
enter_field("mcp-name","QA%sInventory","QA Inventory")
enter_field("mcp-endpoint","https://example.invalid/mcp","https://example.invalid/mcp")
tap(find_visible(lambda n: tagged(n,"mcp-save") and n.get("enabled")=="true", "save definition"))
wait(lambda n: n.get("text")=="Save this server?", "definition review")
tap(wait(lambda n: dialog_action(n,"Confirm"), "confirm local definition"))
# Another server is saved on this phone too, so take the entry that belongs to this exact definition.
def its_entry():
    top = lambda n: int(re.findall(r"\d+",n.get("bounds"))[1])
    seen = nodes()
    names = [top(n) for n in seen if n.get("text")=="QA Inventory" and n.get("class")!="android.widget.EditText"]
    below = [n for n in seen if names and tagged(n,"mcp-open-discovery") and n.get("enabled")=="true" and top(n)>names[0]]
    return min(below, key=top, default=None)
for _ in range(8): scroll(False)
for _ in range(10):
    entry = its_entry()
    if entry is not None: break
    scroll(True); time.sleep(0.5)
else: failure("discovery entry")
tap(entry)
wait(lambda n: n.get("text")=="MCP tool discovery", "inventory screen")
wait(lambda n: n.get("text")=="QA Inventory", "exact saved definition")
wait(lambda n: n.get("text")=="https://example.invalid/mcp", "exact reviewed endpoint")
tap(find_visible(lambda n: tagged(n,"mcp-review-discovery") and n.get("enabled")=="true", "review discovery"))
wait(lambda n: n.get("text")=="Request MCP tool inventory?", "explicit review")
tap(wait(lambda n: dialog_action(n,"Cancel"), "cancel discovery"))
wait(lambda n: tagged(n,"mcp-review-discovery"), "review dismissed")
assert not any("Inventory received" in n.get("text","") or "Requesting tool names" in n.get("text","") for n in nodes())
# No actual or synthetic token is entered through the UI. Verify an empty
# credential cannot be reviewed and disabling bearer mode returns to anonymous.
bearer=lambda n: tagged(n,"mcp-use-bearer") and n.get("clickable")=="true"
tap(find_visible(bearer,"optional bearer mode",down=False))
find_visible(lambda n: tagged(n,"mcp-access-token"), "secure token field")
find_visible(lambda n: tagged(n,"mcp-review-discovery") and n.get("enabled")=="false",
             "empty bearer token denies review")
tap(find_visible(bearer,"return to anonymous",down=False))
find_visible(lambda n: tagged(n,"mcp-review-discovery") and n.get("enabled")=="true",
             "anonymous review restored")
call("shell","input","keyevent","KEYCODE_BACK")
wait(lambda n: tagged(n,"connections-screen"), "return to definitions")
Path(os.environ["QA_OUT"],"connected-smoke.txt").write_text("PASS: key-only setup, back leaves the app, screenshots in both themes, reply details, original text, encrypted backup, wrong passphrase refusal, restore, text export, sidebar, dashboard, private chat, prompt library, tool permissions that survive a restart, refused and unreachable tool servers, tool uses, pictures chosen, offered, refused offline and kept with their chat, documents written, saved, undone, made from a reply and deleted, scheduled tasks made, kept, set again after an update, run without a connection and deleted, Smart Router limits, project creation, color, icon search, instructions, files added, shown and switched, chat pinned and moved, project deletion keeping its chats, search, draft into the message box, saved chat import, open, rename, delete and persistence, wrong-format refusal, saved key reopen, optional manual fields, key removal, empty-send denial, saved MCP definition, scoped discovery screen, cancelled approval, empty bearer denial and restored anonymous mode, two accounts that never mix, change without loss, survive a restart and are removed alone; no network request attempted.\n")
print("PASS: connected candidate offline smoke")
PY_CONNECTED
  if [[ "$part" == chats ]]; then exit 0; fi
  "$adb" -s "$serial" install "$seed_apk"
  "$adb" -s "$serial" shell am instrument -w -r -e class com.goreecloud.ai.preview.WidgetTapTest,com.goreecloud.ai.preview.AccountsTest,com.goreecloud.ai.preview.HeyRuntimeTest,com.goreecloud.ai.preview.SignInRuntimeTest,com.goreecloud.ai.preview.KeepingTest,com.goreecloud.ai.preview.ToolServiceRuntimeTest,com.goreecloud.ai.preview.ChatListTest,com.goreecloud.ai.preview.MadeFileRuntimeTest,com.goreecloud.ai.preview.ProjectOwnRuntimeTest,com.goreecloud.ai.preview.DataRuleRuntimeTest \
    -e gcConnectedFixture disposable-connected-chats "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/widget-taps.txt"
  grep -F 'OK (36 tests)' "$out/widget-taps.txt"
  # The app keeps an account on the real server program. Afterwards the server itself is asked what it holds.
  python3 -c 'import cryptography' || python3 -m pip install --user --break-system-packages --only-binary=:all: --require-hashes -r requirements-test.txt
  keep="$RUNNER_TEMP/gcai-account-server"
  python3 scripts/qa_account_server.py "$keep" > "$keep.ready" & helper=$!
  for _ in $(seq 40); do [[ -s "$keep.ready" ]] && break; sleep 0.5; done
  read -r port pass < "$keep.ready"
  "$adb" -s "$serial" reverse tcp:8481 "tcp:$port"
  "$adb" -s "$serial" shell am instrument -w -r -e class com.goreecloud.ai.preview.KeepingTest#theRealServerKeepsTheSame -e gcAccountServer http://127.0.0.1:8481 -e gcAccountPass "$pass" \
    -e gcConnectedFixture disposable-connected-chats "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/account-server.txt"
  grep -F 'OK (1 test)' "$out/account-server.txt"
  curl -fsS -H "Authorization: Bearer $pass" "http://127.0.0.1:$port/v1/account" | tee "$out/account-server-holds.json" | python3 -c '
import json, sys
counts = json.load(sys.stdin)["data"]["counts"]
assert counts["chat"] == 1 and counts["message"] == 4 and all(counts[kind] for kind in ("project", "file", "document", "prompt", "task", "tool", "setting", "memory")) and "secret" not in counts, counts
print("PASS: the real server holds the account")'
  kill "$helper"; wait "$helper" || true
  exit 0
fi
if [[ "$mode" == upgrade ]]; then
  : "${GC_UPGRADE_BASELINE_APK:?}"
  baseline="$GC_UPGRADE_BASELINE_APK"
  test -s "$baseline"
  tools="$ANDROID_HOME/build-tools/36.0.0"
  "$tools/aapt" dump badging "$baseline" > "$out/baseline-badging.txt"
  "$tools/aapt" dump badging "$apk" > "$out/candidate-badging.txt"
  grep -F "package: name='com.goreecloud.ai.preview' versionCode='5' versionName='0.1.4-dev'" "$out/baseline-badging.txt"
  grep -F "package: name='com.goreecloud.ai.preview' versionCode='35' versionName='0.1.34-dev'" "$out/candidate-badging.txt"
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
      -e gcUpgradeFixture disposable-build5-to-build25 \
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
  verify_upgrade_test verifyCurrentBuild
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
        menu=next((n for n in app_nodes if n.get("resource-id","").split("/")[-1]=="open-navigation"),None)
        nav=next((n for n in app_nodes if n.get("text")=="Projects"),None)
        if nav is not None or menu is not None:
            import re
            target=nav if nav is not None else menu
            x1,y1,x2,y2=map(int,re.findall(r"\d+",target.get("bounds","")))
            subprocess.check_output(adb+["shell","input","tap",str((x1+x2)//2),str((y1+y2)//2)],timeout=30)
            time.sleep(1)
            continue
        assert "Your local projects" in labels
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
# Process loss: this runs before the ordinary workspace seed on the same guarded fresh emulator.
for boundary in JOURNAL_COMMITTED TURN_WRITTEN TURN_COMMITTED; do
  nonce="$(openssl rand -hex 8)"
  [[ "$nonce" =~ ^[0-9a-f]{16}$ ]]
  loss_test=( -e class "$pkg.ConversationProcessLossTest" -e gcLossFixture fresh-hosted-emulator
    -e gcLossNonce "$nonce" -e gcLossBoundary "$boundary" )
  writer_log="$out/loss-$boundary-writer.txt"
  : > "$writer_log"
  timeout 100s "$adb" -s "$serial" shell am instrument -w -r "${loss_test[@]}" \
    -e gcLossPhase writer "$pkg.test/androidx.test.runner.AndroidJUnitRunner" > "$writer_log" 2>&1 &
  writer_job=$!
  marker=""
  for attempt in $(seq 1 100); do
    marker="$(tr -d '\r' < "$writer_log" | sed -n 's/^INSTRUMENTATION_STATUS: gcai_loss=//p' | tail -1)"
    [[ -z "$marker" ]] || break
    kill -0 "$writer_job" || break
    sleep 0.2
  done
  [[ "$marker" =~ ^$nonce:$boundary:([0-9]+):2:([a-z]+):([0-3])$ ]]
  writer_pid="${BASH_REMATCH[1]}"
  echo "Recovery SQLite at $boundary: schema=2 journal=${BASH_REMATCH[2]} sync=${BASH_REMATCH[3]}"
  [[ "$("$adb" -s "$serial" shell pidof "$pkg" | tr -d '\r')" == "$writer_pid" ]]
  "$adb" -s "$serial" shell am force-stop "$pkg"
  for attempt in $(seq 1 40); do
    still="$("$adb" -s "$serial" shell pidof "$pkg" | tr -d '\r' || true)"
    [[ -n "$still" ]] || break
    sleep 0.25
  done
  [[ -z "$still" ]]
  wait "$writer_job" || true
  verify_log="$out/loss-$boundary-verify.txt"
  timeout 60s "$adb" -s "$serial" shell am instrument -w -r "${loss_test[@]}" \
    -e gcLossPhase verify -e gcLossWriterPid "$writer_pid" \
    "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$verify_log"
  grep -F 'OK (1 test)' "$verify_log"
  if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$verify_log"; then exit 1; fi
  echo "PASS: fresh-process save recovery after $boundary without replay"
done
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.WorkspaceRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/instrumentation.txt"
grep -F 'OK (1 test)' "$out/instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/instrumentation.txt"; then
  echo 'Instrumentation reported a failure'; exit 1
fi
# Permissions, access keys, documents, scheduled tasks and the separation of accounts on real Android storage, and one message that takes several tool steps. No network.
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.ToolStorageRuntimeTest,$pkg.ToolTurnRuntimeTest,$pkg.TaskStoreRuntimeTest,$pkg.AccountSpaceRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/tools-instrumentation.txt"
grep -F 'OK (13 tests)' "$out/tools-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/tools-instrumentation.txt"; then exit 1; fi
# OpenRouter wire-format fixture only; no Internet permission, real key or provider request.
# Read-only catalog fixtures; no credentials, HTTP requests or actual catalog data.
# MCP inventory parser fixture; no endpoint contact or credentials.
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.McpInventoryRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/mcp-inventory-instrumentation.txt"
grep -F 'OK (1 test)' "$out/mcp-inventory-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/mcp-inventory-instrumentation.txt"; then
  echo 'MCP inventory fixture reported a failure'; exit 1
fi
# Encrypted saved chats: real Keystore, damage handling, largest chat and older-format import.
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.ProjectFilesRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/project-files-instrumentation.txt"
grep -F 'OK (5 tests)' "$out/project-files-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/project-files-instrumentation.txt"; then exit 1; fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.ChatLibraryRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/chat-library-instrumentation.txt"
grep -F 'OK (3 tests)' "$out/chat-library-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/chat-library-instrumentation.txt"; then
  echo 'Saved chat fixture reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.OpenRouterCatalogRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/openrouter-catalog-instrumentation.txt"
grep -F 'OK (1 test)' "$out/openrouter-catalog-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/openrouter-catalog-instrumentation.txt"; then
  echo 'OpenRouter catalog fixture reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.OpenRouterReplyRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/openrouter-reply-instrumentation.txt"
grep -F 'OK (7 tests)' "$out/openrouter-reply-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/openrouter-reply-instrumentation.txt"; then
  echo 'OpenRouter response fixture reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.LocalAssistantTurnRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/local-assistant-turn-instrumentation.txt"
grep -F 'OK (1 test)' "$out/local-assistant-turn-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/local-assistant-turn-instrumentation.txt"; then
  echo 'Local assistant instrumentation reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.PersonalConversationRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/personal-conversation-instrumentation.txt"
grep -F 'OK (1 test)' "$out/personal-conversation-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/personal-conversation-instrumentation.txt"; then
  echo 'Conversation instrumentation reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.CompletedTurnReviewRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/completed-turn-review-instrumentation.txt"
grep -F 'OK (1 test)' "$out/completed-turn-review-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/completed-turn-review-instrumentation.txt"; then
  echo 'Completed turn review instrumentation reported a failure'; exit 1
fi
"$adb" -s "$serial" shell am instrument -w -r -e class "$pkg.LocalAssistantSaveRuntimeTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee "$out/local-assistant-save-instrumentation.txt"
grep -F 'OK (1 test)' "$out/local-assistant-save-instrumentation.txt"
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$out/local-assistant-save-instrumentation.txt"; then
  echo 'Assistant save integration instrumentation reported a failure'; exit 1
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
        menu=next((n for n in app_nodes if n.get("resource-id","").split("/")[-1]=="open-navigation"),None)
        nav=next((n for n in app_nodes if n.get("text")=="Projects"),None)
        if nav is not None or menu is not None:
            if nav is None:
                assert any("What would you like to work on?" in x for x in labels)
                assert any("Offline preview" in x for x in labels)
                Path(os.environ["QA_OUT"],"home-screen.png").write_bytes(call("exec-out","screencap","-p"))
            target=nav if nav is not None else menu
            x1,y1,x2,y2=map(int,re.findall(r"\d+",target.get("bounds","")))
            call("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
            time.sleep(1)
            continue
        assert any("GoreeCloud AI" in x for x in labels)
        assert "Your local projects" in labels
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

# Dedicated conversation-library checks use foreground admission before every
# gesture. Do not continue swiping the launcher if the app leaves the foreground.
def conversation_failure(description):
    out=Path(os.environ["QA_OUT"])
    for filename,args in [
        ("conversation-failure-activity.txt",("shell","dumpsys","activity","activities")),
        ("conversation-failure-crash.txt",("shell","logcat","-b","crash","-d","-t","120")),
        ("conversation-failure.png",("exec-out","screencap","-p")),
    ]:
        try:
            (out/filename).write_bytes(call(*args))
        except (OSError,subprocess.SubprocessError):
            pass
    try:
        call("shell","uiautomator","dump",remote)
        (out/"conversation-failure.xml").write_bytes(call("exec-out","cat",remote))
    except (OSError,subprocess.SubprocessError):
        pass
    raise SystemExit("Conversation UI not verified: "+description)

def conversation_foreground(description):
    for _ in range(3):
        rows=call("shell","dumpsys","activity","activities").decode().splitlines()
        if any("topResumedActivity=" in row and pkg+"/" in row and "MainActivity" in row for row in rows):
            return
        time.sleep(.5)
    conversation_failure("app not foreground: "+description)

def conversation_tag(node,tag):
    return node.get("resource-id","").split("/")[-1]==tag

def conversation_action(node,label):
    return node.get("clickable")=="true" and any(
        child.get("text")==label for child in node.iter("node"))

def conversation_wait(predicate,description,swipe=None,click=False):
    for _ in range(8):
        conversation_foreground(description)
        try:
            nodes=workspace_nodes()
        except (subprocess.SubprocessError,ET.ParseError):
            time.sleep(1)
            continue
        if not nodes:
            conversation_failure("no app accessibility nodes: "+description)
        node=next((n for n in nodes if predicate(n)),None)
        direction=swipe
        if node is not None:
            if not click:
                return node
            bounds=re.findall(r"\d+",node.get("bounds",""))
            if len(bounds)!=4:
                conversation_failure("invalid action bounds: "+description)
            x1,y1,x2,y2=map(int,bounds)
            if not (0<=x1<x2<=width and 0<=y1<y2<=height):
                conversation_failure("empty or out-of-screen action: "+description)
            y=(y1+y2)//2
            # Do not tap a clipped node's center near the OS gesture zones.
            if height//10<=y<=height*9//10:
                conversation_foreground(description)
                tap(node)
                return node
            if swipe is not None:
                direction=up if y<height//10 else down
        if direction:
            conversation_foreground(description)
            call("shell","input","swipe",*direction)
        time.sleep(1)
    conversation_failure(description)

def conversation_click(predicate,description,swipe=None):
    return conversation_wait(predicate,description,swipe,click=True)

def conversation_checkpoint(name):
    conversation_foreground(name)
    Path(os.environ["QA_OUT"],name+".png").write_bytes(call("exec-out","screencap","-p"))

def open_seeded_conversation(prefix, verify_detail_rotation=False):
    conversation_click(lambda n:conversation_action(n,"Home"),prefix+": return to Home",up)
    conversation_wait(lambda n:n.get("text")=="What would you like to work on?",prefix+": Home page",up)
    conversation_click(lambda n:conversation_tag(n,"open-navigation"),prefix+": open navigation drawer",up)
    conversation_click(lambda n:conversation_tag(n,"open-personal-conversations") and n.get("clickable")=="true",
                       prefix+": open personal conversation library",down)
    conversation_wait(lambda n:n.get("text")=="Local only · Synthetic data only",prefix+": library page",up)
    conversation_checkpoint(prefix+"-library")
    search = lambda n: conversation_tag(n,"conversation-title-filter") and n.get("class")=="android.widget.EditText"
    clear_search = lambda n: conversation_tag(n,"clear-conversation-title-filter") and n.get("clickable")=="true"
    conversation_click(search,prefix+": focus title search",up)
    if verify_detail_rotation:
        call("shell","input","text","sYnThEtIc%sB")
        conversation_wait(lambda n:search(n) and n.get("text")=="sYnThEtIc B",
                          prefix+": case-insensitive title filter entered")
    else:
        call("shell","input","text","Reply%sB")
        conversation_wait(lambda n:n.get("text")=="No conversations match that title.",
                          prefix+": reply content does not match a title search")
        conversation_click(clear_search,prefix+": clear title filter",up)
        conversation_wait(lambda n:conversation_action(n,"Synthetic B"),
                          prefix+": saved conversation restored after clearing",down)
    conversation_click(lambda n:conversation_action(n,"Synthetic B"),prefix+": open independent saved conversation",down)
    conversation_wait(lambda n:n.get("text")=="Reply B",prefix+": read previously saved synthetic reply",down)
    conversation_checkpoint(prefix+"-saved-exchange")
    if not verify_detail_rotation:
        conversation_click(lambda n:conversation_action(n,"Check save status"),prefix+": explicit recovery lookup",up)
        unknown = "Unconfirmed saves: 1. Check saved exchanges before trying again."
        conversation_wait(lambda n:n.get("text")==unknown+" Confirmed saves: 1.",
                          prefix+": confirmed and unknown saves are distinguished",down)
        conversation_click(lambda n:conversation_action(n,"Dismiss one confirmed save notice"),
                           prefix+": explicit dismissal of confirmed notice",up)
        conversation_wait(lambda n:n.get("text")=="Confirmed notice dismissed. "+unknown,
                          prefix+": unknown notice survives confirmed dismissal",down)
        conversation_click(lambda n:conversation_action(n,"Check save status"),prefix+": verify renewed recovery lookup",up)
        conversation_wait(lambda n:n.get("text")==unknown,prefix+": dismissal persists",down)
        conversation_wait(lambda n:n.get("text")=="Reply B",prefix+": existing reply preserved after dismissal",down)
        conversation_wait(lambda n:n.get("text")=="Confirmed fixture reply",
                          prefix+": confirmed reply preserved after dismissal",down)
        print("PASS: confirmed notice dismissal preserves the saved exchange and unknown attempt")
    if verify_detail_rotation:
        conversation_click(lambda n:conversation_tag(n,"conversation-title") and n.get("class")=="android.widget.EditText",
                           prefix+": edit the conversation title before rotation",up)
        call("shell","input","keyevent","KEYCODE_MOVE_END")
        call("shell","input","text","%sunsaved")
        conversation_wait(lambda n:conversation_tag(n,"conversation-title")
                          and n.get("text")=="Synthetic B unsaved",
                          prefix+": verify unsaved edit before rotation",up)
        rotate_and_return()
        conversation_wait(lambda n:n.get("text")=="Reply B",prefix+": same saved reply after detail rotation",down)
        conversation_wait(lambda n:conversation_tag(n,"conversation-title")
                          and n.get("text")=="Synthetic B unsaved",
                          prefix+": title draft survives rotation",up)
        conversation_wait(lambda n:n.get("text")=="Synthetic B" and n.get("class")!="android.widget.EditText",
                          prefix+": displayed saved title unchanged",up)
        print("PASS: saved conversation detail and unsaved title survive rotation without a write")
    conversation_click(lambda n:conversation_action(n,"All conversations"),prefix+": return to conversation list",up)
    if verify_detail_rotation:
        conversation_wait(lambda n:n.get("text")=="Discard unsaved edits?",prefix+": explicit discard confirmation")
        conversation_click(lambda n:conversation_action(n,"Confirm"),prefix+": discard the unsaved title")
    conversation_wait(lambda n:n.get("text")=="Personal conversations",prefix+": list restored",up)
    if verify_detail_rotation:
        conversation_wait(lambda n:n.get("text")=="Synthetic B",prefix+": saved title remains unchanged",down)
        conversation_wait(lambda n:search(n) and n.get("text")=="sYnThEtIc B",
                          prefix+": in-memory filter survives detail rotation",up)
        conversation_click(clear_search,prefix+": restore unfiltered list",up)
        print("PASS: title search survives detail rotation and can be cleared")

# Isolate the simple read/navigation case before the existing long rotation flow.
# Restore the project list and still repeat library navigation after rotation below.
open_seeded_conversation("fresh")
conversation_click(lambda n:conversation_action(n,"Synthetic B"),"reopen saved conversation to reuse its prompt",down)
conversation_wait(lambda n:n.get("text")=="Reply B","locate first saved turn",down)
conversation_click(lambda n:conversation_tag(n,"reuse-conversation-prompt-0")
                   and n.get("enabled")=="true","copy only the saved prompt",down)
conversation_wait(lambda n:n.get("text")=="Reuse this prompt?","explicit prompt-only review")
conversation_click(lambda n:conversation_action(n,"Confirm"),"confirm prompt reuse")
conversation_wait(lambda n:conversation_tag(n,"home-draft-editor") and n.get("text")=="First B",
                  "Home draft contains only the saved prompt",up)
conversation_wait(lambda n:conversation_tag(n,"home-save-draft") and n.get("enabled")=="false",
                  "reused prompt has no project destination",down)
conversation_click(lambda n:conversation_tag(n,"open-navigation"),"open navigation with an unsaved draft",up)
conversation_click(lambda n:conversation_tag(n,"open-personal-conversations") and n.get("clickable")=="true",
                   "browse saved conversations without discarding a Home draft",down)
conversation_wait(lambda n:conversation_tag(n,"home-draft-open-in-library"),
                  "library shows the uncommitted Home draft is still open",up)
conversation_click(lambda n:conversation_action(n,"Synthetic B"),"open history while the Home draft is held",down)
conversation_wait(lambda n:conversation_tag(n,"reuse-conversation-prompt-0") and n.get("enabled")=="false",
                  "saved prompt cannot overwrite the held Home draft",down)
conversation_click(lambda n:conversation_action(n,"All conversations"),"return to library",up)
conversation_click(lambda n:conversation_action(n,"Home"),"return to existing Home draft",up)
conversation_wait(lambda n:conversation_tag(n,"home-draft-editor") and n.get("text")=="First B",
                  "Home draft is unchanged after browsing history",up)
print("PASS: browsing saved conversations preserves the Home draft and prevents prompt overwrite")
conversation_click(lambda n:conversation_tag(n,"open-navigation"),"fresh: open drawer to restore project list",up)
conversation_click(lambda n:conversation_tag(n,"open-projects") and n.get("clickable")=="true",
                   "fresh: restore project list",up)
conversation_wait(lambda n:n.get("text")=="Discard unsaved edits?","reused prompt was not saved")
conversation_click(lambda n:conversation_action(n,"Confirm"),"discard only the unsaved prompt copy")
conversation_wait(lambda n:n.get("text")=="Your local projects","fresh: project list restored",up)
print("PASS: independent saved conversation opens from fresh Home and returns to project list")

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
wait_node(lambda n:tagged(n,"home-destination-result-summary") and n.get("text")=="No matching destination projects.",
          "unmatched destination summary",down)
assert not any(n.get("resource-id","").split("/")[-1].startswith("home-destination-option-")
               for n in workspace_nodes()), "Unexpected selectable destination"
def clear_destination_action(n):
    return (tagged(n,"home-clear-destination-filter") and n.get("clickable")=="true"
            and n.get("content-desc")=="Clear destination filter")
tap(wait_node(clear_destination_action, "labelled clear action in destination field",up))
def destination(n, name):
    return (n.get("resource-id","").split("/")[-1].startswith("home-destination-option-") and
            n.get("clickable")=="true" and
            any(child.get("text")==name for child in n.iter("node")))
wait_node(lambda n:destination(n,"QA Alpha"),"clear restores first destination",down)
wait_node(lambda n:destination(n,"QA Beta"),"clear restores second destination",down)
wait_node(lambda n:tagged(n,"home-destination-result-summary") and n.get("text")=="Showing 8 of 9 projects",
          "clear replaces the no-match summary with the first-batch count",up)
tap(wait_node(lambda n:tagged(n,"home-show-more-destinations"),"load ninth project without using search",down))
wait_node(lambda n:destination(n,"QA Fixture 7"),"ninth project becomes selectable",down)
assert not any(tagged(n,"home-show-more-destinations") for n in workspace_nodes()), "Show more remains on final batch"
wait_node(lambda n:tagged(n,"home-destination-result-summary") and n.get("text")=="Showing 9 of 9 projects",
          "expanded destination count includes the ninth visible project",up)
tap(wait_node(lambda n:tagged(n,"home-collapse-destinations") and n.get("clickable")=="true",
              "find the collapse action beside the picker header",up))
wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
          "collapse stays in the destination picker")
wait_node(lambda n:tagged(n,"home-destination-result-summary") and n.get("text")=="Showing 8 of 9 projects",
          "collapsed results report the restored count")
assert not any(tagged(n,"home-collapse-destinations") or tagged(n,"home-draft-editor") for n in workspace_nodes()), \
    "Collapse must remove itself without returning to the home draft editor"
assert not any(destination(n,"QA Fixture 7") for n in workspace_nodes()), "Collapse leaves the ninth option visible"
tap(wait_node(lambda n:tagged(n,"home-show-more-destinations"),"pagination remains available after collapse",down))
wait_node(lambda n:destination(n,"QA Fixture 7"),"ninth project can be revealed again",down)
call("shell","input","keyevent","KEYCODE_BACK")
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reopen project picker after pagination",up))
wait_node(lambda n:tagged(n,"home-show-more-destinations"),"reopen resets the visible project batch",down)
assert not any(destination(n,"QA Fixture 7") for n in workspace_nodes()), "Last-batch project stayed expanded"
tap(wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
              "filter remains reachable after clear",up))
call("shell","input","text","Alpha")
wait_node(lambda n:tagged(n,"home-destination-result-summary") and n.get("text")=="2 matching projects",
          "name and description both match before ranking")
wait_node(lambda n:destination(n,"QA Alpha"),"name match is visible first")
ranked=workspace_nodes()
visible_options=[n for n in ranked if destination(n,"QA Alpha") or destination(n,"QA Beta")]
assert visible_options and destination(visible_options[0],"QA Alpha"), "Name match must precede description match"
tap(wait_node(clear_destination_action,"clear ranking query",up))
tap(wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
              "refocus after ranking check",up))
call("shell","input","text","aLpHa%szZ")
wait_node(lambda n:n.get("text")=="No matching destination projects.",
          "every search term must match the project name",down)
tap(wait_node(clear_destination_action,"clear multiword miss",up))
tap(wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
              "refocus destination filter",up))
call("shell","input","text","DeScRiPtIoN%s%saLpHa%sQa")
print("PASS: clear destination filter restores both options without selecting one")
wait_node(lambda n:tagged(n,"home-destination-result-summary") and n.get("text")=="1 matching project",
          "singular destination result summary",down)
alpha=wait_node(lambda n:destination(n,"QA Alpha"),
                "mixed-case words across project name and description reveal only the matching destination",down)
assert any(child.get("text")=="Synthetic description" for child in alpha.iter("node")), "Project description missing from matching option"
assert not any(destination(n,"QA Beta") for n in workspace_nodes())
tap(alpha)
print("PASS: home destination search narrows choices before explicit selection")
tap(wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText","landing composer",down))
call("shell","input","text","Temporary%sdraft")
tap(wait_node(lambda n:tagged(n,"home-clear-draft-text"),"clear home draft text",down))
wait_node(lambda n:n.get("text")=="Clear this draft?","home clear confirmation")
tap(wait_node(lambda n:n.get("text")=="Cancel","cancel clearing the home draft"))
wait_node(lambda n:tagged(n,"home-draft-editor") and "Temporary draft" in n.get("text",""),
          "cancel keeps unsaved home text",up)
tap(wait_node(lambda n:tagged(n,"home-clear-draft-text"),"request clearing again",down))
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm home draft text clear"))
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText"
          and "Temporary draft" not in n.get("text",""),"confirm clears only text",up)
wait_node(lambda n:n.get("text")=="Project: QA Alpha","home clear retains explicit project",down)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="false","empty draft cannot save",down)
print("PASS: cancelling clear preserves text; confirming clears text and retains destination")
tap(wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText",
              "reuse cleared landing composer",up))
call("shell","input","text","Landing%ssynthetic%sdraft")
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reopen picker with pending draft",down))
wait_node(lambda n:tagged(n,"home-close-destination-picker"),"explicit close project picker",down)
picker_nodes=workspace_nodes()
assert any(tagged(n,"home-destination-filter") for n in picker_nodes)
assert any(n.get("text")=="Your draft text is kept while you choose." for n in picker_nodes)
assert not any(tagged(n,"home-draft-editor") or tagged(n,"home-save-draft") for n in picker_nodes)
assert not any(n.get("text") in {"Home","Projects","Recent projects"} or tagged(n,"open-projects") or tagged(n,"open-navigation")
               for n in picker_nodes), "Home navigation took space inside the focused destination picker"
assert sum(n.get("text")=="QA Alpha" for n in picker_nodes)==1, "Expected one visible QA Alpha option"
assert any(destination(n,"QA Alpha") and any(c.get("text")=="Current destination" for c in n.iter("node"))
           for n in picker_nodes), "Current destination label missing from selected row"
assert not any(destination(n,"QA Beta") and any(c.get("text")=="Current destination" for c in n.iter("node"))
               for n in picker_nodes), "Unselected row marked current"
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
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reopen picker to change destination",up))
tap(wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("class")=="android.widget.EditText",
              "filter new destination",up))
call("shell","input","text","Beta")
tap(wait_node(lambda n:destination(n,"QA Beta"),"request destination change",down))
wait_node(lambda n:n.get("text")=="Change draft destination?","destination change confirmation")
tap(wait_node(lambda n:n.get("text")=="Cancel","cancel destination change"))
wait_node(lambda n:tagged(n,"home-destination-filter") and n.get("text")=="Beta",
          "cancel leaves the picker and search intact",up)
tap(wait_node(lambda n:destination(n,"QA Beta"),"retry destination change without retyping",down))
wait_node(lambda n:n.get("text")=="Change draft destination?","retry destination confirmation")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm destination change"))
wait_node(lambda n:n.get("text")=="Project: QA Beta","confirmed destination is selected",up)
wait_node(lambda n:tagged(n,"home-draft-editor") and "Landing synthetic draft" in n.get("text",""),
          "confirmation preserves unsaved text",up)
print("PASS: cancel preserves filtered choices; confirmation changes only the destination")
tap(wait_node(lambda n:tagged(n,"home-clear-project"),"clear destination without discarding text",down))
wait_node(lambda n:tagged(n,"home-draft-editor") and "Landing synthetic draft" in n.get("text",""),
          "clear project preserves the home draft",up)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="false",
          "saving disabled until explicit destination chosen",down)
wait_node(lambda n:tagged(n,"home-draft-destination-hint") and n.get("text")=="Save to Personal drafts, or choose a project.",
          "explain why draft save is disabled",down)
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"reselect project after clear",up))
tap(wait_node(lambda n:destination(n,"QA Alpha"),"select destination for preserved text",down))
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true","reselecting enables draft save",down)
assert not any(tagged(n,"home-draft-destination-hint") for n in workspace_nodes()), "Destination hint remained after selection"
print("PASS: clearing the destination preserves text and explains how to re-enable save")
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
Path(os.environ["QA_OUT"],"compose-workspace.png").write_bytes(call("exec-out","screencap","-p"))

# Explicitly reset only this synthetic preview in the already verified disposable fresh AVD.
assert os.environ["QA_SERIAL"]=="emulator-5556"
assert call("shell","getprop","ro.kernel.qemu").decode().strip()=="1"
assert call("emu","avd","name").decode().splitlines()[0]=="GoreeCloud_AI_QA_API36"
assert call("shell","pm","clear",pkg).decode().strip()=="Success"
# The reset removed every database, including the conversation seeded for the fresh phase.
# Re-seed only the personal-conversation fixture; project and draft stores must stay empty.
seed=call("shell","am","instrument","-w","-r","-e","class",pkg+".PersonalConversationRuntimeTest",
          pkg+".test/androidx.test.runner.AndroidJUnitRunner")
Path(os.environ["QA_OUT"],"post-reset-personal-conversation-instrumentation.txt").write_bytes(seed)
seed_text=seed.decode(errors="replace")
if "OK (1 test)" not in seed_text or re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED",seed_text):
    raise SystemExit("Disposable conversation fixture failed after reset")
call("shell","am","force-stop",pkg)
if "Status: ok" not in call("shell","am","start","-W","-n",pkg+"/.MainActivity").decode():
    raise SystemExit("Disposable workspace did not relaunch after reset")
def wait_rotation(*allowed):
    for _ in range(8):
        try:
            call("shell","uiautomator","dump",remote)
            if ET.fromstring(call("exec-out","cat",remote)).get("rotation") in allowed:
                return
        except (subprocess.SubprocessError, ET.ParseError):
            pass
        time.sleep(1)
    raise SystemExit("Disposable emulator did not reach expected rotation")
def rotate_and_return():
    try:
        call("shell","wm","user-rotation","lock","1")
        wait_rotation("1","3")
    finally:
        call("shell","wm","user-rotation","lock","0")
    wait_rotation("0")
tap(wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText",
              "Home editor with no projects",up))
call("shell","input","text","Synthetic%spersonal%sdraft")
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="Synthetic personal draft",
          "Home draft ready for the Personal destination")
tap(wait_node(lambda n:tagged(n,"home-save-personal-draft") and n.get("enabled")=="true",
              "explicit Personal destination from Home",down))
wait_node(lambda n:n.get("text")=="Save personal draft?","explicit personal save confirmation")
tap(wait_node(lambda n:n.get("text")=="Cancel","cancel personal save"))
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="Synthetic personal draft",
          "cancel keeps the Home draft",up)
tap(wait_node(lambda n:tagged(n,"home-save-personal-draft") and n.get("enabled")=="true",
              "choose Personal again",down))
wait_node(lambda n:n.get("text")=="Save personal draft?","review Personal destination")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm personal save"))
wait_node(lambda n:tagged(n,"personal-drafts"),"open Personal drafts after explicit save",up)
wait_node(lambda n:n.get("text")=="Synthetic personal draft" and n.get("class")!="android.widget.EditText",
          "independent saved draft",down)
Path(os.environ["QA_OUT"],"personal-drafts.png").write_bytes(call("exec-out","screencap","-p"))
tap(wait_node(lambda n:n.get("text")=="Home","leave personal drafts",up))
tap(wait_node(lambda n:tagged(n,"open-navigation"),"open navigation drawer",up))
tap(wait_node(lambda n:tagged(n,"open-personal-drafts"),"reopen independent workspace",down))
wait_node(lambda n:n.get("text")=="Synthetic personal draft" and n.get("class")!="android.widget.EditText",
          "personal draft persists across navigation",down)
tap(wait_node(lambda n:tagged(n,"personal-draft-filter") and n.get("class")=="android.widget.EditText",
              "focus independent draft filter",up))
call("shell","input","text","NoSuchPersonalDraft")
wait_node(lambda n:n.get("text")=="No matching personal drafts.","filter hides nonmatching Personal drafts",down)
tap(wait_node(lambda n:tagged(n,"clear-personal-draft-filter"),"clear the Personal draft filter",up))
wait_node(lambda n:n.get("text")=="Synthetic personal draft" and n.get("class")!="android.widget.EditText",
          "clearing the filter restores the saved Personal draft",down)
tap(wait_node(lambda n:n.get("text")=="Edit personal draft","edit saved personal draft",down))
tap(wait_node(lambda n:tagged(n,"personal-draft-editor") and n.get("class")=="android.widget.EditText",
              "focus personal editor",up))
call("shell","input","keyevent","KEYCODE_MOVE_END")
call("shell","input","text","%srevised")
wait_node(lambda n:tagged(n,"personal-draft-editor") and n.get("text")=="Synthetic personal draft revised",
          "personal unsaved edit before rotation",up)
rotate_and_return()
wait_node(lambda n:tagged(n,"personal-draft-editor") and n.get("text")=="Synthetic personal draft revised",
          "personal unsaved text survives rotation",up)
wait_node(lambda n:n.get("text")=="Editing a saved personal draft","personal edit identity survives rotation",up)
wait_node(lambda n:n.get("text")=="Synthetic personal draft" and n.get("class")!="android.widget.EditText",
          "rotation did not implicitly update stored personal draft",down)
tap(wait_node(lambda n:tagged(n,"personal-save-draft") and n.get("enabled")=="true",
              "explicit update of original personal draft",up))
wait_node(lambda n:n.get("text")=="Update personal draft?","review retained personal edit")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm personal update"))
wait_node(lambda n:n.get("text")=="Synthetic personal draft revised" and n.get("class")!="android.widget.EditText",
          "retained edit updates original personal record",down)
print("PASS: personal draft text and edit identity survive rotation without implicit persistence")
tap(wait_node(lambda n:n.get("text")=="Copy to Home editor","explicit copy of saved Personal draft",down))
wait_node(lambda n:n.get("text")=="Copy to Home editor?","review Personal copy")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm Personal copy"))
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="Synthetic personal draft revised",
          "Personal text is editable at Home",up)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="false",
          "copied draft has no project destination",down)
tap(wait_node(lambda n:tagged(n,"open-navigation"),"open navigation drawer",up))
tap(wait_node(lambda n:tagged(n,"open-personal-drafts"),"return to Personal after making an unsaved copy",down))
wait_node(lambda n:n.get("text")=="Discard unsaved edits?","only the Home copy needs discarding")
tap(wait_node(lambda n:n.get("text")=="Confirm","discard only the Home copy"))
wait_node(lambda n:n.get("text")=="Synthetic personal draft revised" and n.get("class")!="android.widget.EditText",
          "Personal original remains intact after discarding the copy",down)
print("PASS: explicitly copy a Personal draft to Home without changing its original or choosing a project")
tap(wait_node(lambda n:n.get("text")=="Remove personal draft","remove personal draft",down))
wait_node(lambda n:n.get("text")=="Remove personal draft?","explicit personal removal")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm personal removal"))
wait_node(lambda n:n.get("text")=="No saved personal drafts.","independent draft removed",down)
tap(wait_node(lambda n:n.get("text")=="Home","return to empty project workspace",up))
print("PASS: independent personal draft save, reopen and removal before first project creation")
tap(wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText",
              "first-run draft editor",up))
call("shell","input","text","First%slocal%sdraft")
def open_first_project():
    tap(wait_node(lambda n:tagged(n,"home-draft-project"),"draft destination with no projects",down))
    return wait_node(lambda n:tagged(n,"home-new-destination-name") and n.get("class")=="android.widget.EditText",
                     "inline project creation")
tap(open_first_project())
call("shell","input","text","Discarded%sproject%sname")
wait_node(lambda n:tagged(n,"home-new-destination-name") and n.get("text")=="Discarded project name",
          "pending name remains in the dialog")
tap(wait_node(lambda n:n.get("text")=="Cancel","cancel first project creation"))
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="First local draft",
          "cancel keeps the unsaved first draft",up)
empty_name=open_first_project()
assert empty_name.get("text","") in {"","Project name"}, "Cancelled project name leaked into the next attempt"
wait_node(lambda n:tagged(n,"home-create-destination-confirm") and n.get("enabled")=="false",
          "blank project name cannot be submitted")
tap(empty_name)
call("shell","input","text","QA%sFirst")
tap(wait_node(lambda n:tagged(n,"home-create-destination-confirm") and n.get("enabled")=="true",
              "create first destination"))
wait_node(lambda n:n.get("text")=="Project: QA First","new project is selected on Home",down)
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="First local draft",
          "create project keeps text unsaved on Home",up)
tap(wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true","save first draft explicitly",down))
wait_node(lambda n:n.get("text")=="Save local draft?","first draft still requires save confirmation")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm first local save"))
wait_node(lambda n:n.get("text")=="First local draft" and n.get("class")!="android.widget.EditText",
          "first draft saved into the newly created project",down)
print("PASS: inline first-project creation preserves the composer until explicit save")
Path(os.environ["QA_OUT"],"first-project-workspace.png").write_bytes(call("exec-out","screencap","-p"))
tap(wait_node(lambda n:n.get("text")=="All projects","leave first saved project",up))
tap(wait_node(lambda n:n.get("text")=="Home","return to Home for another local draft",up))
tap(wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("class")=="android.widget.EditText",
              "new local draft editor",down))
call("shell","input","text","Second%slocal%sdraft")
tap(wait_node(lambda n:tagged(n,"home-draft-project"),"open picker with an existing destination",down))
def open_new_destination():
    tap(wait_node(lambda n:tagged(n,"home-create-destination-from-picker"),"create from existing picker",down))
    return wait_node(lambda n:tagged(n,"home-new-destination-name") and n.get("class")=="android.widget.EditText",
                     "new destination name from picker")
open_new_destination()
tap(wait_node(lambda n:n.get("text")=="Cancel","cancel new destination"))
wait_node(lambda n:destination(n,"QA First"),"cancel returns to the same existing project picker",down)
tap(open_new_destination())
call("shell","input","text","QA%sSecond")
tap(wait_node(lambda n:tagged(n,"home-create-destination-confirm") and n.get("enabled")=="true",
              "create another destination"))
wait_node(lambda n:n.get("text")=="Project: QA Second","second project selected on Home",down)
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="Second local draft",
          "draft survives creation of a second project",up)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true",
          "new destination still requires an explicit save",down)
print("PASS: create or cancel a new destination without losing the current draft")

# This device check follows the exact disposable-AVD admission above.
rotate_and_return()
wait_node(lambda n:tagged(n,"home-draft-editor") and n.get("text")=="Second local draft",
          "unsaved Home draft survives rotation in memory",up)
wait_node(lambda n:n.get("text")=="Project: QA Second","explicit destination survives rotation",down)
wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true",
          "rotation did not save or clear the draft",down)
print("PASS: Home draft and destination remain available across Android rotation")
tap(wait_node(lambda n:tagged(n,"home-save-draft") and n.get("enabled")=="true","save second draft to test editing",down))
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm second draft save"))
tap(wait_node(lambda n:n.get("text")=="Edit saved draft","edit the second project's saved row",down))
tap(wait_node(lambda n:n.get("class")=="android.widget.EditText" and n.get("text")=="Second local draft",
              "focus saved draft editor",up))
call("shell","input","keyevent","KEYCODE_MOVE_END")
call("shell","input","text","%srevised")
wait_node(lambda n:n.get("class")=="android.widget.EditText" and n.get("text")=="Second local draft revised",
          "verify unsaved edit before rotation",up)
rotate_and_return()
wait_node(lambda n:n.get("class")=="android.widget.EditText" and n.get("text")=="Second local draft revised",
          "unsaved saved-draft edit survives rotation",up)
wait_node(lambda n:n.get("text")=="Editing a saved draft","edit identity survives rotation",up)
wait_node(lambda n:n.get("text")=="Second local draft" and n.get("class")!="android.widget.EditText",
          "stored draft was not implicitly updated",down)
tap(wait_node(lambda n:tagged(n,"draft-save-action") and n.get("enabled")=="true","update the original explicitly",up))
wait_node(lambda n:n.get("text")=="Update saved draft?","review retained edit before saving")
tap(wait_node(lambda n:n.get("text")=="Confirm","confirm retained update"))
wait_node(lambda n:n.get("text")=="Second local draft revised" and n.get("class")!="android.widget.EditText",
          "retained edit updates the original",down)
print("PASS: project draft edit identity and text survive rotation without an implicit write")
conversation_click(lambda n:conversation_action(n,"All projects"),"leave project for conversation library",up)
conversation_wait(lambda n:n.get("text")=="Your local projects","post-rotation project list",up)
open_seeded_conversation("post-rotation", verify_detail_rotation=True)
conversation_click(lambda n:conversation_tag(n,"conversation-title") and n.get("class")=="android.widget.EditText",
                   "new conversation title",up)
call("shell","input","text","QA%sConversation")
conversation_click(lambda n:conversation_tag(n,"save-conversation-title") and n.get("enabled")=="true",
                   "create conversation",down)
conversation_wait(lambda n:n.get("text")=="Create local conversation?","explicit create confirmation")
conversation_click(lambda n:conversation_action(n,"Confirm"),"confirm conversation creation")
conversation_wait(lambda n:n.get("text")=="No saved exchanges.","new conversation does not fabricate replies",down)
conversation_click(lambda n:conversation_tag(n,"conversation-title") and n.get("class")=="android.widget.EditText",
                   "rename conversation title",up)
call("shell","input","keyevent","KEYCODE_MOVE_END")
call("shell","input","text","%srenamed")
conversation_click(lambda n:conversation_tag(n,"save-conversation-title") and n.get("enabled")=="true",
                   "rename conversation",down)
conversation_wait(lambda n:n.get("text")=="Rename conversation?","explicit rename confirmation")
conversation_click(lambda n:conversation_action(n,"Confirm"),"confirm rename")
conversation_wait(lambda n:n.get("text")=="QA Conversation renamed" and n.get("class")!="android.widget.EditText",
                  "renamed title visible",up)
conversation_click(lambda n:conversation_tag(n,"remove-conversation"),"remove selected conversation",down)
conversation_wait(lambda n:n.get("text")=="Remove conversation?","explicit removal confirmation")
conversation_click(lambda n:conversation_action(n,"Confirm"),"confirm removal")
conversation_wait(lambda n:n.get("text")=="Synthetic B","other conversation remains",down)
assert not any(n.get("text")=="QA Conversation renamed" for n in workspace_nodes())
print("PASS: conversation library reads saved exchange, creates and renames title explicitly, and removes selected conversation only")
PY_UI
"$adb" -s "$serial" exec-out screencap -p > "$out/new-destination-workspace.png"
printf '%s\n' "$expected" > "$out/installed-apk-sha256.txt"
