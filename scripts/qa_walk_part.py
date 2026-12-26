#!/usr/bin/env python3
"""Runs the connected app's screen test, read from standard input, or one half of it: qa_walk_part.py all|chats|server < walk.

The whole walk takes longer than an hour. Each half runs on its own fresh emulator, so a result takes about half as long.
Together the halves run every step of the whole. The second half starts from the same seeded app and uses the first
half's helper functions, but none of its steps.
"""
import ast
import sys

MARK = "# == The person's own server, setup, tips and tools =="
# What the helper functions need besides each other. Everything else that the first half sets belongs to its steps.
SHARED = {"adb", "package", "remote", "size", "width", "height", "density"}


def shared(statement):
    if isinstance(statement, (ast.FunctionDef, ast.Import, ast.ImportFrom)):
        return True
    if not isinstance(statement, ast.Assign):
        return False
    names = {name.id for target in statement.targets for name in ast.walk(target) if isinstance(name, ast.Name)}
    return isinstance(statement.value, ast.Lambda) or names <= SHARED


def part(source, which):
    tree = ast.parse(source, "walk")
    lines = [number for number, line in enumerate(source.splitlines(), 1) if line == MARK]
    if len(lines) != 1:
        raise SystemExit("The walk must have exactly one mark between its halves.")
    if which == "chats":
        tree.body = [one for one in tree.body if one.lineno < lines[0]]
    elif which == "server":
        tree.body = [one for one in tree.body if one.lineno > lines[0] or shared(one)]
    elif which != "all":
        raise SystemExit("Unknown part of the walk: " + which)
    return tree


if __name__ == "__main__":
    exec(compile(part(sys.stdin.read(), sys.argv[1]), "walk", "exec"), {"__name__": "__main__"})
