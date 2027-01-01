#!/usr/bin/env python3
"""Starts the real GoreeCloud AI server with a stand-in for the model program, for the connected app's screen test.

Prints "<port> <access token>" once it is ready. What the server passed on is written to heard.jsonl in the given folder.
Test use only: it listens on this computer alone, and the token is made for one run and never works anywhere else.
"""
import json
import signal
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from goreecloud_ai import server as program  # noqa: E402
from goreecloud_ai.server import Server  # noqa: E402
from goreecloud_ai.server_access import AppAccess  # noqa: E402

ANSWERS = {"shade": "Ferns and hostas do well there. Give them a mulch of leaves and water in the morning.",
           "sun": "Lavender, sage and thyme like it dry and warm."}


class Model(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _send(self, status, body, kind="application/json"):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        models = [{"id": "small", "meta": {"n_ctx": 8192}}, {"id": "large", "meta": {"n_ctx": 32768}}]
        self._send(200, json.dumps({"data": models}).encode())

    def do_POST(self):
        asked = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        question = asked["messages"][-1]["content"]
        if "ready yet" in question:  # What llama-server says until its model is loaded.
            error = {"message": "Loading model", "type": "unavailable_error", "code": 503}
            self._send(503, json.dumps({"error": error}).encode())
            return
        if "far too long" in question:
            error = {"type": "exceed_context_size_error", "n_prompt_tokens": 9000, "n_ctx": 8192, "message": "full"}
            self._send(400, json.dumps({"error": error}).encode())
            return
        with (self.server.folder / "heard.jsonl").open("a") as out:
            out.write(json.dumps(asked) + "\n")
        answer = next((text for word, text in ANSWERS.items() if word in question), "Hello.")
        time.sleep(9)
        self._send(200, b"", "text/event-stream")
        for word in answer.split(" "):
            self._event({"content": word + " "}, None)
            time.sleep(0.05)
        self._event({}, "stop")
        self.wfile.write(b"data: [DONE]\n\n")

    def _event(self, delta, reason):
        choice = {"index": 0, "delta": delta, "finish_reason": reason}
        self.wfile.write(b"data: " + json.dumps({"choices": [choice]}).encode() + b"\n\n")
        self.wfile.flush()


def main(folder):
    folder.mkdir(mode=0o700)
    model = ThreadingHTTPServer(("127.0.0.1", 0), Model)
    model.daemon_threads, model.folder = True, folder
    threading.Thread(target=model.serve_forever, daemon=True).start()
    # The computer's real memory cannot be used up for a test. While this file exists, the server reports little of it.
    real = program.memory_state
    program.memory_state = lambda: {"state": "low", "available_percent": 7} if (folder / "low-memory").exists() else real()
    token = (access := AppAccess(folder / "state")).add("Test phone")
    with Server(("127.0.0.1", 0), access=access, engine=f"http://127.0.0.1:{model.server_port}",
                engine_token="stand-in", models=["small", "large"]) as server:
        signal.signal(signal.SIGTERM, lambda *_: threading.Thread(target=server.shutdown).start())
        print(server.server_port, token, flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main(Path(sys.argv[1]))
