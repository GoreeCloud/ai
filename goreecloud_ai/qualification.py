"""Explicit, non-persistent, synthetic qualification of an operator-owned local model."""
import argparse
import json
import os
import sys
import time

from .gateway import GatewayError, ModelGateway

PROMPT = "What is two plus two? Reply with only the digit."


def probe(gateway, model):
    """Measure completed requests; never return raw model text or credentials."""
    start = time.monotonic()
    answer = gateway.chat(model, PROMPT)
    completion_ms = round((time.monotonic() - start) * 1000, 2)
    if not answer.strip():
        raise GatewayError("Empty completion")
    start = time.monotonic()
    first_ms = None
    chunks = []
    stream = gateway.stream_chat(model, PROMPT)
    try:
        for chunk in stream:
            if first_ms is None:
                first_ms = round((time.monotonic() - start) * 1000, 2)
            chunks.append(chunk)
    finally:
        stream.close()
    stream_ms = round((time.monotonic() - start) * 1000, 2)
    text = "".join(chunks)
    if not text.strip():
        raise GatewayError("Empty completed stream")
    completion_match = answer.strip() == "4"
    stream_match = text.strip() == "4"
    return {
        "schema": 1,
        "transport": "operator-configured-loopback",
        "completion_ms": completion_ms,
        "stream_first_text_ms": first_ms,
        "stream_total_ms": stream_ms,
        "stream_chunks": len(chunks),
        "completion_bytes": len(answer.encode("utf-8")),
        "stream_bytes": len(text.encode("utf-8")),
        "completion_expected_answer": completion_match,
        "stream_expected_answer": stream_match,
        "status": "pass" if completion_match and stream_match else "answer-mismatch",
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description="Synthetic local-model qualification; no installation or storage")
    parser.add_argument("--endpoint", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--confirm-local", action="store_true",
                        help="Confirm the configured endpoint is an authorized local test runtime")
    args = parser.parse_args(argv)
    if not args.confirm_local:
        parser.error("Explicit local runtime confirmation required")
    try:
        gateway = ModelGateway(args.endpoint, os.environ.get("GCAI_LOCAL_TOKEN", ""))
        report = probe(gateway, args.model)
    except (GatewayError, UnicodeError):
        # No provider response, endpoint details, token or prompt in the report.
        print(json.dumps({"schema": 1, "status": "request-failed"}))
        return 1
    print(json.dumps(report, sort_keys=True))
    return 0 if report["status"] == "pass" else 2


if __name__ == "__main__":
    sys.exit(main())
