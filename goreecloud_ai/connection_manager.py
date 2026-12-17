"""Owner-local project connection definition management; never executes tools."""
from .accounts import AccountError
from .history import HistoryError


class ConnectionDialog:
    def __init__(self,parent,session,reviewed,on_close):
        import tkinter as tk
        from tkinter import ttk
        self.session,self.reviewed,self.on_close = session,reviewed,on_close
        self.busy = False
        self.root = root = tk.Toplevel(parent)
        root.title("Project connection definitions")
        root.transient(parent)
        root.minsize(720,400)
        root.columnconfigure(0,weight=1)
        root.rowconfigure(1,weight=1)
        ttk.Label(root,text=f"Profile {session.account} · Project {session.project} · Revision {reviewed['revision']}\n"
                  "Local definitions only. All are unconnected; execution is unavailable. "
                  "Never enter secrets, URLs, paths or commands.",wraplength=680).grid(row=0,column=0,sticky="w",padx=12,pady=8)
        frame = ttk.Frame(root)
        frame.grid(row=1,column=0,sticky="nsew",padx=12)
        frame.columnconfigure(0,weight=1)
        frame.rowconfigure(0,weight=1)
        columns = ("label","provider","account","status")
        self.rows = ttk.Treeview(frame,columns=columns,show="headings",selectmode="browse")
        for column,heading in zip(columns,("Local label","Provider label","Account label","Status")):
            self.rows.heading(column,text=heading)
            self.rows.column(column,width=150,minwidth=100)
        self.rows.grid(row=0,column=0,sticky="nsew")
        scroll = ttk.Scrollbar(frame,orient="vertical",command=self.rows.yview)
        scroll.grid(row=0,column=1,sticky="ns")
        self.rows.configure(yscrollcommand=scroll.set)
        for row in reviewed["connections"]:
            self.rows.insert("","end",iid=row["id"],values=(row["label"],row["provider"],row["account_label"],"Unconnected"))
        fields = ttk.Frame(root)
        fields.grid(row=2,column=0,sticky="ew",padx=12,pady=8)
        fields.columnconfigure(1,weight=1)
        self.entries = []
        for i,label in enumerate(("Local label","Provider label","Account label")):
            ttk.Label(fields,text=label).grid(row=i,column=0,sticky="w",pady=2)
            entry = ttk.Entry(fields)
            entry.grid(row=i,column=1,sticky="ew",padx=8,pady=2)
            self.entries.append(entry)
        self.status = tk.StringVar(value="Select a definition to remove, or enter three non-secret labels to add.")
        ttk.Label(root,textvariable=self.status,wraplength=680).grid(row=3,column=0,sticky="w",padx=12)
        controls = ttk.Frame(root)
        controls.grid(row=4,column=0,sticky="w",padx=12,pady=8)
        self.add_button = ttk.Button(controls,text="Add definition",command=lambda:self.change(False))
        self.add_button.pack(side="left")
        self.remove_button = ttk.Button(controls,text="Remove selected definition",command=lambda:self.change(True))
        self.remove_button.pack(side="left",padx=8)
        ttk.Button(controls,text="Close",command=self.close).pack(side="left")
        root.protocol("WM_DELETE_WINDOW",self.close)
        from .project_theme import apply_child_theme
        apply_child_theme(parent,root)
        root.grab_set()
        self.entries[0].focus_set()

    def close(self,changed=False):
        if self.busy:
            return
        self.root.destroy()
        self.on_close(changed)

    def change(self,remove):
        from tkinter import messagebox
        if self.busy:
            return
        self.busy = True
        changed = False
        try:
            selection = self.rows.selection()
            values = tuple(entry.get() for entry in self.entries)
            identifier = None
            if remove:
                if len(selection)!=1:
                    raise HistoryError("Select one project connection definition")
                identifier = selection[0]
                record = next((row for row in self.reviewed["connections"] if row["id"]==identifier),None)
                if record is None:
                    raise HistoryError("Select a retained connection definition")
                question = f"Remove local definition {record['label']} ({record['provider']} / {record['account_label']})? No provider authorization is revoked."
            else:
                label,provider,account_label = self.session.connections._values(*values)
                question = f"Add local definition {label} ({provider} / {account_label})? This does not connect to a provider."
            question += f" Project revision {self.reviewed['revision']}."
            if not messagebox.askyesno("Confirm local definition change",question,parent=self.root):
                return
            if (selection != self.rows.selection() or values != tuple(entry.get() for entry in self.entries)):
                raise HistoryError("Definition selection changed; review again")
            self.session.change_connection(self.reviewed,values=None if remove else values,
                                           identifier=identifier,confirmed=True)
            changed = True
        except (AccountError,HistoryError) as exc:
            self.status.set(str(exc))
        finally:
            self.busy = False
        if changed:
            self.close(changed=True)
