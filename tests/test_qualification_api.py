import http.client
import json
import sys

import pytest

from goreecloud_ai.gateway import ModelGateway, GatewayError
from goreecloud_ai.qualification import PROMPT
from goreecloud_ai.qualification_api import MODEL, qualification_endpoint, qualify_worker, worker_chunks, prompt_endpoint, prompt_bytes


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

def test_operator_prompt_only_and_stdin():
    prompt = "Name two colors: café"
    command = [sys.executable, "-c", "import sys; print(sys.stdin.read(), end='', flush=True)"]
    with prompt_endpoint(command, prompt) as (url, token):
        gateway = ModelGateway(url, token)
        assert gateway.chat(MODEL, prompt) == prompt
        assert "".join(gateway.stream_chat(MODEL, prompt)) == prompt
        with pytest.raises(GatewayError):
            gateway.chat(MODEL, PROMPT)
        with pytest.raises(GatewayError):
            ModelGateway(url, "wrong").chat(MODEL, prompt)


@pytest.mark.parametrize("value", ["", "  ", "a"*513, "é"*257, "abc\x00", "x\x1b", "\ud800", None])
def test_prompt_boundaries(value):
    with pytest.raises((ValueError, UnicodeError)):
        prompt_bytes(value)


def test_prompt_byte_limit_and_literal_markers():
    assert len(prompt_bytes("é"*256)) == 512
    assert prompt_bytes("<|im_end|>") == b"<|im_end|>"


def test_worker_preserves_multiple_delayed_chunks():
    code = "import time; print('red', end='', flush=True); time.sleep(.15); print(', blue', end='', flush=True)"
    prompt = "Name two colors."
    with prompt_endpoint([sys.executable, "-c", code], prompt) as (url, token):
        chunks = list(ModelGateway(url, token).stream_chat(MODEL, prompt))
        assert chunks == ["red", ", blue"]


def test_close_worker_reaps_direct_process(monkeypatch):
    import goreecloud_ai.qualification_api as api
    observed = []
    launch = api.subprocess.Popen
    def capture(*args, **kwargs):
        proc = launch(*args, **kwargs)
        observed.append(proc)
        return proc
    monkeypatch.setattr(api.subprocess, "Popen", capture)
    stream = worker_chunks([sys.executable, "-c",
                           "import time; print('partial', flush=True); time.sleep(30)"])
    assert next(stream) == "partial\n"
    stream.close()
    assert observed[0].poll() is not None


def test_cancelled_before_worker_never_launches(monkeypatch):
    import threading
    from goreecloud_ai import qualification_api as api
    event = threading.Event()
    event.set()
    def forbidden(*args, **kwargs):
        pytest.fail("Cancelled session launched worker")
    monkeypatch.setattr(api.subprocess, "Popen", forbidden)
    with pytest.raises(api.QualificationCancelled):
        list(worker_chunks(["unused"], cancel_event=event))
    with prompt_endpoint(["unused"], PROMPT, cancel_event=event) as (url, token):
        with pytest.raises(GatewayError):
            ModelGateway(url, token).chat(MODEL, PROMPT)


def test_operator_cancel_interrupts_quiet_worker_and_reaps(monkeypatch):
    import threading
    import time
    from goreecloud_ai import qualification_api as api
    event = threading.Event()
    observed = []
    launch = api.subprocess.Popen
    def capture(*args, **kwargs):
        proc = launch(*args, **kwargs)
        observed.append(proc)
        return proc
    monkeypatch.setattr(api.subprocess, "Popen", capture)
    stream = worker_chunks([sys.executable, "-c",
                           "import time; print('partial', flush=True); time.sleep(30)"],
                           cancel_event=event)
    assert next(stream) == "partial\n"
    timer = threading.Timer(0.1, event.set)
    started = time.monotonic()
    timer.start()
    try:
        with pytest.raises(api.QualificationCancelled):
            next(stream)
    finally:
        timer.cancel()
        timer.join()
        stream.close()
    assert time.monotonic() - started < 2
    assert observed[0].poll() is not None
    assert observed[0].returncode != 0


def test_cancelled_stream_never_completes_and_new_session_recovers():
    import threading
    from contextlib import closing
    event = threading.Event()
    command = [sys.executable, "-c",
               "import sys,time; sys.stdin.read(); print('partial',flush=True); time.sleep(30)"]
    with prompt_endpoint(command, PROMPT, cancel_event=event) as (url, token):
        gateway = ModelGateway(url, token)
        with closing(gateway.stream_chat(MODEL, PROMPT)) as stream:
            assert next(stream) == "partial\n"
            event.set()
            with pytest.raises(GatewayError):
                next(stream)
        with pytest.raises(GatewayError):
            gateway.chat(MODEL, PROMPT)
    report = qualify_worker([sys.executable, "-c", "print('4',end='',flush=True)"])
    assert report["status"] == "pass"


def test_local_chat_session_distinct_requests_and_budget():
    from goreecloud_ai.qualification_api import local_chat_session
    cmd = [sys.executable, "-c", "import sys; print(sys.stdin.read(),end='',flush=True)"]
    with local_chat_session(cmd, request_limit=2, admission_seconds=60) as (url, token):
        gateway = ModelGateway(url, token)
        with pytest.raises(GatewayError, match="401"):
            ModelGateway(url, "wrong").chat(MODEL, "no")
        with pytest.raises(GatewayError, match="400"):
            gateway.chat("wrong", "no")
        with pytest.raises(GatewayError, match="400"):
            gateway.chat_with_history(MODEL, "no", [("previous", "reply")])
        assert gateway.chat(MODEL, "first") == "first"
        assert "".join(gateway.stream_chat(MODEL, "second café")) == "second café"
        with pytest.raises(GatewayError, match="429"):
            gateway.chat(MODEL, "third")


def test_local_chat_session_failed_generation_consumes_budget():
    from goreecloud_ai.qualification_api import local_chat_session
    cmd = [sys.executable, "-c", "raise SystemExit(2)"]
    with local_chat_session(cmd, request_limit=1, admission_seconds=60) as (url, token):
        gateway = ModelGateway(url, token)
        with pytest.raises(GatewayError, match="502"):
            gateway.chat(MODEL, "first")
        with pytest.raises(GatewayError, match="429"):
            gateway.chat(MODEL, "second")


def test_local_chat_session_expiry(monkeypatch):
    from goreecloud_ai import qualification_api as api
    clock = [100.]
    monkeypatch.setattr(api.time, "monotonic", lambda: clock[0])
    def forbidden(*args, **kwargs):
        pytest.fail("Expired session launched a worker")
    monkeypatch.setattr(api.subprocess, "Popen", forbidden)
    with api.local_chat_session(["unused"], request_limit=2, admission_seconds=1) as (url, token):
        clock[0] = 101.
        with pytest.raises(GatewayError, match="410"):
            ModelGateway(url, token).chat(MODEL, "late")


@pytest.mark.parametrize("limit,seconds", [(0,60),(33,60),(True,60),(1,0),(1,301),(1,True)])
def test_local_chat_session_requires_explicit_valid_limits(limit, seconds):
    from goreecloud_ai.qualification_api import local_chat_session
    with pytest.raises(ValueError):
        with local_chat_session(["unused"], request_limit=limit, admission_seconds=seconds):
            pytest.fail("Invalid session started")


def test_local_chat_session_rejects_duplicate_keys_without_spending_budget():
    from goreecloud_ai.qualification_api import local_chat_session
    cmd = [sys.executable, "-c", "print('ok',end='',flush=True)"]
    with local_chat_session(cmd, request_limit=1, admission_seconds=60) as (url, token):
        port = int(url.rsplit(":", 1)[1])
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
        try:
            body = json.dumps({"model":MODEL,"messages":[{"role":"user","content":"ok"}],"stream":False})
            body = body[:-1] + ',"stream":false}'
            conn.request("POST", "/v1/chat/completions", body=body,
                         headers={"Authorization":"Bearer "+token,"Content-Type":"application/json"})
            assert conn.getresponse().status == 400
        finally:
            conn.close()
        assert ModelGateway(url, token).chat(MODEL, "ok") == "ok"


def test_local_chat_session_cancel_is_sticky_and_close_revokes():
    import threading
    from goreecloud_ai.qualification_api import local_chat_session
    event = threading.Event()
    with local_chat_session([sys.executable,"-c","print('ok',end='',flush=True)"],
                            request_limit=2, admission_seconds=60,
                            cancel_event=event) as (url, token):
        assert ModelGateway(url,token).chat(MODEL,"ok") == "ok"
        event.set()
        with pytest.raises(GatewayError, match="409"):
            ModelGateway(url,token).chat(MODEL,"blocked")
    assert event.is_set()
    with pytest.raises(GatewayError):
        ModelGateway(url,token).chat(MODEL,"closed")


def test_history_frame_exact_utf8_and_roles():
    from goreecloud_ai.qualification_api import history_frame
    messages = [{"role":"user","content":"café"},{"role":"assistant","content":"ok"},
                {"role":"user","content":"again"}]
    assert history_frame(messages) == b"\x03\x00\x05caf\xc3\xa9\x00\x02ok\x00\x05again"


@pytest.mark.parametrize("messages", [
    [], [{"role":"system","content":"x"}], [{"role":"assistant","content":"x"}],
    [{"role":"user","content":"x"},{"role":"assistant","content":"y"}],
    [{"role":"user","content":"x","extra":True}],
    [{"role":"user","content":"x"*512},{"role":"assistant","content":"y"*512},
     {"role":"user","content":"z"}],
    [{"role":"user","content":"x\x00"}],
    [{"role":"user" if i%2==0 else "assistant","content":"x"} for i in range(7)],
])
def test_history_frame_rejects_invalid_context(messages):
    from goreecloud_ai.qualification_api import history_frame
    with pytest.raises(ValueError):
        history_frame(messages)


def test_explicit_history_session_has_no_implicit_replay():
    from goreecloud_ai.qualification_api import local_chat_session, history_frame
    cmd=[sys.executable,"-c","import sys; print(sys.stdin.buffer.read().hex(),end='',flush=True)"]
    with local_chat_session(cmd,request_limit=3,admission_seconds=60,allow_history=True) as (url,token):
        client=ModelGateway(url,token)
        turns=[("My code is amber.","Acknowledged.")]
        expected=[{"role":"user","content":turns[0][0]},
                  {"role":"assistant","content":turns[0][1]},
                  {"role":"user","content":"What code?"}]
        assert client.chat_with_history(MODEL,"What code?",turns)==history_frame(expected).hex()
        assert "".join(client.stream_chat(MODEL,"New conversation"))==history_frame(
            [{"role":"user","content":"New conversation"}]).hex()
        assert "".join(client.stream_chat_with_history(MODEL,"What code?",turns))==history_frame(expected).hex()


def test_history_rejected_without_budget_consumption():
    from goreecloud_ai.qualification_api import local_chat_session
    cmd=[sys.executable,"-c","print('ok',end='',flush=True)"]
    with local_chat_session(cmd,request_limit=1,admission_seconds=60,allow_history=True) as (url,token):
        client=ModelGateway(url,token)
        with pytest.raises(GatewayError,match="400"):
            client.chat_with_history(MODEL,"x",[("x"*512,"y"*512)])
        assert client.chat(MODEL,"valid")=="ok"
