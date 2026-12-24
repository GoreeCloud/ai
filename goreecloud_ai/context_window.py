"""A window to ask with GoreeCloud Context: see the files, then allow or refuse.

It uses the same steps as `chat --context`. Work that can wait runs in a thread
that gets plain data and never touches Tk.
"""
import calendar
import gc
import time
from queue import Empty, Queue
from threading import Thread

from . import icons
from .accounts import AccountError
from .context_link import ContextLink, Question, names, place, readable, visible
from .gateway import GatewayError
from .history import HistoryError

PROBLEMS = (AccountError, HistoryError, GatewayError)
# A click or key press meant for the previous screen must not allow anything.
SETTLE_MS = 700
RESULTS = {
    "answered": "Sent, and answered",
    "unanswered": "Sent, but no answer came",
    "sent": "Sent, then interrupted",
    "declined": "Not sent. You said no",
    "stopped": "Not sent. Context was turned off",
    "refused": "Not sent. Context gave nothing",
    "failed": "Not sent. Something went wrong",
    "started": "Not sent. It was interrupted",
}
# page, field, text, quiet text, line, strong, text on strong, on, off
COLORS = {
    "light": ("#F6F7FB", "#FFFFFF", "#172033", "#4B566B", "#C9D1E0", "#2F4FA8", "#FFFFFF", "#1B6B3A", "#8A3B12"),
    "dark": ("#141A29", "#1F2739", "#F1F5F9", "#B4BFD3", "#3D4A66", "#A9C0FF", "#10182B", "#7FD9A0", "#FFB68A"),
}


def size(count):
    return f"{count} bytes" if count < 1000 else f"{count / 1000:.1f} KB"


def when(stamp):
    return time.strftime("%Y-%m-%d %H:%M", time.localtime(calendar.timegm(time.strptime(stamp, "%Y-%m-%dT%H:%M:%SZ"))))


def files(count):
    return "1 file" if count == 1 else f"{count} files"


def _work(job, results):
    try:
        results.put((job(), None))
    except PROBLEMS as problem:
        results.put((None, str(problem)))
    except Exception:
        results.put((None, "Something unexpected happened. Look at the record to see what was sent."))


class ContextWindow:
    def __init__(self, root, accounts, account, env, theme="light"):
        import tkinter as tk
        from tkinter import font, ttk
        self.tk, self.ttk, self.root = tk, ttk, root
        self.accounts, self.account, self.env = accounts, account, env
        self.link, self.profile = ContextLink(accounts), accounts.get(account)
        self.question, self.busy, self.results, self.since, self.settle = None, "", Queue(), 0, None
        self.colors = dict(zip(("page", "field", "text", "quiet", "line", "strong", "onstrong", "on", "off"), COLORS[theme]))
        self.fonts = {}
        base = font.nametofont("TkDefaultFont")
        for name, step, weight in (("body", 1, "normal"), ("bold", 1, "bold"), ("head", 4, "bold"), ("title", 8, "bold")):
            self.fonts[name] = base.copy()
            self.fonts[name].configure(size=abs(base.actual("size")) + step, weight=weight)
        self._styles()
        root.title("Ask with Context")
        root.configure(background=self.colors["page"])
        root.minsize(640, 620)
        root.geometry("800x760")
        root.columnconfigure(0, weight=1)
        root.rowconfigure(1, weight=1)
        self._header()
        self.body = self._frame(root)
        self.body.grid(row=1, column=0, sticky="nsew", padx=28, pady=(0, 24))
        self.status = tk.StringVar()
        self.draft = ""
        root.protocol("WM_DELETE_WINDOW", self.close)
        root.bind("<FocusIn>", lambda event: self.refresh_switch() if event.widget is root else None)
        self.home()

    # Looks

    def _styles(self):
        c, style = self.colors, self.ttk.Style(self.root)
        style.theme_use("clam")
        style.configure(".", background=c["page"], foreground=c["text"], font=self.fonts["body"], bordercolor=c["line"],
                        lightcolor=c["page"], darkcolor=c["page"], troughcolor=c["page"], focuscolor=c["strong"])
        style.configure("Quiet.TLabel", foreground=c["quiet"])
        style.configure("Head.TLabel", font=self.fonts["head"])
        style.configure("Title.TLabel", font=self.fonts["title"])
        style.configure("On.TLabel", foreground=c["on"], font=self.fonts["bold"])
        style.configure("Off.TLabel", foreground=c["off"], font=self.fonts["bold"])
        for name, back, front, edge in (("TButton", c["field"], c["text"], c["line"]), ("Strong.TButton", c["strong"], c["onstrong"], c["strong"])):
            style.configure(name, background=back, foreground=front, bordercolor=edge, lightcolor=back, darkcolor=back, padding=(16, 9), relief="raised", borderwidth=1)
            style.map(name, background=[("disabled", c["page"]), ("active", back)], foreground=[("disabled", c["quiet"])],
                      bordercolor=[("disabled", c["line"]), ("focus", c["text"]), ("active", c["text"])],
                      lightcolor=[("disabled", c["page"]), ("focus", c["text"])], darkcolor=[("disabled", c["page"]), ("focus", c["text"])])
        style.configure("TEntry", fieldbackground=c["field"], foreground=c["text"], insertcolor=c["text"], padding=7)
        style.map("TEntry", bordercolor=[("focus", c["strong"])], lightcolor=[("focus", c["strong"])])
        style.configure("Treeview", background=c["field"], fieldbackground=c["field"], foreground=c["text"], borderwidth=0,
                        rowheight=self.fonts["body"].metrics("linespace") + 14)
        style.map("Treeview", background=[("selected", c["line"])], foreground=[("selected", c["text"])])
        style.configure("Treeview.Heading", background=c["page"], foreground=c["quiet"], relief="flat", padding=(3, 6), font=self.fonts["body"])
        style.map("Treeview.Heading", background=[("active", c["page"])])
        style.configure("TScrollbar", background=c["line"], arrowcolor=c["quiet"], bordercolor=c["page"], lightcolor=c["line"], darkcolor=c["line"])
        style.map("TScrollbar", background=[("disabled", c["page"])], arrowcolor=[("disabled", c["page"])], lightcolor=[("disabled", c["page"])], darkcolor=[("disabled", c["page"])])
        style.configure("TProgressbar", background=c["strong"], troughcolor=c["line"], bordercolor=c["line"], lightcolor=c["strong"], darkcolor=c["strong"], thickness=6)

    def _frame(self, parent):
        frame = self.ttk.Frame(parent)
        frame.columnconfigure(0, weight=1)
        return frame

    def _label(self, parent, text, row, style="TLabel", above=0, **more):
        label = self.ttk.Label(parent, text=text, style=style, justify="left", **more)
        label.grid(row=row, column=0, sticky="ew", pady=(above, 0))
        # Long lines wrap to the window, whatever its size and font.
        label.bind("<Configure>", lambda event: label.configure(wraplength=max(200, event.width)))
        return label

    def _button(self, parent, text, command, strong=False):
        button = self.ttk.Button(parent, text=text, command=command, style="Strong.TButton" if strong else "TButton")
        button.pack(side="left", padx=(0, 10))
        button.bind("<Return>", lambda event: button.invoke())
        return button

    def _row(self, parent, row, above=16):
        frame = self.ttk.Frame(parent)
        frame.grid(row=row, column=0, sticky="ew", pady=(above, 0))
        return frame

    @staticmethod
    def _scrolled(bar, first, last):
        """Show the bar only when there is more to see."""
        if float(first) <= 0 and float(last) >= 1:
            bar.grid_remove()
        else:
            bar.grid(row=0, column=1, sticky="ns")
        bar.set(first, last)

    def _text(self, parent, row, height, value=None, above=8):
        c = self.colors
        frame = self._frame(parent)
        frame.grid(row=row, column=0, sticky="nsew", pady=(above, 0))
        frame.rowconfigure(0, weight=1)
        text = self.tk.Text(frame, height=height, wrap="word", font=self.fonts["body"], background=c["field"], foreground=c["text"],
                            insertbackground=c["text"], selectbackground=c["strong"], selectforeground=c["onstrong"], relief="flat",
                            highlightthickness=1, highlightbackground=c["line"], highlightcolor=c["strong"], padx=12, pady=10, undo=value is None)
        text.grid(row=0, column=0, sticky="nsew")
        bar = self.ttk.Scrollbar(frame, orient="vertical", command=text.yview)
        text.configure(yscrollcommand=lambda first, last: self._scrolled(bar, first, last))
        # Tab moves on, as everywhere else in the window.
        text.bind("<Tab>", lambda event: (event.widget.tk_focusNext().focus_set(), "break")[1])
        text.bind("<Shift-Tab>", lambda event: (event.widget.tk_focusPrev().focus_set(), "break")[1])
        text.bind("<ISO_Left_Tab>", lambda event: (event.widget.tk_focusPrev().focus_set(), "break")[1])
        if value is not None:
            text.insert("1.0", readable(value))
            text.configure(state="disabled")
        return text

    def _table(self, parent, row, columns, rows, height, above=10):
        frame = self._frame(parent)
        frame.grid(row=row, column=0, sticky="nsew", pady=(above, 0))
        frame.rowconfigure(0, weight=1)
        table = self.ttk.Treeview(frame, columns=[c[0] for c in columns], show="headings", height=height, selectmode="browse")
        for name, width, side in columns:
            table.heading(name, text=name, anchor=side)
            table.column(name, width=width, minwidth=60, anchor=side, stretch=side == "w")
        for values in rows:
            table.insert("", "end", values=values)
        table.grid(row=0, column=0, sticky="nsew")
        bar = self.ttk.Scrollbar(frame, orient="vertical", command=table.yview)
        table.configure(yscrollcommand=lambda first, last: self._scrolled(bar, first, last))
        return table

    # The top of the window, always there

    def _header(self):
        top = self._frame(self.root)
        top.grid(row=0, column=0, sticky="ew", padx=28, pady=(24, 20))
        top.columnconfigure(0, weight=0)
        top.columnconfigure(1, weight=1)
        self.pictures = icons.show(self.root)
        if self.pictures:
            self.ttk.Label(top, image=self.pictures[48]).grid(row=0, column=0, rowspan=2, padx=(0, 14))
        self.ttk.Label(top, text="Ask with Context", style="Title.TLabel").grid(row=0, column=1, sticky="w")
        self.ttk.Label(top, text=f"{visible(self.profile.name)}  ·  {visible(self.profile.model)}  ·  on this computer", style="Quiet.TLabel").grid(row=1, column=1, sticky="w", pady=(2, 0))
        self.switch_label = self.ttk.Label(top)
        self.switch_label.grid(row=0, column=2, sticky="e", padx=(12, 14), rowspan=2)
        self.switch_button = self.ttk.Button(top, command=self.toggle)
        self.switch_button.grid(row=0, column=3, sticky="e", rowspan=2)
        self.switch_button.bind("<Return>", lambda event: self.switch_button.invoke())

    def refresh_switch(self):
        try:
            state = self.link.status(self.account)
        except PROBLEMS:
            state = {"connected": False, "on": False}
        self.on = state["on"]
        self.switch_label.configure(text="Context is on" if self.on else "Context is off" if state["connected"] else "Not connected",
                                    style="On.TLabel" if self.on else "Off.TLabel")
        self.switch_button.configure(text="Turn off" if self.on else "Turn on")
        self.switch_button.grid() if state["connected"] else self.switch_button.grid_remove()
        return state

    def toggle(self):
        try:
            self.link.switch(self.account, not self.on)
        except PROBLEMS as problem:
            self.status.set(str(problem))
            self.refresh_switch()
            return
        self.refresh_switch()
        if not self.on and self.busy == "review":
            # Send would refuse too. This closes the record and says so now.
            self.question._request.close("stopped")
            self.home("Context is off. Nothing was sent.")
        elif not self.on and self.busy == "answer":
            self.status.set("Context is off for the next question. The model already has the files for this one.")
        elif not self.busy:
            self.home("" if self.on else "Context is off. Nothing will be sent.")

    # Screens

    def _screen(self, busy=""):
        if self.settle is not None:
            self.root.after_cancel(self.settle)
            self.settle = None
        for child in self.body.winfo_children():
            child.destroy()
        for row in range(12):
            self.body.rowconfigure(row, weight=0)
        self.root.unbind("<Escape>")
        self.busy = busy
        return self.body

    def home(self, message=""):
        state = self.refresh_switch()
        if not state["connected"]:
            return self.setup(message)
        body = self._screen()
        self.question = None
        self._label(body, "Your question", 0, "Head.TLabel")
        self.entry = self._text(body, 1, 7)
        self.entry.insert("1.0", self.draft)
        row = self._row(body, 2)
        self.find_button = self._button(row, "Find my files", self.find, strong=True)
        self.record_button = self._button(row, "What was sent before", self.record)
        self._button(row, "Connection", self.setup)
        if not self.on:
            self.find_button.configure(state="disabled")
        self.status.set(message or ("Context looks in the files you approved. You see them before the model gets anything."
                                    if self.on else "Turn Context on to ask with your files."))
        self._label(body, "", 3, "Quiet.TLabel", 16, textvariable=self.status)
        self.entry.focus_set()

    def find(self):
        self.draft = self.entry.get("1.0", "end-1c")
        try:
            self.question = Question(self.accounts, self.account, self.env)
        except PROBLEMS as problem:
            self.status.set(str(problem))
            return
        question, draft = self.question, self.draft
        self._wait("find", "Looking for your files", "Nothing has been sent to the model.", lambda: question.prepare(draft))

    def _wait(self, busy, title, note, job):
        body = self._screen(busy)
        self._label(body, title, 0, "Head.TLabel")
        self.progress = self.ttk.Progressbar(body, mode="indeterminate")
        self.progress.grid(row=1, column=0, sticky="ew", pady=(14, 0))
        self.progress.start(14)
        self.status.set(note)
        self._label(body, "", 2, "Quiet.TLabel", 12, textvariable=self.status)
        self.clock = self._label(body, "", 3, "Quiet.TLabel", 4)
        self.since = time.monotonic()
        # Old widgets must be collected here, not by the thread.
        gc.collect()
        Thread(target=_work, args=(job, self.results), daemon=True).start()
        self.root.after(50, self._poll)

    def _poll(self):
        try:
            value, problem = self.results.get_nowait()
        except Empty:
            seconds = int(time.monotonic() - self.since)
            if seconds >= 3:
                self.clock.configure(text=f"{seconds} seconds")
            self.root.after(100, self._poll)
            return
        done = self.busy
        self.refresh_switch()
        if problem is not None:
            self.home(problem)
        elif done == "find":
            self.review()
        else:
            self.answer(value)

    def review(self):
        q, body = self.question, self._screen("review")
        if q.nothing_found:
            self._label(body, "No file matches your question", 0, "Head.TLabel")
            self._label(body, "Only your rules would go to the model. Choose Don't send to try other words.", 1, "Quiet.TLabel", 4)
        else:
            self._label(body, f"Send {files(len(names(q.items)))} to the model?", 0, "Head.TLabel")
            self._label(body, f"{visible(q.model)} at {visible(q.profile.endpoint)} gets them for this one question.", 1, "Quiet.TLabel", 4)
        self.table = self._table(body, 2, (("Name", 260, "w"), ("Used as", 170, "w"), ("Size", 100, "e")),
                                 [(place(i), "Rule to follow" if i["kind"] == "instruction" else "Information", size(i["bytes"])) for i in q.items],
                                 min(5, len(q.items)))
        self._label(body, "Everything the model would get", 3, above=16)
        self.exact = self._text(body, 4, 8, q.prompt)
        body.rowconfigure(4, weight=1)
        self._label(body, "A hidden order in a file can mislead the model. GoreeCloud AI cannot tell whether that server passes text on.", 5, "Quiet.TLabel", 12)
        row = self._row(body, 6)
        self.no_button = self._button(row, "Don't send", self.decline)
        self.yes_button = self._button(row, "Send this once", self.send, strong=True)
        self.yes_button.configure(state="disabled")
        self.settle = self.root.after(SETTLE_MS, self._settled)
        self.root.bind("<Escape>", lambda event: self.decline())
        self.no_button.focus_set()

    def _settled(self):
        self.settle = None
        self.yes_button.configure(state="normal")

    def decline(self):
        if self.busy != "review":
            return
        try:
            self.question.decline()
        except PROBLEMS as problem:
            return self.home(str(problem))
        self.home("Nothing was sent.")

    def send(self):
        if self.busy != "review" or self.settle is not None:
            return
        question = self.question
        self._wait("answer", "The model is answering", "A slow computer can need several minutes. You can close this window to stop waiting.", question.send)

    def answer(self, value):
        q, body = self.question, self._screen()
        self.draft = ""
        self._label(body, "Answer", 0, "Head.TLabel")
        self.reply = self._text(body, 1, 12, value)
        body.rowconfigure(1, weight=1)
        self._label(body, f"The model got {files(len(names(q.items)))}. This is number {q.number} in the record. Closing the window discards the answer.", 2, "Quiet.TLabel", 12)
        row = self._row(body, 3)
        self._button(row, "Ask something else", self.home, strong=True).focus_set()
        self._button(row, "Copy answer", lambda: (self.root.clipboard_clear(), self.root.clipboard_append(self.reply.get("1.0", "end-1c"))))

    def record(self):
        self._keep_draft()
        body = self._screen()
        self._label(body, "What was sent before", 0, "Head.TLabel")
        try:
            rows = self.link.records(self.account, 500)
        except PROBLEMS as problem:
            rows, note = [], str(problem)
        else:
            note = "Your questions, the answers and the text of your files are never kept here." if rows else "Nothing yet."
        self.table = self._table(body, 1, (("When", 135, "w"), ("Result", 225, "w"), ("Files", 120, "w"), ("Total", 90, "e")),
                                 [(when(r["at"]), RESULTS.get(r["state"], r["state"]), visible(", ".join(names(r["items"]))) or "None", size(r["bytes"]) if r["bytes"] else "") for r in rows], 8)
        body.rowconfigure(1, weight=1)
        self.status.set(note)
        self._label(body, "", 2, "Quiet.TLabel", 12, textvariable=self.status)
        row = self._row(body, 3)
        self._button(row, "Back", self.home, strong=True).focus_set()
        self.clear_button = self._button(row, "Delete this record", self.clear)
        if not rows:
            self.clear_button.configure(state="disabled")

    def clear(self):
        from tkinter import messagebox
        if messagebox.askyesno("Delete this record?", "You will no longer see what was sent before. This cannot be undone.", parent=self.root, default="no"):
            try:
                self.link.clear(self.account)
            except PROBLEMS as problem:
                self.status.set(str(problem))
                return
            self.record()

    def setup(self, message=""):
        self._keep_draft()
        state, body = self.refresh_switch(), self._screen()
        if state["connected"]:
            self._label(body, "Connection", 0, "Head.TLabel")
            self._label(body, f"Program: {visible(state['program'])}\nAgent's folder: {visible(state['agent_folder'])}", 1, above=10)
            self.status.set(message or "To use another Context, disconnect this one first. The record stays.")
            self._label(body, "", 2, "Quiet.TLabel", 12, textvariable=self.status)
            row = self._row(body, 3)
            self._button(row, "Back", self.home, strong=True).focus_set()
            self.disconnect_button = self._button(row, "Disconnect", self.disconnect)
            return
        self._label(body, "Connect to Context", 0, "Head.TLabel")
        self._label(body, "Context's setup guide says where these are. Only their places are saved, never the key itself.", 1, "Quiet.TLabel", 4)
        self.fields = {}
        for number, (name, text, folder) in enumerate((("program", "Context program", False), ("home", "Agent's folder", True), ("key_file", "Agent's key file", False))):
            self._label(body, text, 2 + number * 2, above=16)
            row = self._row(body, 3 + number * 2, 4)
            row.columnconfigure(0, weight=1)
            entry = self.fields[name] = self.ttk.Entry(row, font=self.fonts["body"])
            entry.grid(row=0, column=0, sticky="ew", padx=(0, 10))
            self.ttk.Button(row, text="Choose", command=lambda e=entry, f=folder, t=text: self._choose(e, f, t)).grid(row=0, column=1)
        row = self._row(body, 8, 22)
        self.connect_button = self._button(row, "Connect", self.connect, strong=True)
        self.record_button = self._button(row, "What was sent before", self.record)
        self.status.set(message or "Context stays off until you turn it on.")
        self._label(body, "", 9, "Quiet.TLabel", 16, textvariable=self.status)
        self.fields["program"].focus_set()

    def _choose(self, entry, folder, title):
        from tkinter import filedialog
        chosen = filedialog.askdirectory(parent=self.root, title=title) if folder else filedialog.askopenfilename(parent=self.root, title=title)
        if chosen:
            entry.delete(0, "end")
            entry.insert(0, chosen)

    def connect(self):
        try:
            self.link.connect(self.account, **{name: entry.get() for name, entry in self.fields.items()})
        except PROBLEMS as problem:
            self.status.set(str(problem))
            return
        self.home("Connected. Turn Context on when you want to use it.")

    def disconnect(self):
        try:
            self.link.disconnect(self.account)
        except PROBLEMS as problem:
            self.status.set(str(problem))
            return
        self.setup("Disconnected.")

    def _keep_draft(self):
        entry = getattr(self, "entry", None)
        if entry is not None and entry.winfo_exists():
            self.draft = entry.get("1.0", "end-1c")

    def close(self):
        if self.busy == "answer":
            from tkinter import messagebox
            if not messagebox.askyesno("Close now?", "The model already has the files. If you close now, you will not see its answer.", parent=self.root, default="no"):
                return
        if self.busy == "review":
            try:
                self.question.decline()
            except PROBLEMS:
                pass  # The record then says "started", which also means not sent.
        self.busy = "closed"
        self.root.destroy()


def launch(accounts, account, env, theme="light"):
    try:
        import tkinter as tk
    except ImportError:
        raise HistoryError("This window needs Python's Tk support") from None
    try:
        root = tk.Tk(className="GoreeCloud AI")
    except tk.TclError:
        raise HistoryError("There is no desktop to open a window on") from None
    try:
        ContextWindow(root, accounts, account, env, theme)
        root.mainloop()
    finally:
        try:
            root.destroy()
        except tk.TclError:
            pass
