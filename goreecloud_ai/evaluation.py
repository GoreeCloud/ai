"""Versioned, fixed synthetic local model evaluation; no model admission implied."""
import argparse
from dataclasses import dataclass
import hashlib
import json
import os
import sys
import time

from .gateway import GatewayError, ModelGateway

SUITE_ID = "local-exact-answer-v1"


@dataclass(frozen=True)
class Case:
    id: str
    prompt: str
    expected: str


CASES = (
    Case("arithmetic", "What is 7 + 5? Reply with only the number.", "12"),
    Case("logic", "All pims are nobs. A is a pim. Is A a nob? Reply yes or no only.", "yes"),
    Case("ordering", "Sort these numbers ascending: 8, 2, 5. Reply with only comma-separated digits, no spaces.", "2,5,8"),
    Case("instruction", "Reply with exactly the word BLUE in uppercase, nothing else.", "BLUE"),
    Case("correction", "A draft says 9 - 4 = 6. Correct it. Reply with only the number.", "5"),
    Case("uncertainty", "An unopened box contains either red or blue. No other information is given. Which color is it? Reply unknown if undetermined, otherwise red or blue.", "unknown"),
)


def suite_digest():
    data = [[c.id, c.prompt, c.expected] for c in CASES]
    return hashlib.sha256(json.dumps(data, ensure_ascii=True,
                                      separators=(",", ":")).encode("ascii")).hexdigest()


def evaluate(complete):
    """Run a fixed ordered suite using a trusted caller-owned completion adapter.

    The adapter is not selected by the model. Only exact answers after trimming
    surrounding whitespace count. Stop on the first request/encoding failure.
    No prompt, response, model ID, endpoint, exception detail or credential is
    returned. Caller must separately attest actual model/runtime provenance.
    """
    results = []
    for case in CASES:
        start = time.monotonic()
        try:
            answer = complete(case.prompt)
            if not isinstance(answer, str) or not answer.strip():
                raise GatewayError("Invalid evaluation completion")
            size = len(answer.encode("utf-8"))
        except (GatewayError, UnicodeError):
            results.append({"case": case.id, "status": "request-failed",
                            "elapsed_ms": round((time.monotonic() - start) * 1000, 2)})
            break
        results.append({
            "case": case.id,
            "status": "match" if answer.strip() == case.expected else "mismatch",
            "response_bytes": size,
            "elapsed_ms": round((time.monotonic() - start) * 1000, 2),
        })
    matches = sum(r["status"] == "match" for r in results)
    failures = sum(r["status"] == "request-failed" for r in results)
    completed = len(results) - failures
    return {
        "schema": 1,
        "suite": SUITE_ID,
        "suite_sha256": suite_digest(),
        "cases_total": len(CASES),
        "cases_attempted": len(results),
        "cases_completed": completed,
        "matches": matches,
        "mismatches": completed - matches,
        "request_failures": failures,
        "status": "request-failed" if failures else (
            "pass" if matches == len(CASES) else "answer-mismatch"),
        "results": results,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Fixed synthetic local-model evaluation; no installation or storage")
    parser.add_argument("--endpoint", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--confirm-local", action="store_true",
                        help="Confirm an authorized, separately qualified local test runtime")
    args = parser.parse_args(argv)
    if not args.confirm_local:
        parser.error("Explicit local runtime confirmation required")
    try:
        gateway = ModelGateway(args.endpoint, os.environ.get("GCAI_LOCAL_TOKEN", ""))
        report = evaluate(lambda prompt: gateway.chat(args.model, prompt))
    except (GatewayError, UnicodeError):
        print(json.dumps({"schema": 1, "suite": SUITE_ID,
                          "status": "request-failed"}))
        return 1
    print(json.dumps(report, sort_keys=True))
    return {"pass": 0, "answer-mismatch": 2, "request-failed": 1}[report["status"]]


if __name__ == "__main__":
    sys.exit(main())
