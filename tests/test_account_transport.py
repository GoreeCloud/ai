"""Exercise the real local transport with synthetic model responses only."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from threading import Thread

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.gateway import GatewayError


@contextmanager
def fixture_model(expected_token, expected_model, answer):
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            requests.append((self.path, self.headers.get("Authorization"), body))
            if (self.path != "/v1/chat/completions"
                    or self.headers.get("Authorization") != "Bearer " + expected_token
                    or body["model"] != expected_model):
                self.send_response(401)
                self.end_headers()
                return
            data = json.dumps({"choices": [{"message": {"content": answer}}]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

    with HTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield f"http://127.0.0.1:{server.server_port}", requests
        finally:
            server.shutdown()
            thread.join(timeout=5)


def test_named_profiles_use_distinct_real_loopback_requests(tmp_path):
    with fixture_model("fixture-personal", "personal-model", "personal answer") as p, \
         fixture_model("fixture-work", "work-model", "work answer") as w:
        store = AccountStore(tmp_path / "accounts")
        store.add(Account("personal", "Personal", p[0], "personal-model"))
        store.add(Account("goreecloud", "GoreeCloud", w[0], "work-model"))
        env = {"GCAI_ACCOUNT_TOKEN_PERSONAL": "fixture-personal",
               "GCAI_ACCOUNT_TOKEN_GOREECLOUD": "fixture-work"}
        personal = store.get("personal")
        work = store.get("goreecloud")
        assert personal.gateway(env).chat(personal.model, "personal question") == "personal answer"
        assert work.gateway(env).chat(work.model, "work question") == "work answer"
        assert len(p[1]) == len(w[1]) == 1
        assert p[1][0][2]["messages"] == [{"role": "user", "content": "personal question"}]
        assert w[1][0][2]["messages"] == [{"role": "user", "content": "work question"}]
        assert p[1][0][1] == "Bearer fixture-personal"
        assert w[1][0][1] == "Bearer fixture-work"
        with pytest.raises(GatewayError):
            work.gateway({"GCAI_ACCOUNT_TOKEN_PERSONAL": "fixture-personal"})
        assert len(w[1]) == 1
        with pytest.raises(GatewayError):
            work.gateway({"GCAI_ACCOUNT_TOKEN_GOREECLOUD": "fixture-personal"}).chat(work.model, "denied")
        assert len(w[1]) == 2
        assert len(p[1]) == 1
