"""The two halves of the connected app's screen test must run every step of the whole, each step once."""
import ast
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import qa_walk_part  # noqa: E402

WALK = re.search(r"<<'PY_CONNECTED'\n(.*?)\nPY_CONNECTED",
                 (ROOT / "scripts/android-hosted-workspace-qa.sh").read_text(encoding="utf-8"), re.S)[1]


def lines(which):
    return {(one.lineno, one.col_offset) for one in qa_walk_part.part(WALK, which).body}


class WalkPartTest(unittest.TestCase):
    def test_no_step_is_lost_or_run_twice(self):
        whole, chats, server = lines("all"), lines("chats"), lines("server")
        self.assertEqual(whole, chats | server)
        twice = [one for one in qa_walk_part.part(WALK, "all").body if (one.lineno, one.col_offset) in chats & server]
        self.assertTrue(all(qa_walk_part.shared(one) for one in twice))
        self.assertGreater(len(server - chats), 100)

    def test_the_second_half_has_every_name_it_uses(self):
        tree = qa_walk_part.part(WALK, "server")
        compile(tree, "walk", "exec")
        nodes = list(ast.walk(tree))
        known = {n.id for n in nodes if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Store)}
        known |= {n.name for n in nodes if isinstance(n, ast.FunctionDef)} | {n.arg for n in nodes if isinstance(n, ast.arg)}
        known |= {(a.asname or a.name).split(".")[0] for n in nodes if isinstance(n, (ast.Import, ast.ImportFrom)) for a in n.names}
        used = {n.id for n in nodes if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Load)}
        self.assertEqual(set(), used - known - set(dir(__builtins__) if not isinstance(__builtins__, dict) else __builtins__))

    def test_an_unknown_half_is_refused(self):
        with self.assertRaises(SystemExit):
            qa_walk_part.part(WALK, "other")


if __name__ == "__main__":
    unittest.main()
