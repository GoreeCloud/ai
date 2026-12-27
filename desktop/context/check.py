"""Drive the real window and the real desk behind it with the tests' stand-ins.

Run from the repository: python3 desktop/context/check.py desktop/context/build/tests/robot [folder for pictures]
"""
import http.server
import os
import pathlib
import sys
import tempfile
import threading

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT), str(ROOT / "tests")]
import test_context_link as t  # noqa: E402
from goreecloud_ai.accounts import Account, AccountStore  # noqa: E402
from goreecloud_ai.context_link import ContextLink  # noqa: E402
from goreecloud_ai.context_window import launch  # noqa: E402
from goreecloud_ai.history import HistoryError  # noqa: E402

robot, pictures = os.path.abspath(sys.argv[1]), pathlib.Path(sys.argv[2]).absolute() if sys.argv[2:] else None
done = []


def play(name, steps, mode="search", on=True, connect=True, theme=None, delay=0, states=None, sent=None, room=None):
    folder = pathlib.Path(tempfile.mkdtemp(prefix="gcai-window-"))
    server = http.server.HTTPServer(("127.0.0.1", 0), t.Model)
    server.seen, server.status, server.delay, server.room = [], 200, delay, room
    threading.Thread(target=server.serve_forever, daemon=True).start()
    store = AccountStore(folder / "state")
    store.add(Account("home", "Home", f"http://127.0.0.1:{server.server_port}", "qwen3-4b"))
    program = folder / "gc-context"
    program.write_text(t.PROGRAM)
    program.chmod(0o755)
    link = ContextLink(store)
    if connect:
        link.connect("home", program=str(program), home=str(folder / mode), key_file=str(folder / "agent.key"))
        link.switch("home", on)
    text = "\n".join(s.strip() for s in steps.strip().splitlines()).replace("$DIR", str(folder))
    lines = []
    for line in text.splitlines():
        if line.startswith("shot "):
            if pictures is None:
                continue
            line = f"shot {pictures}/{name}-{line[5:]}.png"
        lines.append(line)
    (folder / "steps").write_text("\n".join(lines))
    env = {**os.environ, "GCAI_CONTEXT_WINDOW": robot, "GCAI_ACCOUNT_TOKEN_HOME": "token", "ROBOT": str(folder / "steps")}
    print("==", name, flush=True)
    try:
        launch(store, "home", env, theme)
    except HistoryError as problem:
        sys.exit(f"{name}: {problem}")
    got = [r["state"] for r in link.records("home")]
    if states is not None and got != states:
        sys.exit(f"{name}: states {got}")
    if sent is not None and len(server.seen) != sent:
        sys.exit(f"{name}: the model was asked {len(server.seen)} times")
    server.shutdown()
    server.server_close()
    done.append(name)
    return link


play("ask-and-send", """
    screen ask
    focus question
    enabled find no
    type question Where are the tents?
    enabled find yes
    shot ask
    click find
    screen review
    focus no
    enabled yes no
    click yes
    pause 200
    screen review 100
    pause 900
    enabled yes yes
    shot review
    click choice-exact
    text exact Tents: garage.
    shot exact
    click yes
    screen answer
    text answer In the garage.
    click copy
    clipboard In the garage.
    shot answer
    click again
    screen ask
    text question
    shot again
""", states=["answered"], sent=1)
play("say-no", """
    screen ask
    type question Where are the tents?
    key Ctrl+Return
    screen review
    key Escape
    screen ask
    text question Where are the tents?
    text ask-note Nothing was sent.
    click find
    screen review
    pause 900
    key Return
    screen ask
    click find
    screen review
    click nav-record
    screen record
    click nav-ask
    screen ask
    text question Where are the tents?
    click find
    screen review
    click switch
    screen ask
    text ask-note Context is off. Nothing was sent.
    enabled find no
    shot off
    click find
    pause 200
    screen ask 100
""", states=["stopped", "declined", "declined", "declined"], sent=0)
play("nothing-found", """
    screen ask
    type question Who won the chess championship?
    click find
    screen nothing
    focus no
    enabled yes no
    shot rules
    pause 900
    click yes
    screen answer
""", mode="search-rules", states=["answered"], sent=1)
play("nothing-at-all", """
    screen ask
    type question Who won the chess championship?
    click find
    screen nothing
    absent yes
    shot none
    click no
    screen ask
    text question Who won the chess championship?
""", mode="search-none", states=["refused"], sent=0)
play("refused", """
    screen ask
    type question Where are the tents?
    click find
    text ask-note Context gave nothing. context refused\\u001b the request
    shot note
""", mode="refuses", states=["refused"], sent=0)
play("changed-on-the-way", """
    screen ask
    type question Where are the tents?
    click find
    text ask-note This answer was changed on the way, so it was thrown away. Nothing was sent to the AI. Try once more. If it happens again, turn Context off and check what sits between this app and Context.
    text question Where are the tents?
    shot note
    size 960 680
    pause 200
    whole result
    room question-room 40
    shot small
    click nav-record
    screen record
    whole result
    shot small-record
""", mode="changed", states=["refused"], sent=0)
play("busy", """
    screen ask
    type question Where are the tents?
    click find
    text ask-note Context is busy because too many questions came at once. Nothing was sent to the AI. Try again in a few seconds.
    enabled find yes
    shot note
""", mode="busy", states=["refused"], sent=0)
play("drive-away", """
    screen ask
    type question Where are the tents?
    click find
    text ask-note Context cannot check your files in GoreeCloud Drive right now, and its copies could be out of date. Nothing was sent to the AI. Try again in a few minutes.
    enabled find yes
    shot note
""", mode="away", states=["refused"], sent=0)
play("drive-shut", """
    screen ask
    type question Where are the tents?
    click find
    text ask-note Context cannot read one of your approved files in GoreeCloud Drive any more. Nothing was sent to the AI. To see which file and why, an administrator can run: sudo gc-context status
    shot note
    size 960 680
    pause 200
    whole result
    room question-room 40
    shot small
""", mode="shut", states=["refused"], sent=0)
play("rules-left-out", """
    screen ask
    type question Where are the tents?
    click find
    screen review
    text review-note 3 more parts of your rules match too. The model will not see them.
    pause 900
    shot review
    size 960 680
    pause 200
    shot small
    size 1180 760
    click yes
    screen answer
    text answer-note The model did not see 3 parts of your rules that match this question.
    pause 200
    shot answer
""", mode="search-parts", states=["answered"], sent=1)
play("how-much", """
    screen ask
    click nav-connection
    screen connection
    shot normal
    click choice-16384
    pause 200
    shot more
    size 960 680
    pause 200
    shot small
    click nav-ask
    screen ask
    type question Where are the tents?
    click find
    screen review
    text review-note This model has room for less, so Context was asked for 8 KB. 3 more parts of your rules match too. The model will not see them.
    pause 200
    shot notes
    size 1180 760
    pause 200
    shot notes-wide
""", mode="search-parts", states=["declined"], sent=0, room=4780)
play("refused-in-words", """
    screen ask
    type question Where are the tents?
    click find
    text ask-note Context refused this question. Nothing was sent to the AI. Check that your files are approved. The 4 KB chosen under Connection may also be more than your policy allows, or too little for your rules.
    shot note
    size 960 680
    pause 200
    whole result
    room question-room 40
    shot small
""", mode="refused", states=["refused"], sent=0)
play("close-while-waiting", """
    screen ask
    type question Where are the tents?
    click find
    screen review
    pause 900
    click yes
    screen answering
    shot waiting
    close
    focus message-no
    shot asks
    click message-no
    screen answer
    close
    gone
""", delay=3, states=["answered"], sent=1)
play("close-on-review", """
    screen ask
    type question Where are the tents?
    click find
    screen review
    close
    gone
""", states=["declined"], sent=0)
play("connect", """
    screen connect
    absent switch
    shot empty
    click connect
    text connect-note as a full path
    type program $DIR/gc-context
    type home $DIR/search
    type key_file $DIR/agent.key
    shot filled
    click connect
    screen ask
    enabled find no
    click switch
    type question Tents?
    enabled find yes
    click nav-connection
    screen connection
    shot connected
    click disconnect
    screen connect
""", connect=False, states=[], sent=0)
link = play("record", """
    screen ask
    type question Where are the tents?
    click find
    screen review
    key Escape
    screen ask
    click nav-record
    screen record
    shot one
    click clear
    focus message-no
    key Escape
    click clear
    click message-yes
    absent clear
    shot empty
    click nav-settings
    screen settings
    shot settings
    click choice-dark
    pause 150
    shot dark
    click details
    clipboard GoreeCloud AI, in development
""", states=[], sent=0)
play("dark-and-small", """
    screen ask
    type question Where are the tents?
    size 960 680
    shot ask
    click find
    screen review
    pause 900
    shot review
    click yes
    screen answer
    shot answer
    click nav-record
    screen record
    shot record
    click nav-connection
    screen connection
    shot connection
    click nav-settings
    screen settings
    shot settings
""", theme="dark", states=["answered"], sent=1)
print("WINDOW-CHECK-DONE", len(done))
