import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
import time

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.conversation_browser import ConversationBrowser, ConversationSession
from goreecloud_ai.conversation_composer import ConversationComposer
from goreecloud_ai.gateway import GatewayError
from goreecloud_ai.history import HistoryError
from goreecloud_ai.project_chats import ProjectChats
from goreecloud_ai.project_models import ProjectModels


@pytest.fixture
def workspace(tmp_path,monkeypatch):
    received = []
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            data = self.rfile.read(int(self.headers["Content-Length"]))
            received.append((self.path,self.headers.get("Authorization"),json.loads(data)))
            response = json.dumps({"choices":[{"message":{"content":"Reply 😀"}}]}).encode()
            self.send_response(200)
            self.send_header("Content-Length",str(len(response)))
            self.end_headers()
            self.wfile.write(response)
        def log_message(self,*args):
            pass
    server = HTTPServer(("127.0.0.1",0),Handler)
    thread = Thread(target=server.serve_forever,daemon=True)
    thread.start()
    try:
        accounts = AccountStore(tmp_path/"profiles")
        accounts.add(Account("alpha","Alpha",f"http://127.0.0.1:{server.server_port}","general"))
        monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_ALPHA","synthetic-token")
        chats = ProjectChats(accounts)
        project = chats.create("alpha","Selected")
        chat = chats.create_chat("alpha",project,0)
        chats.append_chat("alpha",project,1,chat,0,"Old private text","Old answer",
                          requested_model="general",model_alias="default")
        yield accounts,chats,project,chat,received
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


def test_exact_reviewed_prompt_real_loopback_and_saved_provenance(workspace):
    accounts,chats,project,chat,received = workspace
    models = ProjectModels(accounts)
    models.set_model("alpha",project,1,"project-model")
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,2,1,"Café\r\n😀")
    with pytest.raises(HistoryError):
        service.send(plan)
    assert received == []
    assert service.send(plan,confirmed=True) == 2
    assert received == [("/v1/chat/completions","Bearer synthetic-token",{
        "model":"project-model","messages":[{"role":"user","content":"Café\r\n😀"}],"stream":False})]
    revision,turns = chats.read_chat("alpha",project,chat)
    assert revision == 2 and turns[-1]["assistant"] == "Reply 😀"
    assert turns[-1]["provenance"]["model_scope"] == "project"
    assert turns[-1]["provenance"]["requested_model"] == "project-model"
    with pytest.raises(HistoryError):
        service.send(plan,confirmed=True)
    assert len(received) == 1


def test_stale_model_and_missing_token_no_transport(workspace,monkeypatch):
    accounts,chats,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,1,1,"Draft")
    monkeypatch.delenv("GCAI_ACCOUNT_TOKEN_ALPHA")
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_BETA","other-token")
    with pytest.raises(GatewayError):
        service.send(plan,confirmed=True)
    monkeypatch.setenv("GCAI_ACCOUNT_TOKEN_ALPHA","synthetic-token")
    ProjectModels(accounts).set_model("alpha",project,1,"changed")
    with pytest.raises(HistoryError):
        service.send(plan,confirmed=True)
    assert received == [] and chats.read_chat("alpha",project,chat)[0] == 1


def test_inflight_revision_change_no_saved_turn(workspace,monkeypatch):
    accounts,chats,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,1,1,"Question")
    from goreecloud_ai.gateway import ModelGateway
    real = ModelGateway.chat
    def race(gateway,model,prompt):
        answer = real(gateway,model,prompt)
        chats.rename("alpha",project,1,"Changed")
        return answer
    monkeypatch.setattr(ModelGateway,"chat",race)
    with pytest.raises(HistoryError,match="no turn confirmed"):
        service.send(plan,confirmed=True)
    assert len(received)==1 and chats.read_chat("alpha",project,chat)[0]==1


@pytest.mark.parametrize("prompt",[" ","x"*32769,"bad\x00text","\ud800"])
def test_invalid_prompt_no_transport(workspace,prompt):
    accounts,_,project,chat,received = workspace
    with pytest.raises(HistoryError):
        ConversationComposer(accounts,"alpha",project).prepare(chat,1,1,prompt)
    assert received == []


def test_widget_confirm_change_and_send(workspace,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received = workspace
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog = view.composer
        dialog.text.insert("1.0","Draft")
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
        dialog.send_button.invoke()
        assert received == [] and dialog.draft()=="Draft"
        def change(*args,**kwargs):
            dialog.text.insert("end-1c","!")
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",change)
        dialog.send_button.invoke()
        assert received == [] and dialog.draft()=="Draft!"
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        dialog.send_button.invoke()
        deadline = time.monotonic()+5
        while view.composer is not None and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert view.composer is None
        assert chats.read_chat("alpha",project,chat)[0]==2
        assert received[0][2]["messages"]==[{"role":"user","content":"Draft!"}]
        assert view.chats.selection()==(chat,)
    finally:
        root.destroy()
