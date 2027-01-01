"""The container files say what they promise. The image itself is built and tried where it runs."""
from pathlib import Path
import re

ROOT = Path(__file__).parents[1]


def test_the_container_finds_its_program_and_has_no_rights():
    steps = (ROOT / "deploy/Containerfile").read_text()
    # -P leaves out the current folder, so the program has to be named.
    assert '"-P"' in steps and "PYTHONPATH=/app" in steps and "COPY goreecloud_ai /app/goreecloud_ai" in steps
    assert len(set(re.findall(r"^FROM (\S+)", steps, re.M))) == 1 and "@sha256:" in steps and "--require-hashes" in steps
    assert re.search(r"^USER 65532:65532$", steps, re.M)
    compose = (ROOT / "deploy/compose.yaml").read_text()
    for wanted in ("read_only: true", "cap_drop: [ALL]", "no-new-privileges:true", "internal: true", "pids_limit", "mem_limit"):
        assert wanted in compose
    assert "ports:" not in compose and "privileged: true" not in compose


def test_every_part_that_accounts_need_is_named_with_a_checksum():
    parts = [line for line in (ROOT / "requirements-accounts.txt").read_text().splitlines() if line and not line.startswith("#")]
    assert {line.split("==")[0] for line in parts} == {"cffi", "cryptography", "pycparser", "pyjwt"}
    assert all(re.search(r"--hash=sha256:[0-9a-f]{64}", line) for line in parts)
