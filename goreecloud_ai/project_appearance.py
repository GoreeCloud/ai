"""Project-local visual preferences; no global styling or inference effects."""
from .accounts import AccountError
from .history import HistoryError
from .projects import PROJECT_GLYPHS, DEFAULT_PROJECT_GLYPH, DEFAULT_PROJECT_COLOR, ProjectStore

# Original small vector glyphs, independent of system emoji/font coverage.
PATHS = {
    "folder": ((7,13,7,29,29,29,29,11,17,11,14,7,7,7,7,13), (7,14,29,14)),
    "code": ((14,10,7,18,14,26),(22,10,29,18,22,26),(20,7,16,29)),
    "book": ((18,10,13,7,6,7,6,27,13,27,18,30,23,27,30,27,30,7,23,7,18,10,18,30),),
    "brain": ((18,8,14,5,8,9,8,14,5,18,8,23,9,28,15,31,18,28,21,31,27,28,28,23,31,18,28,14,28,9,22,5,18,8,18,28),(8,14,13,14,15,19),(28,14,23,14,21,19)),
    "briefcase": ((7,12,29,12,29,29,7,29,7,12),(13,12,13,7,23,7,23,12),(7,19,29,19)),
    "house": ((5,17,18,5,31,17),(9,14,9,30,27,30,27,14),(15,30,15,21,21,21,21,30)),
    "flask": ((13,6,23,6),(15,6,15,15,7,29,29,29,21,15,21,6),(11,22,25,22)),
    "palette": ((29,20,29,12,23,7,13,7,7,12,5,21,11,28,20,29,23,25,20,22,23,19,29,20),(12,13,13,13),(19,12,20,12),(10,20,11,20)),
    "shield": ((18,6,29,10,28,23,18,31,8,23,7,10,18,6),(13,18,17,22,24,14)),
    "star": ((18,5,22,14,32,15,24,22,27,32,18,26,9,32,12,22,4,15,14,14,18,5),),
    "globe": ((18,5,26,8,31,18,26,28,18,31,10,28,5,18,10,8,18,5),(18,5,12,18,18,31,24,18,18,5),(5,18,31,18)),
    "heart": ((18,30,6,18,6,11,11,7,16,7,18,12,20,7,25,7,30,11,30,18,18,30),),
}


def draw_badge(canvas,glyph,color):
    _,glyph,color = ProjectStore._validate_appearance("",glyph,color)
    rgb = [int(color[i:i+2],16)/255 for i in (1,3,5)]
    linear = [v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4 for v in rgb]
    luminance = sum(v*w for v,w in zip(linear,(.2126,.7152,.0722)))
    ink = "#000000" if (luminance+.05)/.05 >= 1.05/(luminance+.05) else "#FFFFFF"
    canvas.delete("all")
    canvas.create_rectangle(1,1,35,35,fill=color,outline=ink,tags=("swatch",))
    for path in PATHS[glyph]:
        canvas.create_line(*path,fill=ink,width=2,capstyle="round",joinstyle="round",tags=("glyph",))


class AppearanceDialog:
    def __init__(self,parent,session,reviewed,on_close):
        import tkinter as tk
        from tkinter import ttk
        self.session,self.reviewed,self.on_close = session,reviewed,on_close
        self.busy = False
        self.root = root = tk.Toplevel(parent)
        root.title("Project appearance")
        root.transient(parent)
        root.minsize(500,300)
        root.columnconfigure(1,weight=1)
        ttk.Label(root,text=f"Profile {session.account} · Project {session.project} · Revision {reviewed['revision']}\n"
                  "Local appearance only. Do not enter sensitive information.",wraplength=460).grid(row=0,column=0,columnspan=2,sticky="w",padx=12,pady=8)
        self.description = tk.StringVar(value=reviewed["description"])
        self.glyph = tk.StringVar(value=reviewed["glyph"])
        self.color = tk.StringVar(value=reviewed["color"])
        for i,(label,var) in enumerate((("Description",self.description),("Glyph",self.glyph),("Color (#RRGGBB)",self.color)),1):
            ttk.Label(root,text=label).grid(row=i,column=0,sticky="w",padx=12,pady=4)
            field = (ttk.Combobox(root,textvariable=var,values=PROJECT_GLYPHS,state="readonly")
                     if i==2 else ttk.Entry(root,textvariable=var))
            field.grid(row=i,column=1,sticky="ew",padx=12,pady=4)
        preview = ttk.Frame(root)
        preview.grid(row=4,column=0,columnspan=2,sticky="w",padx=12,pady=8)
        self.badge = tk.Canvas(preview,width=36,height=36,highlightthickness=0)
        self.badge.pack(side="left")
        self.preview_text = tk.StringVar()
        ttk.Label(preview,textvariable=self.preview_text).pack(side="left",padx=8)
        ttk.Button(preview,text="Preview",command=self.preview).pack(side="left")
        self.status = tk.StringVar()
        ttk.Label(root,textvariable=self.status,wraplength=460).grid(row=5,column=0,columnspan=2,sticky="w",padx=12)
        controls = ttk.Frame(root)
        controls.grid(row=6,column=0,columnspan=2,sticky="w",padx=12,pady=8)
        self.save_button = ttk.Button(controls,text="Save appearance",command=self.save)
        self.save_button.pack(side="left")
        self.reset_button = ttk.Button(controls,text="Use defaults",command=self.reset)
        self.reset_button.pack(side="left",padx=8)
        ttk.Button(controls,text="Cancel",command=self.close).pack(side="left")
        root.protocol("WM_DELETE_WINDOW",self.close)
        self.preview()
        from .project_theme import apply_child_theme
        apply_child_theme(parent,root)
        root.grab_set()

    def values(self):
        return self.session.chats._validate_appearance(self.description.get(),self.glyph.get(),self.color.get())

    def preview(self):
        if self.busy:
            return
        try:
            _,glyph,color = self.values()
            draw_badge(self.badge,glyph,color)
            self.preview_text.set(f"{glyph} · {color}")
            self.status.set("Preview only; not saved.")
        except HistoryError as exc:
            self.badge.delete("all")
            self.preview_text.set("Invalid preview")
            self.status.set(str(exc))

    def reset(self):
        if self.busy:
            return
        self.description.set("")
        self.glyph.set(DEFAULT_PROJECT_GLYPH)
        self.color.set(DEFAULT_PROJECT_COLOR)
        self.preview()

    def close(self,changed=False):
        if not self.busy:
            self.root.destroy()
            self.on_close(changed)

    def save(self):
        from tkinter import messagebox
        if self.busy:
            return
        self.busy = True
        completed = False
        changed = False
        try:
            values = self.values()
            description,glyph,color = values
            if not messagebox.askyesno("Confirm project appearance",
                    f"Save appearance for this project at revision {self.reviewed['revision']}?\n"
                    f"Description: {description}\nGlyph: {glyph}\nColor: {color}",parent=self.root):
                return
            if self.values()!=values:
                raise HistoryError("Appearance changed; review again")
            changed = self.session.change_appearance(self.reviewed,values,confirmed=True)
            completed = True
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))
        finally:
            self.busy = False
        if completed:
            self.close(changed)
