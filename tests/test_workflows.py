"""GitHub silently skips a workflow file that it cannot read, so catch the usual cause here."""

import re
from pathlib import Path

import pytest

FOLDER = Path(__file__).resolve().parents[1] / ".github" / "workflows"
KEY = re.compile(r"^(\s*)(?:- )?[\w-]+:(?: (.*))?$")


def broken(text):
    """Line numbers whose unquoted value holds ': ', which YAML reads as a second key."""
    found, block = [], None
    for number, line in enumerate(text.splitlines(), 1):
        indent = len(line) - len(line.lstrip())
        if block is not None and (not line.strip() or indent > block):
            continue
        block = None
        match = KEY.match(line)
        if not match:
            continue
        value = (match[2] or "").split(" #")[0].strip()
        if value[:1] in ("|", ">"):
            block = indent
        elif value[:1] not in ("'", '"', "[", "{") and (": " in value or value.endswith(":")):
            found.append(number)
    return found


@pytest.mark.parametrize("path", sorted(FOLDER.glob("*.y*ml")), ids=lambda path: path.name)
def test_github_can_read_every_workflow(path):
    assert broken(path.read_text(encoding="utf-8")) == []


def test_the_check_sees_a_value_that_yaml_cannot_read():
    assert broken("steps:\n  - name: x\n    run: pip --only-binary=:all: -r y\n") == [3]
    assert broken("steps:\n  - run: |\n      pip --only-binary=:all: -r y\n    name: 'a: b'\n") == []
