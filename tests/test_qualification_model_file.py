"""Run the native read-only descriptor contract against synthetic fixtures."""

from pathlib import Path
import shutil
import subprocess
import sys

import pytest


@pytest.mark.skipif(sys.platform != "linux", reason="POSIX native qualification fixture")
def test_native_model_descriptor_boundary(tmp_path):
    compiler = shutil.which("g++")
    if compiler is None:
        pytest.skip("g++ is unavailable")
    source = Path(__file__).resolve().parents[1] / "tools/qualification/approved_model_file_test.cpp"
    executable = tmp_path / "model-file-qualification"
    subprocess.run(
        [compiler, "-std=c++17", "-Wall", "-Wextra", "-Werror", str(source), "-o", str(executable)],
        timeout=20,
        check=True,
    )
    subprocess.run([str(executable)], timeout=10, check=True)
