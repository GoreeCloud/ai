import hashlib
import tkinter as tk

import pytest

from goreecloud_ai import icons


@pytest.fixture
def root():
    root = tk.Tk()
    yield root
    root.destroy()


def test_the_official_icon(root):
    # Exact copies from GoreeCloud/brand-assets. A new icon needs the founder's approval first.
    assert {size: hashlib.sha256((icons.FOLDER / f"icon-{size}.png").read_bytes()).hexdigest() for size in icons.SIZES} == {
        32: "58c3ad34147d91b2a276304cfb60aa8475390d1bb429b9c208251277e5f06de8",
        48: "d7f40a6aaedc96f9d0fee9e5a03e9bc6f3eaa73effd26f8f3c6405fd0dcec6dc",
        128: "4c6a1ace628af124a2e95a4c6fa091f6b5482e5e8354487f5948e8ad78f2eb6b"}
    assert {size: (p.width(), p.height()) for size, p in icons.show(root).items()} == {32: (32, 32), 48: (48, 48), 128: (128, 128)}


def test_a_missing_picture_does_not_stop_a_window(root, monkeypatch, tmp_path):
    monkeypatch.setattr(icons, "FOLDER", tmp_path)
    assert icons.show(root) == {}
