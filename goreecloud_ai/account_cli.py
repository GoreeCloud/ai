"""Account-scoped local development commands."""
import argparse
import os
from pathlib import Path
import sys
from .accounts import Account, AccountStore, AccountError
from .gateway import GatewayError, MAX_PROMPT_BYTES

def main(argv):
    p = argparse.ArgumentParser(prog="goreecloud_ai accounts", description="Owner-local profiles; not authenticated user sessions")
    p.add_argument("--state-dir", required=True, type=Path)
    sub = p.add_subparsers(dest="action", required=True)
    create = sub.add_parser("create")
    create.add_argument("--id", required=True)
    create.add_argument("--name", required=True)
    create.add_argument("--endpoint", required=True)
    create.add_argument("--model", required=True)
    sub.add_parser("list")
    chat = sub.add_parser("chat")
    chat.add_argument("--id", required=True)
    a = p.parse_args(argv)
    try:
        store = AccountStore(a.state_dir)
        if a.action == "create":
            account = Account(a.id, a.name, a.endpoint, a.model)
            store.add(account)
            print(f"Created {account.id} ({account.name}); token variable: {account.token_variable}")
        elif a.action == "list":
            for account in store.list():
                print(f"{account.id}\t{account.name}")
        else:
            account = store.get(a.id)
            gateway = account.gateway(os.environ)
            raw = sys.stdin.buffer.read(MAX_PROMPT_BYTES + 1)
            if len(raw) > MAX_PROMPT_BYTES:
                raise GatewayError("Prompt exceeds size limit")
            answer = gateway.chat(account.model, raw.decode("utf-8"))
            print("".join(c if c in "\n\t" or c.isprintable() else "\\u%04x" % ord(c) for c in answer))
        return 0
    except (AccountError, GatewayError, UnicodeError) as exc:
        print("GoreeCloud AI: " + (str(exc) if not isinstance(exc, UnicodeError) else "Invalid input encoding"), file=sys.stderr)
        return 1
