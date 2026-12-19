"""Exercise the shipped Android request encoder against the real Python gateway.

Run from the repository root: python3 -m tools.qualification.android_request_interop
Needs a local JDK 17+. Uses fixed synthetic input, current Python, and ephemeral
numeric IPv4 loopback only. No model, Android device, credentials in arguments,
or external network. This is not Android SSE parser or live inference evidence.
"""
import json
from pathlib import Path
import subprocess
import sys
import tempfile

from goreecloud_ai.qualification_api import history_frame, local_chat_session

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "android/app/src/main/java/com/goreecloud/ai/preview"
PROMPT = 'A café says "hello".\nNext line.'
HISTORY = [
    {"role": "user", "content": "Previous café"},
    {"role": "assistant", "content": "Previously delivered reply"},
]


def run_probe(classes, origin, token, mode, expected_code):
    prefix = "http://127.0.0.1:"
    if not origin.startswith(prefix) or not origin[len(prefix):].isascii() or not origin[len(prefix):].isdigit():
        raise RuntimeError("Expected ephemeral numeric loopback")
    process = subprocess.run(
        ["java", "-cp", str(classes), "com.goreecloud.ai.preview.AndroidQualificationWireProbe",
         origin[len(prefix):], mode],
        input=token.encode("ascii"), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        timeout=10, check=False,
    )
    if process.returncode:
        raise RuntimeError("Host JVM request probe failed")
    code, _, stream = process.stdout.partition(b"\n")
    if code != str(expected_code).encode("ascii"):
        raise RuntimeError(f"Gateway did not return expected status {expected_code}")
    if expected_code != 200:
        return None
    events = [value.removeprefix(b"data: ") for value in stream.splitlines() if value.startswith(b"data: ")]
    if len(events) < 3 or events[-1] != b"[DONE]":
        raise RuntimeError("Missing gateway stream completion")
    choices = [json.loads(event)["choices"][0] for event in events[:-1]]
    if choices[-1]["finish_reason"] != "stop":
        raise RuntimeError("Unexpected gateway finish reason")
    return "".join(choice["delta"]["content"] for choice in choices[:-1])


def main():
    with tempfile.TemporaryDirectory(prefix="gcai-wire-") as scratch:
        classes = Path(scratch)
        subprocess.run(
            ["javac", "--release", "17", "-encoding", "UTF-8", "-d", str(classes),
             str(JAVA / "LocalTurnController.java"), str(JAVA / "LocalQualificationRequest.java"),
             str(Path(__file__).with_name("AndroidQualificationWireProbe.java"))],
            timeout=25, check=True,
        )
        echo = [sys.executable, "-I", "-c",
                "import sys; print(sys.stdin.buffer.read().hex(), end='', flush=True)"]
        with local_chat_session(echo, request_limit=1, admission_seconds=60) as (origin, token):
            wrong = ("_" if token[0] != "_" else "A") + token[1:]
            run_probe(classes, origin, wrong, "single", 401)
            run_probe(classes, origin, token, "selected", 400)
            if run_probe(classes, origin, token, "single", 200) != PROMPT.encode().hex():
                raise RuntimeError("Plain prompt changed at the worker boundary")
            run_probe(classes, origin, token, "single", 429)

        with local_chat_session(echo, request_limit=2, admission_seconds=60,
                                allow_history=True) as (origin, token):
            current = [{"role": "user", "content": PROMPT}]
            if run_probe(classes, origin, token, "selected", 200) != history_frame(HISTORY + current).hex():
                raise RuntimeError("Selected exchange changed at the worker boundary")
            if run_probe(classes, origin, token, "single", 200) != history_frame(current).hex():
                raise RuntimeError("Gateway replayed history into an ordinary request")

    print("Android request encoder → Python gateway: UTF-8, explicit history, no replay, auth and budget pass.")


if __name__ == "__main__":
    main()
