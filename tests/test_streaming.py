import io
import json
import threading
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, HTTPServer
from unittest.mock import patch
import pytest
from goreecloud_ai.gateway import GatewayError, ModelGateway
from goreecloud_ai.accounts import Account,AccountStore
from goreecloud_ai.account_cli import main

def event(delta, reason=None, index=0):
    return b"data: "+json.dumps({"choices":[{"index":index,"delta":delta,"finish_reason":reason}]}).encode()+b"\n\n"

DONE=b"data: [DONE]\n\n"
FINISH=event({},"stop")

@contextmanager
def server(body, content_type="text/event-stream", status=200):
    observed=[]
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args): pass
        def do_POST(self):
            observed.append((self.path,self.headers.get("Authorization"),json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
            self.send_response(status)
            self.send_header("Content-Type",content_type)
            self.send_header("Content-Length",str(len(body)))
            self.end_headers()
            self.wfile.write(body)
    with HTTPServer(("127.0.0.1",0),Handler) as s:
        worker=threading.Thread(target=s.serve_forever,daemon=True)
        worker.start()
        try: yield f"http://127.0.0.1:{s.server_port}",observed
        finally: s.shutdown(); worker.join()

def test_loopback_stream_request_and_text():
    with server(b":heartbeat\n\n"+event({"role":"assistant"})+event({"content":"hello "})+event({"content":"世界"})+FINISH+DONE) as (url,observed):
        assert list(ModelGateway(url,"fixture").stream_chat("local","question"))==["hello ","世界"]
        assert observed==[("/v1/chat/completions","Bearer fixture",{"model":"local","messages":[{"role":"user","content":"question"}],"stream":True})]

@pytest.mark.parametrize("body",[
    event({"content":"partial"}),
    DONE,
    event({"tool_calls":[]})+FINISH+DONE,
    event({"content":3})+FINISH+DONE,
    event({"content":"x"},index=1)+FINISH+DONE,
    event({},"tool_calls")+DONE,
    b"data: not-json\n\n",
    b"data: "+b"x"*65536+b"\n\n",
    FINISH+event({"content":"late"})+DONE,
    b"data: [DONE]",
])
def test_invalid_streams(body):
    with server(body) as (url,_):
        with pytest.raises(GatewayError):
            list(ModelGateway(url,"fixture").stream_chat("local","question"))

def test_partial_is_not_success():
    with server(event({"content":"partial"})) as (url,_):
        stream=ModelGateway(url,"fixture").stream_chat("local","question")
        assert next(stream)=="partial"
        with pytest.raises(GatewayError): next(stream)

def test_wrong_content_type_and_status():
    for typ,status in (("application/json",200),("text/event-stream",401)):
        with server(DONE,typ,status) as (url,_):
            with pytest.raises(GatewayError):
                list(ModelGateway(url,"fixture").stream_chat("local","question"))

def test_generator_close_releases_connection():
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as factory:
        c=factory.return_value
        r=c.getresponse.return_value
        r.status=200; r.getheader.return_value="text/event-stream"
        r.readline.side_effect=event({"content":"x"}).splitlines(keepends=True)
        stream=ModelGateway("http://127.0.0.1:8080","fixture").stream_chat("local","question")
        assert next(stream)=="x"
        stream.close()
        c.close.assert_called_once()

def test_cli_private_stream_and_no_history(tmp_path,monkeypatch,capsys):
    store=AccountStore(tmp_path/"profiles")
    with server(event({"content":"hello\x1b"})+FINISH+DONE) as (url,observed):
        store.add(Account("personal","Personal",url,"local"))
        monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
        args=["--state-dir",str(store.root),"chat","--id","personal","--stream","--private"]
        with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(b"question"))):
            assert main(args)==0
        assert capsys.readouterr().out=="hello\\u001b\n"
        assert len(observed)==1
        assert not (store.root/"conversations.sqlite3").exists()
        assert main(args+["--conversation","a"*32])==1
        assert len(observed)==1

def test_validate_all_context_pairs_even_outside_budget():
    gateway=ModelGateway("http://127.0.0.1:8080","fixture")
    with pytest.raises(GatewayError):
        gateway.chat_with_history("local","x",[None,("a"*32768,"b")])

def test_first_fragment_precedes_provider_completion():
    ready=threading.Event()
    release=threading.Event()
    sent_finish=threading.Event()
    first=event({"content":"first"})
    rest=event({"content":"second"})+FINISH+DONE
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args): pass
        def do_POST(self):
            self.rfile.read(int(self.headers["Content-Length"]))
            self.send_response(200)
            self.send_header("Content-Type","text/event-stream")
            self.send_header("Content-Length",str(len(first)+len(rest)))
            self.end_headers()
            self.wfile.write(first)
            self.wfile.flush()
            ready.set()
            if release.wait(3):
                self.wfile.write(rest)
                self.wfile.flush()
                sent_finish.set()
    with HTTPServer(("127.0.0.1",0),Handler) as s:
        worker=threading.Thread(target=s.serve_forever,daemon=True)
        worker.start()
        stream=ModelGateway(f"http://127.0.0.1:{s.server_port}","fixture").stream_chat("local","question")
        try:
            assert next(stream)=="first"
            assert ready.wait(1)
            assert not sent_finish.is_set()
            release.set()
            assert list(stream)==["second"]
            assert sent_finish.wait(1)
        finally:
            release.set()
            stream.close()
            s.shutdown()
            worker.join()

@pytest.mark.parametrize("limit",["MAX_RESPONSE_BYTES","MAX_STREAM_EVENTS"])
def test_stream_budget(limit,monkeypatch):
    monkeypatch.setattr("goreecloud_ai.gateway."+limit,1)
    with server(event({"content":"first"})+FINISH+DONE) as (url,observed):
        with pytest.raises(GatewayError):
            list(ModelGateway(url,"fixture").stream_chat("local","question"))
        assert len(observed)==1

def _saved_fixture(tmp_path,monkeypatch,url):
    from goreecloud_ai.history import HistoryStore
    store=AccountStore(tmp_path/"profiles")
    store.add(Account("personal","Personal",url,"local"))
    store.add(Account("goreecloud","GoreeCloud",url,"other"))
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_PERSONAL","fixture")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_GOREECLOUD","other-fixture")
    history=HistoryStore(store)
    identifier=history.create("personal")
    args=["--state-dir",str(store.root),"chat","--id","personal","--stream","--conversation",identifier]
    return history,identifier,args

def _run_saved(args,prompt=b"new question"):
    with patch("goreecloud_ai.account_cli.sys.stdin",io.TextIOWrapper(io.BytesIO(prompt))):
        return main(args)

@pytest.mark.parametrize("resume",[False,True])
def test_completed_stream_saves_exact_turn(tmp_path,monkeypatch,capsys,resume):
    with server(event({"content":"hello "})+event({"content":"世界"})+FINISH+DONE) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        h.append("personal",i,0,"old question","old answer")
        assert _run_saved(args+(["--resume"] if resume else []))==0
        assert h.read("personal",i)==(2,[("old question","old answer"),("new question","hello 世界")])
        expected=[{"role":"user","content":"new question"}]
        if resume:
            expected=[{"role":"user","content":"old question"},{"role":"assistant","content":"old answer"}]+expected
        assert observed[0][2]["messages"]==expected
        assert capsys.readouterr().out=="hello 世界\n"

@pytest.mark.parametrize("body",[event({"content":"partial"}),event({"content":"partial"})+DONE,event({"content":"partial"})+FINISH])
def test_interrupted_stream_never_appends(tmp_path,monkeypatch,capsys,body):
    with server(body) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        h.append("personal",i,0,"old","answer")
        assert _run_saved(args+["--resume"])==1
        assert h.read("personal",i)==(1,[("old","answer")])
        out=capsys.readouterr()
        assert out.out=="partial"
        assert "GoreeCloud AI:" in out.err
        assert len(observed)==1

def test_revision_conflict_after_display_does_not_save(tmp_path,monkeypatch,capsys):
    with server(event({"content":"complete"})+FINISH+DONE) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        original=ModelGateway.stream_chat
        def concurrent(self,model,prompt):
            yield from original(self,model,prompt)
            h.append("personal",i,0,"other request","other answer")
        with patch.object(ModelGateway,"stream_chat",concurrent):
            assert _run_saved(args)==1
        assert h.read("personal",i)==(1,[("other request","other answer")])
        assert "no turn saved" in capsys.readouterr().err

def test_cross_account_and_memory_rejected_before_transport(tmp_path,monkeypatch,capsys):
    with server(FINISH+DONE) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        wrong=[("goreecloud" if x=="personal" else x) for x in args]
        assert _run_saved(wrong)==1
        assert _run_saved(args+["--use-memory","a"*32,"0"])==1
        assert _run_saved(args+["--private"])==1
        assert observed==[]
        assert h.read("personal",i)==(0,[])

def test_stream_resume_bounded_history():
    with server(event({"content":"ok"})+FINISH+DONE) as (url,observed):
        g=ModelGateway(url,"fixture")
        assert list(g.stream_chat_with_history("local","new",[("a"*32768,"b"),("recent","answer")]))==["ok"]
        assert observed[0][2]["messages"]==[{"role":"user","content":"recent"},{"role":"assistant","content":"answer"},{"role":"user","content":"new"}]

@pytest.mark.parametrize("streaming",[False,True])
def test_saved_alternate_model_provenance(tmp_path,monkeypatch,capsys,streaming):
    from goreecloud_ai.models import ModelCatalog
    body=event({"content":"answer"})+FINISH+DONE if streaming else b'{"choices":[{"message":{"content":"answer"}}]}'
    with server(body, "text/event-stream" if streaming else "application/json") as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        ModelCatalog(h.accounts).add("personal","reasoning","selected",streaming=True)
        args=args if streaming else [x for x in args if x!="--stream"]
        assert _run_saved(args+["--model-alias","reasoning"])==0
        assert h.read_records("personal",i)[1][0]["model_provenance"]=={"requested_model":"selected","model_alias":"reasoning"}
        assert observed[0][1]=="Bearer fixture"
        assert observed[0][2]["model"]=="selected"
        ModelCatalog(h.accounts).remove("personal","reasoning")
        assert h.read_records("personal",i)[1][0]["model_provenance"]["requested_model"]=="selected"

def test_interrupted_alternate_has_no_provenance(tmp_path,monkeypatch):
    from goreecloud_ai.models import ModelCatalog
    with server(event({"content":"partial"})) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        ModelCatalog(h.accounts).add("personal","small","selected",streaming=True)
        assert _run_saved(args+["--model-alias","small"])==1
        assert h.read_records("personal",i)==(0,[])

def test_switch_model_in_resumed_conversation(tmp_path,monkeypatch):
    from goreecloud_ai.models import ModelCatalog
    with server(event({"content":"new answer"})+FINISH+DONE) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        h.append("personal",i,0,"old question","old answer",requested_model="local",model_alias="default")
        ModelCatalog(h.accounts).add("personal","reasoning","selected",streaming=True)
        assert _run_saved(args+["--model-alias","reasoning","--resume"])==0
        assert observed[0][2]["messages"]==[{"role":"user","content":"old question"},{"role":"assistant","content":"old answer"},{"role":"user","content":"new question"}]
        assert observed[0][2]["model"]=="selected"
        assert [r["model_provenance"]["requested_model"] for r in h.read_records("personal",i)[1]]==["local","selected"]

def test_default_model_provenance_saved(tmp_path,monkeypatch):
    with server(event({"content":"answer"})+FINISH+DONE) as (url,_):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        assert _run_saved(args)==0
        assert h.read_records("personal",i)[1][0]["model_provenance"]=={"requested_model":"local","model_alias":"default"}

def test_project_chat_copy_stream_over_loopback(tmp_path,monkeypatch):
    from goreecloud_ai.projects import ProjectStore
    with server(event({"content":"Answer"})+FINISH+DONE) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        h.append("personal",i,0,"Selected question","Selected answer")
        h.append("personal",i,1,"Unrelated question","Unrelated answer")
        p=ProjectStore(h.accounts)
        project=p.create("personal","Research")
        item=p.copy_chat("personal",project,0,i,2,[1],"Reference")
        p.set_instructions("personal",project,1,"Use simple language.")
        args=["--state-dir",str(h.accounts.root),"chat","--id","personal","--stream","--project-context",project,"2","--project-item",item,"--project-instructions"]
        assert _run_saved(args)==0
        assert len(observed)==1
        _,token,request=observed[0]
        assert token=="Bearer fixture"
        assert request["stream"] is True and len(request["messages"])==1
        message=request["messages"][0]
        assert message["role"]=="user"
        data=json.loads(message["content"].split("\n",1)[1])
        assert data["project_context"]["instructions"]=="Use simple language."
        assert data["project_context"]["references"]==[{"kind":"chat","copy":{"format":"goreecloud-ai-chat-copy","version":1,"turns":[{"user":"Selected question","assistant":"Selected answer"}]}}]
        assert h.read("personal",i)[0]==2

def test_persistent_project_stream_over_loopback(tmp_path,monkeypatch):
    from goreecloud_ai.project_chats import ProjectChats
    with server(event({"content":"New answer"})+FINISH+DONE) as (url,observed):
        h,i,args=_saved_fixture(tmp_path,monkeypatch,url)
        h.append("personal",i,0,"Personal question","Personal answer")
        p=ProjectChats(h.accounts)
        project=p.create("personal","Research")
        chat=p.create_chat("personal",project,0)
        p.set_instructions("personal",project,1,"Use plain language.")
        p.append_chat("personal",project,2,chat,0,"Prior question","Prior answer",requested_model="local",model_alias="default")
        args=["--state-dir",str(h.accounts.root),"chat","--id","personal","--stream","--project-context",project,"2","--project-conversation",chat,"--project-instructions","--resume"]
        assert _run_saved(args)==0
        request=observed[0][2]
        assert request["messages"][:2]==[{"role":"user","content":"Prior question"},{"role":"assistant","content":"Prior answer"}]
        assert "Use plain language." in request["messages"][2]["content"]
        assert "Personal question" not in json.dumps(request)
        assert p.read_chat("personal",project,chat)[1][-1]["user"]=="new question"
        assert h.read("personal",i)[0]==1
