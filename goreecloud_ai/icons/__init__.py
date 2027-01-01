"""The official GoreeCloud AI icon for desktop windows."""
from pathlib import Path

SIZES = (32, 48, 128)
FOLDER = Path(__file__).parent


def show(root):
    """Give a window the icon and return its pictures by size.

    A window without its picture is still useful, so a missing file is no fault.
    """
    import tkinter as tk
    try:
        pictures = {size: tk.PhotoImage(master=root, file=str(FOLDER / f"icon-{size}.png")) for size in SIZES}
        root.iconphoto(True, *pictures.values())
    except tk.TclError:
        return {}
    root.gc_icons = pictures  # Tk forgets pictures that nobody holds.
    return pictures
