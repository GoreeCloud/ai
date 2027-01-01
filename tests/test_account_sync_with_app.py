"""The Android app's own code for keeping an account the same, run against the real server program."""
import os
from pathlib import Path
import shutil
import subprocess

import pytest

pytest.importorskip("cryptography")

from test_server_accounts import access, chat, engine, identity, make, server  # noqa: E402, F401 (fixtures)

ROOT = Path(__file__).parents[1]
APP = ROOT / "android/app/src/main/java/com/goreecloud/ai/preview"


def test_the_app_and_the_server_understand_each_other(server, tmp_path):  # noqa: F811
    if shutil.which("javac") is None:
        assert "GITHUB_ACTIONS" not in os.environ, "Java is needed for this test"
        pytest.skip("Java is not installed here")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp_path / "classes", APP / "Json.java", APP / "AccountSync.java", ROOT / "tests/java/SyncWithServer.java"], check=True, timeout=120)
    done = subprocess.run(["java", "-cp", tmp_path / "classes", "com.goreecloud.ai.preview.SyncWithServer", f"http://127.0.0.1:{server.server_address[1]}"],
                          capture_output=True, text=True, timeout=120)
    assert done.stdout.startswith("SYNC_OK"), done.stderr[-2000:]
