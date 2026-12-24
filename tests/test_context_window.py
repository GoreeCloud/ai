import time
import tkinter as tk

import pytest

from goreecloud_ai import context_window
from goreecloud_ai.accounts import Account
from goreecloud_ai.context_window import ContextWindow, RESULTS, files, size, when
from test_context_link import ctx  # noqa: F401  (the same stand-ins)


@pytest.fixture
def window(ctx, monkeypatch):
    import os
    monkeypatch.setattr(context_window, "SETTLE_MS", 150)
    root = tk.Tk()
    opened = []

    def show(mode="good", on=True, connect=True):
        if connect:
            ctx.connect(mode, on=on)
        w = ContextWindow(root, ctx.store, "home", os.environ)
        opened.append(w)
        root.update()
        return w
    show.root = root
    yield show
    if opened and opened[0].busy != "closed":
        until(root, lambda: opened[0].busy not in ("find", "answer"))
        root.destroy()


def until(root, done, seconds=20):
    end = time.monotonic() + seconds
    while not done():
        assert time.monotonic() < end, "The window did not get there in time"
        root.update()
        time.sleep(0.005)


def ask(w, question="Where are the tents?"):
    w.entry.delete("1.0", "end")
    w.entry.insert("1.0", question)
    w.find_button.invoke()
    until(w.root, lambda: w.busy != "find")


def ready(w):
    until(w.root, lambda: w.settle is None)


def shown(w):
    """Every word on the screen."""
    found = []

    def look(widget):
        for child in widget.winfo_children():
            kind = child.winfo_class()
            if kind in ("TLabel", "TButton"):
                found.append(str(child.cget("text")) or str(w.root.getvar(str(child.cget("textvariable")))) if str(child.cget("textvariable")) or child.cget("text") else "")
            elif kind == "Text":
                found.append(child.get("1.0", "end-1c"))
            elif kind == "Treeview":
                found.extend(str(v) for row in child.get_children() for v in child.item(row, "values"))
            look(child)
    look(w.root)
    return "\n".join(found)


def test_a_person_sees_everything_and_allows_it_once(ctx, window):
    w = window()
    ask(w)
    assert w.busy == "review" and ctx.server.seen == [] and ctx.states() == ["started"]
    text = shown(w)
    assert "Send 2 files to the model?" in text and "local-model at http://127.0.0.1" in text
    assert "house\nRule to follow\n8 bytes" in text and "trip\nInformation\n24 bytes" in text
    ready(w)
    w.yes_button.invoke()
    until(w.root, lambda: not w.busy)
    [body] = ctx.server.seen
    [message] = body["messages"]
    # What was on the screen is exactly what went out.
    assert message["content"] in text and "tools" not in body
    assert w.reply.get("1.0", "end-1c") == "In the garage.\\u001b[2J"
    assert ctx.states() == ["answered"] and "The model got 2 files." in shown(w)
    # The next question asks again.
    w.home()
    assert w.entry.get("1.0", "end-1c") == ""
    ask(w)
    assert w.busy == "review" and len(ctx.server.seen) == 1


def test_parts_of_a_file(ctx, window):
    w = window("search")
    ask(w)
    text = shown(w)
    assert "Send 2 files to the model?" in text and "trip, lines 3 to 4 of 9\nInformation\n14 bytes" in text and "trip, lines 7 to 7 of 9" in text
    ready(w)
    w.yes_button.invoke()
    until(w.root, lambda: not w.busy)
    assert "The model got 2 files." in shown(w)
    w.record()
    assert "house, trip\n" in shown(w)


def test_no_file_matches(ctx, window):
    w = window("search-rules")
    ask(w)
    text = shown(w)
    assert "No file matches your question" in text and "Only your rules would go to the model." in text and "Send 1 file" not in text
    w.no_button.invoke()
    assert w.entry.get("1.0", "end-1c") == "Where are the tents?" and ctx.states() == ["declined"] and ctx.server.seen == []


def test_no_is_the_safe_choice(ctx, window):
    w = window()
    ask(w)
    assert w.root.focus_lastfor() == w.no_button
    w.no_button.invoke()
    assert ctx.states() == ["declined"] and not w.busy and "Nothing was sent." in shown(w)
    assert w.entry.get("1.0", "end-1c") == "Where are the tents?"
    ask(w)
    w.root.focus_force()
    w.root.event_generate("<Escape>")
    w.root.update()
    assert ctx.states() == ["declined", "declined"]
    ask(w)
    w.close()
    assert ctx.states() == ["declined"] * 3 and ctx.server.seen == []


def test_an_early_click_does_not_send(ctx, window, monkeypatch):
    w = window()
    monkeypatch.setattr(context_window, "SETTLE_MS", 60000)
    ask(w)
    assert str(w.yes_button["state"]) == "disabled"
    w.yes_button.invoke()
    w.send()
    assert w.busy == "review" and ctx.server.seen == []
    w.decline()
    # Leaving the screen also ends the wait, so it cannot reach a later screen.
    assert w.settle is None


def test_the_switch_in_the_window(ctx, window):
    w = window()
    ask(w)
    w.switch_button.invoke()
    assert ctx.states() == ["stopped"] and "Context is off. Nothing was sent." in shown(w)
    assert ctx.link.status("home")["on"] is False and str(w.find_button["state"]) == "disabled"
    calls = len(ctx.calls)
    w.find()  # Even without the button.
    until(w.root, lambda: w.busy != "find")
    assert "Context is off for this profile" in shown(w) and len(ctx.calls) == calls and ctx.server.seen == []
    w.switch_button.invoke()
    assert ctx.link.status("home")["on"] and str(w.find_button["state"]) == "normal"


def test_the_switch_somewhere_else(ctx, window):
    w = window()
    ask(w)
    ready(w)
    ctx.link.switch("home", False)
    w.yes_button.invoke()
    until(w.root, lambda: not w.busy)
    assert ctx.states() == ["stopped"] and ctx.server.seen == []
    assert "nothing was sent to the model" in shown(w) and "Context is off" in shown(w)


def test_turning_off_while_the_model_answers(ctx, window):
    ctx.server.delay = 0.5
    w = window()
    ask(w)
    ready(w)
    w.yes_button.invoke()
    until(w.root, lambda: ctx.server.seen)
    w.switch_button.invoke()
    assert "The model already has the files" in shown(w)
    until(w.root, lambda: not w.busy)
    assert ctx.states() == ["answered"] and str(w.reply.get("1.0", "2.0")).startswith("In the garage.")


def test_a_changed_profile_gets_nothing(ctx, window, monkeypatch):
    w = window()
    ask(w)
    ready(w)
    other = Account("home", "home", w.profile.endpoint, "another-model")
    monkeypatch.setattr(ctx.store, "get", lambda account: other)
    w.yes_button.invoke()
    until(w.root, lambda: not w.busy)
    assert ctx.states() == ["failed"] and ctx.server.seen == [] and "Account changed" in shown(w)


def test_problems_are_told_and_the_question_stays(ctx, window):
    w = window("refuses")
    ask(w)
    assert "Context gave nothing. context refused\\u001b the request" in shown(w) and ctx.states() == ["refused"]
    assert w.entry.get("1.0", "end-1c") == "Where are the tents?"
    ask(w, " \n")
    assert "nonempty" in shown(w) and ctx.states() == ["refused"]


def test_a_model_that_fails(ctx, window):
    ctx.server.status = 500
    w = window()
    ask(w)
    ready(w)
    w.yes_button.invoke()
    until(w.root, lambda: not w.busy)
    assert ctx.states() == ["unanswered"] and w.entry.get("1.0", "end-1c") == "Where are the tents?"


def test_an_unexpected_fault_does_not_freeze_the_window(ctx, window, monkeypatch):
    w = window()
    monkeypatch.setattr(context_window.Question, "prepare", lambda *_: 1 / 0)
    ask(w)
    assert not w.busy and "Something unexpected happened" in shown(w)


def test_hidden_characters_are_spelled_out(ctx, window):
    w = window()
    ask(w, "Where\u202e are\x1b they?")
    assert "Where\\u202e are\\u001b they?" in shown(w)


def test_closing_while_the_model_answers_asks_first(ctx, window, monkeypatch):
    from tkinter import messagebox
    ctx.server.delay = 0.5
    w = window()
    ask(w)
    ready(w)
    w.yes_button.invoke()
    asked = []
    monkeypatch.setattr(messagebox, "askyesno", lambda *a, **k: asked.append(k["default"]))
    w.close()
    assert asked == ["no"] and w.busy == "answer"
    until(w.root, lambda: not w.busy)
    assert ctx.states() == ["answered"]


def test_connecting(ctx, window):
    w = window(connect=False)
    assert "Connect to Context" in shown(w) and not w.switch_button.winfo_ismapped()
    w.connect_button.invoke()
    assert "as a full path" in shown(w)
    for name, value in (("program", ctx.program), ("home", ctx.dir / "good"), ("key_file", ctx.dir / "agent.key")):
        w.fields[name].insert(0, str(value))
    w.connect_button.invoke()
    w.root.update()
    # Connecting does not turn it on.
    assert ctx.link.status("home")["on"] is False and w.switch_button.winfo_ismapped()
    assert str(w.find_button["state"]) == "disabled" and ctx.calls == []
    w.setup()
    assert str(ctx.program) in shown(w)
    w.disconnect_button.invoke()
    assert ctx.link.status("home") == {"connected": False, "on": False} and "Disconnected." in shown(w)


def test_the_record(ctx, window, monkeypatch):
    from tkinter import messagebox
    w = window()
    w.entry.insert("1.0", "half a question")
    w.record_button.invoke()
    assert "Nothing yet." in shown(w) and str(w.clear_button["state"]) == "disabled"
    w.home()
    assert w.entry.get("1.0", "end-1c") == "half a question"
    ask(w)
    w.decline()
    w.record_button.invoke()
    assert "Not sent. You said no\nhouse, trip" in shown(w) and "Where are the tents?" not in shown(w)
    monkeypatch.setattr(messagebox, "askyesno", lambda *a, **k: False)
    w.clear_button.invoke()
    assert len(ctx.states()) == 1
    monkeypatch.setattr(messagebox, "askyesno", lambda *a, **k: True)
    w.clear_button.invoke()
    assert ctx.states() == [] and "Nothing yet." in shown(w)


def test_every_result_has_words():
    from goreecloud_ai.context_link import NOT_SENT, WAS_SENT
    assert set(RESULTS) == set(NOT_SENT + WAS_SENT)
    assert all(RESULTS[s].startswith("Not sent") for s in NOT_SENT) and all(RESULTS[s].startswith("Sent") for s in WAS_SENT)


def test_words(monkeypatch):
    monkeypatch.setenv("TZ", "America/Chicago")
    time.tzset()
    try:
        assert when("2026-12-23T10:12:00Z") == "2026-12-23 04:12"
    finally:
        monkeypatch.undo()
        time.tzset()
    assert (size(999), size(1540), files(1), files(3)) == ("999 bytes", "1.5 KB", "1 file", "3 files")


@pytest.mark.parametrize("theme", ["light", "dark"])
def test_colors_can_be_read(theme):
    page, field, text, quiet, line, strong, onstrong, on, off = context_window.COLORS[theme]

    def light(color):
        parts = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
        r, g, b = [p / 12.92 if p <= 0.04045 else ((p + 0.055) / 1.055) ** 2.4 for p in parts]
        return 0.2126 * r + 0.7152 * g + 0.0722 * b

    def ratio(a, b):
        a, b = sorted((light(a), light(b)), reverse=True)
        return (a + 0.05) / (b + 0.05)
    for front, back in ((text, page), (text, field), (quiet, page), (quiet, field), (on, page), (off, page), (onstrong, strong), (text, line)):
        assert ratio(front, back) >= 4.5, (front, back)


def test_the_command(ctx, monkeypatch):
    seen = []
    monkeypatch.setattr(context_window, "launch", lambda *a, **k: seen.append((a[1], k)))
    assert ctx.run("context-window", "--id", "home", "--theme", "dark")[0] == 0
    assert seen == [("home", {"theme": "dark"})]


def test_no_desktop(ctx, monkeypatch):
    monkeypatch.delenv("DISPLAY", raising=False)
    code, out, err = ctx.run("context-window", "--id", "home")
    assert code == 1 and "no desktop" in err


def test_the_official_icon(window):
    import hashlib
    from goreecloud_ai import icons
    # Exact copies from GoreeCloud/brand-assets. A new icon needs the founder's approval first.
    assert {size: hashlib.sha256((icons.FOLDER / f"icon-{size}.png").read_bytes()).hexdigest() for size in icons.SIZES} == {
        32: "58c3ad34147d91b2a276304cfb60aa8475390d1bb429b9c208251277e5f06de8",
        48: "d7f40a6aaedc96f9d0fee9e5a03e9bc6f3eaa73effd26f8f3c6405fd0dcec6dc",
        128: "4c6a1ace628af124a2e95a4c6fa091f6b5482e5e8354487f5948e8ad78f2eb6b"}
    w = window()
    assert {size: (p.width(), p.height()) for size, p in w.pictures.items()} == {32: (32, 32), 48: (48, 48), 128: (128, 128)}
    assert any(child.winfo_class() == "TLabel" and str(w.pictures[48]) in str(child.cget("image")) for frame in w.root.winfo_children() for child in frame.winfo_children())


def test_a_missing_picture_does_not_stop_the_window(window, monkeypatch, tmp_path):
    from goreecloud_ai import icons
    monkeypatch.setattr(icons, "FOLDER", tmp_path)
    w = window()
    assert w.pictures == {} and "Your question" in shown(w)
