"""Account-scoped local development commands."""
import argparse
import os
from pathlib import Path
import sys
from .accounts import Account, AccountStore, AccountError
from .gateway import GatewayError, MAX_PROMPT_BYTES, MAX_CONTEXT_TURNS
from .history import HistoryStore, HistoryError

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
    chat.add_argument("--conversation", help="Opt in to saving successful turns to this conversation")
    chat.add_argument("--resume", action="store_true", help="Include recent turns from the explicit conversation in the model request")
    for action in ("history-create", "history-list", "history-show", "history-fork", "history-export"):
        h = sub.add_parser(action)
        h.add_argument("--id", required=True)
        if action in ("history-show", "history-fork", "history-export"):
            h.add_argument("--conversation", required=True)
        if action == "history-fork":
            h.add_argument("--through", type=int, required=True, help="Number of complete turns to copy from the beginning")
    a = p.parse_args(argv)
    try:
        if a.action == "chat" and a.resume and not a.conversation:
            raise HistoryError("Resume requires an explicit conversation ID")
        store = AccountStore(a.state_dir)
        if a.action == "create":
            account = Account(a.id, a.name, a.endpoint, a.model)
            store.add(account)
            print(f"Created {account.id} ({account.name}); token variable: {account.token_variable}")
        elif a.action == "list":
            for account in store.list():
                print(f"{account.id}\t{account.name}")
        elif a.action.startswith("history-"):
            history = HistoryStore(store)
            if a.action == "history-create":
                print(history.create(a.id))
            elif a.action == "history-list":
                for identifier, revision in history.list(a.id):
                    print(f"{identifier}\t{revision}")
            elif a.action == "history-fork":
                print(history.fork(a.id, a.conversation, a.through))
            elif a.action == "history-export":
                print(history.export(a.id, a.conversation))
            else:
                import json
                revision, turns = history.read(a.id, a.conversation)
                print(json.dumps({"revision": revision, "turns": turns}, ensure_ascii=True))
        else:
            account = store.get(a.id)
            gateway = account.gateway(os.environ)
            raw = sys.stdin.buffer.read(MAX_PROMPT_BYTES + 1)
            if len(raw) > MAX_PROMPT_BYTES:
                raise GatewayError("Prompt exceeds size limit")
            prompt = raw.decode("utf-8")
            history = HistoryStore(store) if a.conversation else None
            if history is not None:
                revision, turns = history.read(a.id, a.conversation, limit=MAX_CONTEXT_TURNS if a.resume else 0)
            answer = gateway.chat_with_history(account.model, prompt, turns) if a.resume else gateway.chat(account.model, prompt)
            if history is not None:
                history.append(a.id, a.conversation, revision, prompt, answer)
            print("".join(c if c in "\n\t" or c.isprintable() else "\\u%04x" % ord(c) for c in answer))
        return 0
    except (AccountError, GatewayError, HistoryError, UnicodeError) as exc:
        print("GoreeCloud AI: " + (str(exc) if not isinstance(exc, UnicodeError) else "Invalid input encoding"), file=sys.stderr)
        return 1
