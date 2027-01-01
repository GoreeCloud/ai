#!/usr/bin/env python3
"""Starts the real GoreeCloud AI server with accounts, for the connected app's test on real Android storage.

Prints "<port> <access token>" once it is ready. GoreeCloud Identity is a stand-in that knows one made-up person.
Test use only: it listens on this computer alone, and the token and the key are made for one run.
"""
import secrets
import signal
import sys
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from goreecloud_ai.account_data import AccountData  # noqa: E402
from goreecloud_ai.server import Server  # noqa: E402
from goreecloud_ai.server_access import AppAccess  # noqa: E402
from goreecloud_ai.server_accounts import Accounts, NotSignedIn  # noqa: E402


def main(folder):
    folder.mkdir(mode=0o700)
    token = secrets.token_urlsafe(32)

    def identity(given, right):
        if not secrets.compare_digest(given.encode(), token.encode()):
            raise NotSignedIn
        return "https://identity.example", "made-up-person"

    accounts = Accounts(AccountData(folder / "accounts", secrets.token_bytes(32)), identity)
    with Server(("127.0.0.1", 0), access=AppAccess(folder / "state"), engine="http://127.0.0.1:9",
                engine_token="stand-in", models=["none"], accounts=accounts) as server:
        signal.signal(signal.SIGTERM, lambda *_: threading.Thread(target=server.shutdown).start())
        print(server.server_port, token, flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main(Path(sys.argv[1]))
