"""Passive, bounded native editor layout helpers."""
import re

from .document_navigation import _bounded
from .history import HistoryError


def markdown_blocks(body):
    """Small block-level preview subset, not a full Markdown parser.

    Inline markup, HTML, URLs and image references remain literal text.
    No loading, execution or interaction is associated with a block.
    """
    if not _bounded(body):
        raise HistoryError("Draft exceeds preview size limit")
    blocks = []
    fence = None
    for line in body.replace("\r\n","\n").split("\n"):
        if fence is not None:
            marker, length = fence
            closing = re.fullmatch(r" {0,3}("+re.escape(marker)+r"{3,})[ \t]*",line)
            if closing and len(closing[1]) >= length:
                fence = None
            else:
                blocks.append(("code",line))
            continue
        opening = re.fullmatch(r" {0,3}(`{3,}|~{3,})(.*)",line)
        if opening and (opening[1][0] != "`" or "`" not in opening[2]):
            fence = (opening[1][0],len(opening[1]))
            if opening[2].strip():
                blocks.append(("code_label",opening[2].strip()))
            continue
        heading = re.fullmatch(r" {0,3}(#{1,6})(?:[ \t]+(.*)|$)",line)
        if heading:
            value = (heading[2] or "").rstrip(" \t")
            without_hashes = value.rstrip("#")
            if without_hashes != value and without_hashes.endswith((" ","\t")):
                value = without_hashes.rstrip(" \t")
            blocks.append(("heading"+str(len(heading[1])),value))
        elif re.match(r" {0,3}>",line):
            blocks.append(("quote",line))
        elif re.match(r" {0,3}(?:[-+*]|[0-9]{1,9}[.)])[ \t]+",line):
            blocks.append(("list",line))
        else:
            blocks.append(("body",line))
    return blocks


class LineNumberGutter:
    """Draw logical line numbers only where a line starts on screen."""

    def __init__(self,text):
        import tkinter as tk
        from tkinter import font
        self.text = text
        self.canvas = tk.Canvas(text.master,highlightthickness=0,borderwidth=0,
                                takefocus=False,background=text.cget("background"))
        self.font = font.Font(root=text,font="TkFixedFont")
        self.canvas.configure(width=self.font.measure("00000")+12)
        text.grid_configure(column=1)
        text.master.columnconfigure(0,weight=0)
        text.master.columnconfigure(1,weight=1)
        for child in text.master.winfo_children():
            if child in (text,self.canvas):
                continue
            info = child.grid_info()
            if info:
                child.grid_configure(column=int(info["column"])+1)
        self.canvas.grid(row=0,column=0,sticky="ns")
        self.pending = None
        self.visible = True
        old_scroll = text.cget("yscrollcommand")
        def scroll(*args):
            if old_scroll:
                text.tk.call(old_scroll,*args)
            self.schedule()
        text.configure(yscrollcommand=scroll)
        text.bind("<Configure>",self.schedule,add="+")
        text.bind("<Destroy>",self._destroy,add="+")
        self.schedule()

    def _destroy(self,event):
        if self.pending is not None:
            self.text.after_cancel(self.pending)
            self.pending = None

    def show(self,visible):
        self.visible = bool(visible)
        if self.visible:
            self.canvas.grid()
            self.schedule()
        else:
            self.canvas.grid_remove()

    def schedule(self,event=None):
        if self.visible and self.pending is None:
            self.pending = self.text.after_idle(self.draw)

    def draw(self):
        self.pending = None
        if not self.visible or not self.text.winfo_exists():
            return
        self.canvas.delete("all")
        if not self.text.winfo_ismapped():
            return
        start = int(self.text.index("@0,0").split(".")[0])
        last = int(self.text.index("end-1c").split(".")[0])
        height = self.text.winfo_height()
        # If the first visible row is a continuation of a wrapped line,
        # its logical start may not be visible. Skip it, then stop at
        # the first subsequent nonvisible logical line.
        for line in range(start,last+1):
            info = self.text.dlineinfo(f"{line}.0")
            if info is None:
                if line == start:
                    continue
                break
            _,y,_,line_height,_ = info
            if y >= height:
                break
            self.canvas.create_text(self.canvas.winfo_width()-5,y+line_height/2,
                                    anchor="e",text=str(line),font=self.font,
                                    fill=self.text.cget("foreground"))
