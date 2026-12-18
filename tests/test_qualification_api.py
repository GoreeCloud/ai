import http.client
import json
import sys

import pytest

from goreecloud_ai.gateway import ModelGateway, GatewayError
from goreecloud_ai.qualification import PROMPT
from goreecloud_ai.qualification_api import MODEL, qualification_endpoint, qualify_worker, worker_chunks


def test_qualified_worker_real_process_and_gateway():
    report = qualify_worker([sys.executable, "-c", "print('4', end='', flush=True)"])
    assert report["status"] == "pass"
    assert report["completion_bytes"] == report["stream_bytes"] == 1
    assert report["stream_chunks"] == 1


def test_reject_wrong_token_model_prompt_without_worker():
    calls = []
    def worker():
        calls.append(True)
        yield "4"
    with qualification_endpoint(worker) as (url, token):
        for credential, model, prompt in [("wrong", MODEL, PROMPT),
                                           (token, "other", PROMPT),
                                           (token, MODEL, "other")]:
            with pytest.raises(GatewayError):
                ModelGateway(url, credential).chat(model, prompt)
        assert calls == []


def test_reject_invalid_request_shape():
    def worker():
        pytest.fail("worker called")
    with qualification_endpoint(worker) as (url, token):
        port = int(url.rsplit(":", 1)[1])
        for body in (b"[]", b"{", b'{"stream":1}', b"x"*2049):
            c = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
            try:
                c.request("POST", "/v1/chat/completions", body=body,
                          headers={"Authorization": "Bearer "+token, "Content-Type": "application/json"})
                assert c.getresponse().status in (400, 413)
            finally:
                c.close()


def test_failed_stream_never_completes():
    def worker():
        yield "4"
        raise RuntimeError("synthetic failure")
    with qualification_endpoint(worker) as (url, token):
        stream = ModelGateway(url, token).stream_chat(MODEL, PROMPT)
        assert next(stream) == "4"
        with pytest.raises(GatewayError):
            next(stream)


def test_failed_completion_rejected():
    def worker():
        yield "4"
        raise RuntimeError("synthetic failure")
    with qualification_endpoint(worker) as (url, token):
        with pytest.raises(GatewayError):
            ModelGateway(url, token).chat(MODEL, PROMPT)


@pytest.mark.parametrize("code", ["raise SystemExit(2)", "print('x'*4097)", "print('', end='')",
                                  "import os; os.write(1,b'\\xff')"])
def test_worker_rejects_invalid_exit_output(code):
    with pytest.raises((RuntimeError, UnicodeError)):
        list(worker_chunks([sys.executable, "-c", code]))


def test_worker_timeout(monkeypatch):
    import goreecloud_ai.qualification_api as api
    monkeypatch.setattr(api, "WORKER_SECONDS", 0.1)
    with pytest.raises(RuntimeError, match="timed out"):
        list(worker_chunks([sys.executable, "-c", "import time; time.sleep(30)"]))
