# Development verification

2026-12-14: Python 3.12.3 on Linux; pytest 7.4.4, optional NumPy 1.26.4. Command: PYTHONPATH=engines/pgvector_python:. python3 -m pytest -q. Initial outcome: 59 passed. Upstream source digest check passed. Original CLI help executed. Initial git diff --cached --check flagged extra blank lines at EOF in original files; cause: shell writer appended a newline to already newline-terminated content. Removed only surplus whitespace from original files; upstream source left byte-identical. Repeat tests, digest and diff checks before publication. No live model, deployment, CI or MIPS verification.

Dependency/advisory assessment, lockfiles, reproducible CI, performance, independent installation, native UI, data persistence, multiuser auth, recovery and actual inference remain open. Local working-tree rollback: use reviewed commit; do not modify historical project.

CI foundation: isolated hash-locked test installation and upstream digest checks, with read-only GitHub Actions permissions. Local baseline verification passed; hosted execution and main protection acceptance require readback.
