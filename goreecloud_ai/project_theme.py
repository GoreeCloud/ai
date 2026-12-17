"""Independent project window themes; no global Tk theme changes."""
from .projects import ProjectStore
from .history import HistoryError

THEMES = ("system","light","dark")
PALETTES = {
    "light": ("#F8FAFC","#FFFFFF","#172033","#DCE6F2","#233B63"),
    "dark": ("#172033","#232E40","#F1F5F9","#354762","#DCE8FF"),
}


class ProjectTheme(ProjectStore):
    @staticmethod
    def _theme_table(db):
        ProjectStore._table(db)
        db.execute("""CREATE TABLE IF NOT EXISTS ai_project_desktop_theme (
            account TEXT NOT NULL, project TEXT NOT NULL, theme TEXT NOT NULL,
            PRIMARY KEY(account,project),
            FOREIGN KEY(account,project) REFERENCES ai_projects(account,id) ON DELETE CASCADE)""")

    @staticmethod
    def validate(theme):
        if not isinstance(theme,str) or theme not in THEMES:
            raise HistoryError("Invalid desktop project theme")
        return theme

    def read_theme(self,account,project,revision):
        account,project = self._scope(account,project)
        self._revision(revision)
        with self.history._db() as db:
            self._theme_table(db)
            db.execute("BEGIN")
            if self._require(db,account,project)[1]!=revision:
                raise HistoryError("Project changed; refresh before reviewing desktop theme")
            row = db.execute("SELECT theme FROM ai_project_desktop_theme WHERE account=? AND project=?",(account,project)).fetchone()
            return self.validate(row[0] if row else "system")

    def set_theme(self,account,project,revision,theme):
        account,project = self._scope(account,project)
        self._revision(revision)
        theme = self.validate(theme)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._theme_table(db)
            self._advance(db,account,project,revision)
            if theme=="system":
                db.execute("DELETE FROM ai_project_desktop_theme WHERE account=? AND project=?",(account,project))
            else:
                db.execute("""INSERT INTO ai_project_desktop_theme VALUES(?,?,?)
                    ON CONFLICT(account,project) DO UPDATE SET theme=excluded.theme""",(account,project,theme))


class BrowserTheme:
    """Apply styles only to the captured browser widgets, never descendants of other windows."""
    def __init__(self,root):
        from tkinter import ttk
        self.style = ttk.Style(root)
        self.root = root
        # Fixed style names per palette are reusable, avoiding unlimited Tcl styles.
        self.widgets = []
        def capture(widget):
            options = widget.keys()
            keys = ("style",) if "style" in options else tuple(k for k in
                ("background","foreground","insertbackground","selectbackground","selectforeground") if k in options)
            self.widgets.append((widget,{k:widget.cget(k) for k in keys}))
            for child in widget.winfo_children():
                if child.winfo_toplevel()==root:
                    capture(child)
        capture(root)

    def apply(self,theme):
        ProjectTheme.validate(theme)
        for widget,original in self.widgets:
            if not widget.winfo_exists():
                continue
            if theme=="system":
                widget.configure(**original)
                continue
            bg,surface,fg,selection,selected_text = PALETTES[theme]
            if "style" in original:
                base = original["style"] or widget.winfo_class()
                name = f"GCProject{theme.title()}.{base}"
                self.style.configure(name,background=bg,foreground=fg,fieldbackground=surface)
                if widget.winfo_class() in ("TEntry","TCombobox","Treeview"):
                    self.style.configure(name,background=surface)
                self.style.map(name,foreground=[("disabled","#9099A8"),("selected",selected_text)],
                               background=[("selected",selection),("active",selection)],
                               fieldbackground=[("readonly",surface)])
                if widget.winfo_class()=="TScrollbar":
                    # Tk prefixes scrollbar styles by orientation at layout lookup.
                    for orientation in ("Vertical","Horizontal"):
                        self.style.layout(orientation+"."+name,self.style.layout(orientation+"."+base))
                if widget.winfo_class()=="Treeview":
                    self.style.configure(name+".Heading",background=bg,foreground=fg)
                widget.configure(style=name)
            else:
                values={"background":surface if widget.winfo_class() in ("Text","Listbox","Entry") else bg,
                        "foreground":fg,"insertbackground":fg,"selectbackground":selection,
                        "selectforeground":selected_text}
                widget.configure(**{key:values[key] for key in original})
        self.root.gc_project_theme = theme


def apply_child_theme(parent,child):
    """Explicitly inherit one reviewed parent window's effective display mode."""
    import tkinter as tk
    theme = getattr(parent,"gc_project_theme","system")
    styles = BrowserTheme(child)
    try:
        styles.apply(theme)
    except tk.TclError:
        # A platform-specific styling failure must not disable consent or editing.
        styles.apply("system")
    return styles


class ThemeDialog:
    def __init__(self,parent,session,reviewed,on_close):
        import tkinter as tk
        from tkinter import ttk
        self.session,self.reviewed,self.on_close = session,reviewed,on_close
        self.busy = False
        self.root = root = tk.Toplevel(parent)
        root.title("Project browser theme")
        root.transient(parent)
        ttk.Label(root,text="Project windows only · Offline HTML exports and global settings are unchanged.").pack(padx=12,pady=8)
        self.choice = tk.StringVar(value=reviewed[1])
        self.selector = ttk.Combobox(root,textvariable=self.choice,values=THEMES,state="readonly")
        self.selector.pack(fill="x",padx=12)
        self.sample = tk.Label(root,text="Project preview\nSample conversation text",padx=20,pady=16)
        self.sample.pack(fill="x",padx=12,pady=8)
        self.original = {k:self.sample.cget(k) for k in ("background","foreground")}
        self.status = tk.StringVar()
        ttk.Label(root,textvariable=self.status,wraplength=460).pack(padx=12,pady=4)
        buttons = ttk.Frame(root)
        buttons.pack(padx=12,pady=8)
        ttk.Button(buttons,text="Preview",command=self.preview).pack(side="left")
        self.reset_button = ttk.Button(buttons,text="Use system",command=self.reset)
        self.reset_button.pack(side="left",padx=4)
        self.save_button = ttk.Button(buttons,text="Save theme",command=self.save)
        self.save_button.pack(side="left")
        ttk.Button(buttons,text="Cancel",command=self.close).pack(side="left",padx=4)
        root.protocol("WM_DELETE_WINDOW",self.close)
        self.selector.bind("<<ComboboxSelected>>",lambda event:self.preview())
        apply_child_theme(parent,root)
        self.preview()
        root.grab_set()

    def preview(self):
        if self.busy:
            return
        try:
            theme = ProjectTheme.validate(self.choice.get())
            if theme=="system":
                self.sample.configure(**self.original)
            else:
                bg,_,fg,_,_ = PALETTES[theme]
                self.sample.configure(background=bg,foreground=fg)
            self.status.set("Preview only; not saved.")
        except HistoryError as exc:
            self.status.set(str(exc))

    def reset(self):
        if not self.busy:
            self.choice.set("system")
            self.preview()

    def close(self,changed=False):
        if not self.busy:
            self.root.destroy()
            self.on_close(changed)

    def save(self):
        from tkinter import messagebox
        from .accounts import AccountError
        if self.busy:
            return
        self.busy = True
        complete = False
        changed = False
        try:
            theme = ProjectTheme.validate(self.choice.get())
            if not messagebox.askyesno("Confirm browser theme",f"Apply {theme} to this project browser at revision {self.reviewed[0]}?",parent=self.root):
                return
            if self.choice.get()!=theme:
                raise HistoryError("Theme changed; review again")
            changed = self.session.change_theme(self.reviewed,theme,confirmed=True)
            complete = True
        except (HistoryError,AccountError) as exc:
            self.status.set(str(exc))
        finally:
            self.busy = False
        if complete:
            self.close(changed)
