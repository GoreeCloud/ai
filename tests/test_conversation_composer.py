import gc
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
    # Tk finalizers from earlier destroyed test windows must run on the
    # test's main thread before starting the fixture HTTP thread.
    gc.collect()
    received = []
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            data = self.rfile.read(int(self.headers["Content-Length"]))
            received.append((self.path,self.headers.get("Authorization"),json.loads(data)))
            if received[-1][2]["stream"]:
                self.send_response(200)
                self.send_header("Content-Type","text/event-stream")
                self.end_headers()
                for text in ("Reply ","😀"):
                    event = {"choices":[{"index":0,"delta":{"content":text},"finish_reason":None}]}
                    self.wfile.write(("data: "+json.dumps(event)+"\n\n").encode())
                    self.wfile.flush()
                    time.sleep(.03)
                if received[-1][2]["messages"][-1]["content"] != "Incomplete":
                    self.wfile.write(b'data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n')
                return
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
        gc.collect()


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


def test_reviewed_context_exact_suffix_and_provenance(workspace):
    accounts,chats,project,chat,received = workspace
    chats.append_chat("alpha",project,1,chat,1,"Recent Café","Answer 😀",
                      requested_model="general",model_alias="default")
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,1,2,"Follow-up",history_count=1)
    assert plan.context == (("Recent Café","Answer 😀"),)
    assert service.send(plan,confirmed=True)==3
    assert received[0][2]["messages"] == [
        {"role":"user","content":"Recent Café"},
        {"role":"assistant","content":"Answer 😀"},
        {"role":"user","content":"Follow-up"}]
    assert chats.read_chat("alpha",project,chat)[1][-1]["provenance"]["replayed_turns"] == [2]


@pytest.mark.parametrize("count",[True,-1,2,9])
def test_invalid_context_selection_refused(workspace,count):
    accounts,_,project,chat,received = workspace
    with pytest.raises(HistoryError):
        ConversationComposer(accounts,"alpha",project).prepare(chat,1,1,"Question",history_count=count)
    assert received == []


def test_context_budget_rejects_instead_of_truncating(workspace):
    accounts,_,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    budget = 32768-len("Old private text".encode())-len("Old answer".encode())
    plan = service.prepare(chat,1,1,"x"*budget,history_count=1)
    assert len(plan.context)==1
    with pytest.raises(HistoryError,match="exceed"):
        service.prepare(chat,1,1,"x"*(budget+1),history_count=1)
    assert received == []


def test_changed_reviewed_context_refused(workspace):
    from dataclasses import replace
    accounts,chats,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,1,1,"Question",history_count=1)
    with pytest.raises(HistoryError):
        service.send(replace(plan,context=(("Different","Old answer"),)),confirmed=True)
    chats.append_chat("alpha",project,1,chat,1,"New","Reply",
                      requested_model="general",model_alias="default")
    with pytest.raises(HistoryError,match="changed"):
        service.send(plan,confirmed=True)
    assert received == []


def test_widget_context_review_cancel_change_and_send(workspace,monkeypatch):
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
        assert dialog.history_count.get()=="0"
        dialog.text.insert("1.0","Follow-up")
        dialog.history_count.set("1")
        # Exercise actual modal preview and cancel via its buttons.
        def operate(label):
            from tkinter import ttk
            review = next(w for w in dialog.root.winfo_children() if isinstance(w,tk.Toplevel))
            def walk(w):
                yield w
                for child in w.winfo_children():
                    yield from walk(child)
            preview = next(w for w in walk(review) if isinstance(w,tk.Text))
            assert preview.cget("state")=="disabled"
            assert json.loads(preview.get("1.0","end-1c"))==[
                {"role":"user","content":"Old private text"},
                {"role":"assistant","content":"Old answer"},
                {"role":"user","content":"Follow-up"}]
            next(w for w in walk(review) if isinstance(w,ttk.Button) and w.cget("text")==label).invoke()
        root.after(20,lambda:operate("Cancel"))
        dialog.send_button.invoke()
        assert received==[] and dialog.draft()=="Follow-up"
        def change(plan,question):
            dialog.history_count.set("0")
            return True
        with monkeypatch.context() as m:
            m.setattr(dialog,"_confirm_context",change)
            dialog.send_button.invoke()
        assert received==[] and "changed" in dialog.status.get()
        dialog.history_count.set("1")
        root.after(20,lambda:operate("Send reviewed request"))
        dialog.send_button.invoke()
        deadline=time.monotonic()+5
        while view.composer is not None and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert view.composer is None
        assert len(received)==1 and len(received[0][2]["messages"])==3
        assert chats.read_chat("alpha",project,chat)[1][-1]["provenance"]["replayed_turns"]==[1]
    finally:
        root.destroy()


def test_streaming_exact_context_and_completion(workspace):
    accounts,chats,project,chat,received = workspace
    ProjectModels(accounts).set_model("alpha",project,1,"project-stream",streaming=True)
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,2,1,"Follow-up",history_count=1,streaming=True)
    chunks = []
    def observe(text):
        assert chats.read_chat("alpha",project,chat)[0]==1
        chunks.append(text)
    assert service.send(plan,confirmed=True,on_chunk=observe)==2
    assert chunks==["Reply ","😀"]
    assert received[0][2]=={"model":"project-stream","stream":True,"messages":[
        {"role":"user","content":"Old private text"},
        {"role":"assistant","content":"Old answer"},
        {"role":"user","content":"Follow-up"}]}
    assert chats.read_chat("alpha",project,chat)[1][-1]["assistant"]=="Reply 😀"


def test_incomplete_stream_never_persists_or_falls_back(workspace):
    accounts,chats,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    plan = service.prepare(chat,1,1,"Incomplete",streaming=True)
    chunks=[]
    with pytest.raises(HistoryError,match="no turn confirmed"):
        service.send(plan,confirmed=True,on_chunk=chunks.append)
    assert chunks==["Reply ","😀"]
    assert len(received)==1 and received[0][2]["stream"] is True
    assert chats.read_chat("alpha",project,chat)[0]==1


def test_stream_requires_project_declaration(workspace):
    accounts,chats,project,chat,received = workspace
    ProjectModels(accounts).set_model("alpha",project,1,"no-stream")
    service = ConversationComposer(accounts,"alpha",project)
    with pytest.raises(HistoryError,match="declaration"):
        service.prepare(chat,2,1,"Question",streaming=True)
    assert not received


def test_widget_partial_stream_remains_unsaved(workspace,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root=tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received=workspace
        view=ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog=view.composer
        assert not dialog.streaming.get()
        dialog.text.insert("1.0","Incomplete")
        dialog.streaming.set(True)
        def change(*args,**kwargs):
            dialog.streaming.set(False)
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",change)
        dialog.send_button.invoke()
        assert not received
        dialog.streaming.set(True)
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        dialog.send_button.invoke()
        deadline=time.monotonic()+5
        while dialog.busy and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert not dialog.busy
        assert dialog.preview.get("1.0","end-1c")=="Reply 😀"
        assert dialog.preview.cget("state")=="disabled"
        assert "unsaved" in dialog.status.get()
        assert dialog.draft()=="Incomplete"
        assert chats.read_chat("alpha",project,chat)[0]==1
    finally:
        root.destroy()


def test_stop_before_transport(workspace):
    from goreecloud_ai.conversation_composer import RequestControl, RequestStopped
    accounts,chats,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    plan=service.prepare(chat,1,1,"Question")
    control=RequestControl()
    assert control.stop()
    with pytest.raises(RequestStopped):
        service.send(plan,confirmed=True,control=control)
    assert not received and chats.read_chat("alpha",project,chat)[0]==1


def test_stop_on_stream_chunk_no_save(workspace):
    from goreecloud_ai.conversation_composer import RequestControl, RequestStopped
    accounts,chats,project,chat,received=workspace
    service=ConversationComposer(accounts,"alpha",project)
    plan=service.prepare(chat,1,1,"Question",streaming=True)
    control=RequestControl()
    chunks=[]
    def stop(text):
        chunks.append(text)
        assert control.stop()
    with pytest.raises(RequestStopped):
        service.send(plan,confirmed=True,on_chunk=stop,control=control)
    assert chunks==["Reply "]
    assert len(received)==1 and chats.read_chat("alpha",project,chat)[0]==1


def test_stop_during_complete_response_refuses_save(workspace,monkeypatch):
    from goreecloud_ai.conversation_composer import RequestControl, RequestStopped
    from goreecloud_ai.gateway import ModelGateway
    accounts,chats,project,chat,received=workspace
    service=ConversationComposer(accounts,"alpha",project)
    control=RequestControl()
    original=ModelGateway.chat
    def interrupt(gateway,model,prompt):
        result=original(gateway,model,prompt)
        assert control.stop()
        return result
    monkeypatch.setattr(ModelGateway,"chat",interrupt)
    with pytest.raises(RequestStopped):
        service.send(service.prepare(chat,1,1,"Question"),confirmed=True,control=control)
    assert len(received)==1 and chats.read_chat("alpha",project,chat)[0]==1


def test_stop_too_late_at_atomic_save_boundary(workspace,monkeypatch):
    from goreecloud_ai.conversation_composer import RequestControl
    accounts,chats,project,chat,received=workspace
    service=ConversationComposer(accounts,"alpha",project)
    control=RequestControl()
    append=service.chats.append_chat
    def save(*args,**kwargs):
        assert not control.stop()
        return append(*args,**kwargs)
    monkeypatch.setattr(service.chats,"append_chat",save)
    assert service.send(service.prepare(chat,1,1,"Question"),confirmed=True,control=control)==2
    assert not control.stop()
    assert chats.read_chat("alpha",project,chat)[0]==2


def test_widget_stop_and_refresh_preserve_draft(workspace,monkeypatch):
    from threading import Event
    from goreecloud_ai.gateway import ModelGateway
    tk=pytest.importorskip("tkinter")
    try:
        root=tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    release=Event()
    entered=Event()
    try:
        root.withdraw()
        accounts,chats,project,chat,received=workspace
        view=ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog=view.composer
        dialog.text.insert("1.0","Keep draft 😀")
        original=ModelGateway.chat
        def delayed(gateway,model,prompt):
            entered.set()
            if not release.wait(5):
                raise GatewayError("Fixture timeout")
            return original(gateway,model,prompt)
        monkeypatch.setattr(ModelGateway,"chat",delayed)
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        dialog.send_button.invoke()
        assert entered.wait(2)
        dialog.stop_button.invoke()
        assert "Stopping locally" in dialog.status.get()
        assert dialog.refresh_button.instate(["disabled"])
        release.set()
        deadline=time.monotonic()+5
        while dialog.busy and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert not dialog.busy
        assert "no turn saved" in dialog.status.get()
        assert dialog.draft()=="Keep draft 😀"
        assert chats.read_chat("alpha",project,chat)[0]==1
        chats.append_chat("alpha",project,1,chat,1,"Another","Reply",
                          requested_model="general",model_alias="default")
        chats.rename("alpha",project,1,"Changed")
        dialog.history_count.set("1")
        dialog.refresh_button.invoke()
        assert dialog.project_revision==2 and dialog.chat_revision==2
        assert dialog.history_count.get()=="0"
        assert dialog.draft()=="Keep draft 😀"
        assert "Conversation revision 2" in dialog.scope_label.cget("text")
        dialog.send_button.invoke()
        deadline=time.monotonic()+5
        while view.composer is not None and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert view.composer is None
        assert chats.read_chat("alpha",project,chat)[0]==3
        assert received[-1][2]["messages"]==[{"role":"user","content":"Keep draft 😀"}]
    finally:
        release.set()
        root.destroy()


def test_project_model_switch_isolation_and_stale_review(workspace):
    from goreecloud_ai.models import ModelCatalog
    accounts,chats,project,chat,received=workspace
    models=ProjectModels(accounts)
    other=models.create("alpha","Other")
    models.set_model("alpha",other,0,"other-model")
    catalog=ModelCatalog(accounts)
    catalog.add("alpha","alternate","general-alt")
    before=catalog.list("alpha")
    service=ConversationComposer(accounts,"alpha",project)
    reviewed=service.model_preference(1)
    assert reviewed.effective_model=="general"
    with pytest.raises(HistoryError):
        service.change_preference(reviewed,"project-model",True)
    assert service.change_preference(reviewed,"project-model",True,confirmed=True)
    with pytest.raises(HistoryError):
        service.change_preference(reviewed,None,False,confirmed=True)
    current=service.model_preference(2)
    assert current.model=="project-model" and current.streaming_declared is True
    assert not service.change_preference(current,"project-model",True,confirmed=True)
    assert not received
    assert service.send(service.prepare(chat,2,1,"Question"),confirmed=True)==2
    assert received[-1][2]["model"]=="project-model"
    assert service.change_preference(current,None,False,confirmed=True)
    assert service.model_preference(3).effective_model=="general"
    assert models.settings("alpha",other)["model"]=="other-model"
    assert catalog.list("alpha")==before
    assert len(received)==1


def test_invalid_model_change_no_revision_advance(workspace):
    accounts,_,project,_,received=workspace
    service=ConversationComposer(accounts,"alpha",project)
    reviewed=service.model_preference(1)
    for model,streaming in (("bad\x00",False),("",False),(None,True),("valid",1)):
        with pytest.raises(HistoryError):
            service.change_preference(reviewed,model,streaming,confirmed=True)
    assert service.model_preference(1)==reviewed
    assert not received


def test_widget_model_switch_review_and_send(workspace,monkeypatch):
    tk=pytest.importorskip("tkinter")
    try:
        root=tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received=workspace
        view=ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog=view.composer
        assert "general (profile default)" in dialog.model_label.cget("text")
        dialog.text.insert("1.0","Draft 😀")
        dialog.model_id.set("new-model")
        dialog.model_declaration.set(True)
        dialog.send_button.invoke()
        assert "Apply or refresh" in dialog.status.get()
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
        dialog.model_apply.invoke()
        assert dialog.project_revision==1
        def change(*args,**kwargs):
            dialog.model_id.set("unreviewed")
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",change)
        dialog.model_apply.invoke()
        assert "changed" in dialog.status.get()
        assert ProjectModels(accounts).settings("alpha",project)["revision"]==1
        dialog.model_id.set("new-model")
        dialog.history_count.set("1")
        dialog.streaming.set(True)
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        dialog.model_apply.invoke()
        assert dialog.project_revision==2
        assert dialog.history_count.get()=="0" and not dialog.streaming.get()
        assert dialog.draft()=="Draft 😀"
        assert "new-model (project)" in dialog.model_label.cget("text")
        assert not received
        dialog.send_button.invoke()
        deadline=time.monotonic()+5
        while view.composer is not None and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert view.composer is None
        assert received[-1][2]["model"]=="new-model"
        assert chats.read_chat("alpha",project,chat)[1][-1]["provenance"]["requested_model"]=="new-model"
        view.compose_button.invoke()
        dialog=view.composer
        dialog.model_clear.invoke()
        assert dialog.project_revision==3
        assert "general (profile default)" in dialog.model_label.cget("text")
        dialog.cancel()
        root.update()
        assert view.session.snapshot["revision"]==3
        assert len(received)==1
    finally:
        root.destroy()


def test_widget_stale_model_change_refresh_preserves_draft(workspace,monkeypatch):
    tk=pytest.importorskip("tkinter")
    try:
        root=tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received=workspace
        view=ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog=view.composer
        dialog.text.insert("1.0","Keep draft")
        dialog.model_id.set("attempted")
        def race(*args,**kwargs):
            ProjectModels(accounts).set_model("alpha",project,1,"concurrent")
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",race)
        dialog.model_apply.invoke()
        assert "changed" in dialog.status.get().lower()
        assert dialog.draft()=="Keep draft"
        assert ProjectModels(accounts).settings("alpha",project)["model"]=="concurrent"
        dialog.refresh_button.invoke()
        assert dialog.model_id.get()=="concurrent" and dialog.project_revision==2
        assert dialog.draft()=="Keep draft"
        assert not received
    finally:
        root.destroy()


def test_reviewed_regeneration_exact_prompt_and_original_preserved(workspace):
    accounts,chats,project,chat,received=workspace
    chats.append_chat("alpha",project,1,chat,1,"Question 😀","Previous",
                      requested_model="general",model_alias="default")
    chats.append_chat("alpha",project,1,chat,2,"Later","Later answer",
                      requested_model="general",model_alias="default")
    ProjectModels(accounts).set_model("alpha",project,1,"project-model")
    old=chats.read_chat("alpha",project,chat)
    service=ConversationComposer(accounts,"alpha",project)
    plan=service.prepare_regeneration(chat,2,3,2)
    with pytest.raises(HistoryError):
        service.regenerate(plan)
    assert not received
    child=service.regenerate(plan,confirmed=True)
    assert received[0][2]=={"model":"project-model","stream":False,
                            "messages":[{"role":"user","content":"Question 😀"}]}
    assert chats.read_chat("alpha",project,chat)==old
    rev,turns=chats.read_chat("alpha",project,child)
    assert rev==2 and turns[0]==old[1][0] and turns[-1]["assistant"]=="Reply 😀"
    assert turns[-1]["provenance"]["regenerated_from"]["sequence"]==2
    assert not turns[-1]["provenance"]["history_requested"]


def test_regeneration_rejects_reviewed_prompt_or_model_drift(workspace):
    from dataclasses import replace
    accounts,chats,project,chat,received=workspace
    service=ConversationComposer(accounts,"alpha",project)
    plan=service.prepare_regeneration(chat,1,1,1)
    with pytest.raises(HistoryError):
        service.regenerate(replace(plan,prompt="changed"),confirmed=True)
    ProjectModels(accounts).set_model("alpha",project,1,"new-model")
    with pytest.raises(HistoryError):
        service.regenerate(plan,confirmed=True)
    assert not received and len(chats.list_chats("alpha",project))==1


def test_regeneration_stop_refuses_branch(workspace,monkeypatch):
    from goreecloud_ai.conversation_composer import RequestControl,RequestStopped
    from goreecloud_ai.gateway import ModelGateway
    accounts,chats,project,chat,received=workspace
    service=ConversationComposer(accounts,"alpha",project)
    plan=service.prepare_regeneration(chat,1,1,1)
    control=RequestControl()
    original=ModelGateway.chat
    def stop(gateway,model,prompt):
        answer=original(gateway,model,prompt)
        assert control.stop()
        return answer
    monkeypatch.setattr(ModelGateway,"chat",stop)
    with pytest.raises(RequestStopped):
        service.regenerate(plan,confirmed=True,control=control)
    assert len(received)==1 and len(chats.list_chats("alpha",project))==1


def test_widget_regeneration_review_cancel_and_save(workspace,monkeypatch):
    tk=pytest.importorskip("tkinter")
    try:
        root=tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received=workspace
        view=ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.turns.selection_set(view.turns.get_children()[0])
        assert view.regenerate_button.instate(["disabled"])
        view.review_button.invoke()
        root.update()
        assert view.regenerate_button.instate(["!disabled"])
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
        view.regenerate_button.invoke()
        assert not received
        def changed(*args,**kwargs):
            view.turns.selection_remove(*view.turns.selection())
            return True
        monkeypatch.setattr("tkinter.messagebox.askyesno",changed)
        view.regenerate_button.invoke()
        assert not received and "changed" in view.status.get()
        view.turns.selection_set(view.turns.get_children()[0])
        view.review_button.invoke()
        root.update()
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        view.regenerate_button.invoke()
        deadline=time.monotonic()+5
        while view.busy and time.monotonic()<deadline:
            root.update()
            time.sleep(.01)
        assert not view.busy
        child=view.chats.selection()[0]
        assert child!=chat
        assert chats.read_chat("alpha",project,child)[1][0]["assistant"]=="Reply 😀"
        assert chats.read_chat("alpha",project,chat)[1][0]["assistant"]=="Old answer"
        assert len(received)==1
    finally:
        root.destroy()


def test_durable_draft_scope_revisions_and_compare_and_swap(workspace):
    from goreecloud_ai.project_drafts import ProjectDrafts
    accounts,chats,project,chat,received = workspace
    store = ProjectDrafts(accounts)
    assert store.read("alpha",project,chat) is None
    with pytest.raises(HistoryError):
        store.save("alpha",project,chat,1,1,"draft",expected_token=None)
    one = store.save("alpha",project,chat,1,1,"Café\n😀",expected_token=None,confirmed=True)
    reopened = ProjectDrafts(AccountStore(accounts.root))
    assert reopened.read("alpha",project,chat) == one
    other = chats.create("alpha","Other")
    other_chat = chats.create_chat("alpha",other,0)
    assert reopened.read("alpha",other,other_chat) is None
    accounts.add(Account("beta","Beta","http://127.0.0.1:8080","general"))
    with pytest.raises(HistoryError):
        reopened.read("beta",project,chat)
    with pytest.raises(HistoryError):
        store.save("alpha",project,chat,1,1,"overwrite",expected_token=None,confirmed=True)
    two = store.save("alpha",project,chat,1,1,"updated",expected_token=one.token,confirmed=True)
    with pytest.raises(HistoryError):
        store.remove("alpha",project,chat,expected_token=one.token,confirmed=True)
    chats.rename("alpha",project,1,"Renamed")
    with pytest.raises(HistoryError):
        store.save("alpha",project,chat,1,1,"stale",expected_token=two.token,confirmed=True)
    assert store.read("alpha",project,chat) == two
    store.remove("alpha",project,chat,expected_token=two.token,confirmed=True)
    assert store.read("alpha",project,chat) is None
    assert chats.read_chat("alpha",project,chat)[0] == 1
    assert not received


@pytest.mark.parametrize("prompt",[" ", "x"*32769, "bad\x00text", "\ud800"])
def test_durable_draft_invalid_prompt(workspace,prompt):
    accounts,_,project,chat,received = workspace
    store = ConversationComposer(accounts,"alpha",project).drafts
    with pytest.raises(HistoryError):
        store.save("alpha",project,chat,1,1,prompt,expected_token=None,confirmed=True)
    assert store.read("alpha",project,chat) is None and not received


def test_widget_durable_draft_explicit_reopen(workspace,monkeypatch):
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
        dialog.text.insert("1.0","Draft 😀")
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:False)
        dialog.save_draft_button.invoke()
        assert dialog.service.drafts.read("alpha",project,chat) is None
        monkeypatch.setattr("tkinter.messagebox.askyesno",lambda *a,**kw:True)
        dialog.save_draft_button.invoke()
        dialog.cancel()
        assert view.composer is None
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog = view.composer
        assert dialog.draft() == ""
        dialog.history_count.set("1")
        dialog.streaming.set(True)
        dialog.restore_draft_button.invoke()
        assert dialog.draft() == "Draft 😀"
        assert dialog.history_count.get() == "0" and not dialog.streaming.get()
        dialog.remove_draft_button.invoke()
        assert dialog.draft() == "Draft 😀"
        assert dialog.service.drafts.read("alpha",project,chat) is None
        assert chats.read_chat("alpha",project,chat)[0] == 1 and not received
    finally:
        root.destroy()


def test_compare_regeneration_exact_pair_and_stale_revisions(workspace):
    accounts,chats,project,chat,received = workspace
    chats.append_chat("alpha",project,1,chat,1,"Question 😀","Original answer",
                      requested_model="general",model_alias="default")
    service = ConversationComposer(accounts,"alpha",project)
    child = service.regenerate(service.prepare_regeneration(chat,1,2,2),confirmed=True)
    session = ConversationSession(accounts,"alpha",project)
    result = session.compare_related(chat,session.related(chat)[0])
    assert result == {"sequence":2,"prompt":"Question 😀","original":"Original answer",
                      "alternative":"Reply 😀","original_id":chat,"alternative_id":child,
                      "original_revision":2,"alternative_revision":2,"project_revision":2}
    assert session.compare_related(child,session.related(child)[0]) == result
    assert len(received) == 1
    accounts.add(Account("beta","Beta","http://127.0.0.1:8080","general"))
    with pytest.raises(HistoryError):
        chats.compare_regeneration("beta",project,2,chat,2,child,2)
    other = chats.create("alpha","Other")
    with pytest.raises(HistoryError):
        chats.compare_regeneration("alpha",other,0,chat,2,child,2)
    chats.append_chat("alpha",project,2,child,2,"Later","Not included",
                      requested_model="general",model_alias="default")
    with pytest.raises(HistoryError,match="changed"):
        chats.compare_regeneration("alpha",project,2,chat,2,child,2)
    session.refresh()
    assert session.compare_related(chat,session.related(chat)[0])["alternative"] == "Reply 😀"
    chats.rename("alpha",project,2,"Changed")
    with pytest.raises(HistoryError,match="changed"):
        session.compare_related(chat,session.related(chat)[0])
    assert len(received) == 1


def test_compare_refuses_ordinary_branch_and_inconsistent_provenance(workspace):
    accounts,chats,project,chat,received = workspace
    child = chats.fork_chat("alpha",project,1,chat,1,0)
    chats.append_chat("alpha",project,2,child,0,"Old private text","Other answer",
                      requested_model="general",model_alias="default")
    with pytest.raises(HistoryError,match="regeneration pair"):
        chats.compare_regeneration("alpha",project,2,chat,1,child,1)
    service = ConversationComposer(accounts,"alpha",project)
    regenerated = service.regenerate(service.prepare_regeneration(chat,2,1,1),confirmed=True)
    with chats.history._db() as db:
        db.execute("UPDATE project_chat_turns SET prompt=? WHERE account=? AND project=? AND chat=? AND seq=1",
                   ("Different prompt","alpha",project,regenerated))
    with pytest.raises(HistoryError,match="regeneration pair"):
        chats.compare_regeneration("alpha",project,3,chat,1,regenerated,1)
    assert len(received) == 1


def test_widget_response_comparison_read_only(workspace):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received = workspace
        service = ConversationComposer(accounts,"alpha",project)
        child = service.regenerate(service.prepare_regeneration(chat,1,1,1),confirmed=True)
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(child)
        root.update()
        view.related_button.invoke()
        view.compare_button.invoke()
        dialog,prompt,original,alternative = view.comparison
        assert prompt.get("1.0","end-1c") == "Old private text"
        assert original.get("1.0","end-1c") == "Old answer"
        assert alternative.get("1.0","end-1c") == "Reply 😀"
        assert all(w.cget("state") == "disabled" for w in (prompt,original,alternative))
        dialog.children[next(k for k,w in dialog.children.items() if w.winfo_class()=="TButton")].invoke()
        assert view.comparison is None and not view.busy
        assert view.chats.selection() == (child,) and len(received) == 1
        assert len(chats.list_chats("alpha",project)) == 2
    finally:
        root.destroy()


def test_project_instructions_opt_in_and_exact_saved_prompt(workspace):
    from goreecloud_ai.projects import build_project_prompt
    accounts,chats,project,chat,received = workspace
    chats.set_instructions("alpha",project,1,"Use concise language.")
    service = ConversationComposer(accounts,"alpha",project)
    plain = service.prepare(chat,2,1,"Question")
    assert plain.request_prompt == plain.prompt == "Question"
    plan = service.prepare(chat,2,1,"Question",include_instructions=True)
    expected = build_project_prompt("Question",{"instructions":"Use concise language.","references":[]})
    assert plan.request_prompt == expected
    service.send(plan,confirmed=True)
    assert received[0][2]["messages"] == [{"role":"user","content":expected}]
    saved = chats.read_chat("alpha",project,chat)[1][-1]
    assert saved["user"] == "Question"
    assert saved["provenance"]["instructions_included"] is True


def test_project_instructions_missing_stale_and_over_budget(workspace):
    accounts,chats,project,chat,received = workspace
    service = ConversationComposer(accounts,"alpha",project)
    with pytest.raises(HistoryError):
        service.prepare(chat,1,1,"Question",include_instructions=True)
    chats.set_instructions("alpha",project,1,"Use concise language.")
    with pytest.raises(HistoryError,match="size limit"):
        service.prepare(chat,2,1,"x"*32760,include_instructions=True)
    plan = service.prepare(chat,2,1,"Question",include_instructions=True)
    chats.set_instructions("alpha",project,2,"Changed.")
    with pytest.raises(HistoryError,match="changed"):
        service.send(plan,confirmed=True)
    assert not received and chats.read_chat("alpha",project,chat)[0] == 1


def test_widget_project_instructions_review_and_reset(workspace,monkeypatch):
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received = workspace
        chats.set_instructions("alpha",project,1,"Use concise language.")
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog = view.composer
        assert not dialog.include_instructions.get()
        dialog.text.insert("1.0","Question")
        dialog.include_instructions.set(True)
        reviewed = []
        def deny(plan,question):
            reviewed.append(plan.request_prompt)
            return False
        monkeypatch.setattr(dialog,"_confirm_context",deny)
        dialog.send_button.invoke()
        assert "Use concise language." in reviewed[0] and not received
        dialog.refresh_target()
        assert not dialog.include_instructions.get() and dialog.draft()=="Question"
        dialog.include_instructions.set(True)
        def change(plan,question):
            dialog.include_instructions.set(False)
            return True
        monkeypatch.setattr(dialog,"_confirm_context",change)
        dialog.send_button.invoke()
        assert "changed" in dialog.status.get().lower() and not received
    finally:
        root.destroy()


@pytest.mark.parametrize("streaming",[False,True])
def test_selected_sources_exact_request_and_provenance(workspace,streaming):
    from goreecloud_ai.project_sources import ProjectSources
    from goreecloud_ai.projects import build_project_prompt
    accounts,chats,project,chat,received = workspace
    sources = ProjectSources(accounts)
    first = sources.add("alpha",project,1,title="Selected",provenance="Fixture",body="Selected source 😀")
    sources.add("alpha",project,2,title="Unselected",provenance="Fixture",body="Unselected private text")
    chats.set_instructions("alpha",project,3,"Be concise")
    service = ConversationComposer(accounts,"alpha",project)
    plain = service.prepare(chat,4,1,"Question")
    assert plain.request_prompt == "Question"
    plan = service.prepare(chat,4,1,"Question",source_ids=(first,),include_instructions=True,
                           history_count=1,streaming=streaming)
    reference = sources.read_source("alpha",project,first)
    reference.pop("revision")
    expected = build_project_prompt("Question",{"instructions":"Be concise",
        "references":[{"kind":"source","copy":reference}]})
    assert plan.request_prompt == expected
    service.send(plan,confirmed=True)
    assert received[0][2]["messages"] == [{"role":"user","content":"Old private text"},
        {"role":"assistant","content":"Old answer"},{"role":"user","content":expected}]
    assert received[0][2]["stream"] is streaming
    saved = chats.read_chat("alpha",project,chat)[1][-1]
    assert saved["user"] == "Question"
    assert saved["provenance"]["source_refs"] == [{"id":first,"sha256":reference["sha256"]}]
    assert saved["provenance"]["instructions_included"] is True
    assert "Unselected private text" not in expected


def test_source_selection_scope_digest_and_revision(workspace):
    from goreecloud_ai.project_sources import ProjectSources
    from dataclasses import replace
    accounts,chats,project,chat,received = workspace
    sources = ProjectSources(accounts)
    first = sources.add("alpha",project,1,title="First",provenance="Fixture",body="Original")
    other = chats.create("alpha","Other")
    foreign = sources.add("alpha",other,0,title="Foreign",provenance="Fixture",body="Outside")
    service = ConversationComposer(accounts,"alpha",project)
    assert [r["id"] for r in service.source_inventory(2)] == [first]
    for ids in ((foreign,),(first,first),(first,)*5):
        with pytest.raises(HistoryError):
            service.prepare(chat,2,1,"Question",source_ids=ids)
    plan = service.prepare(chat,2,1,"Question",source_ids=(first,))
    with pytest.raises(HistoryError):
        service.send(replace(plan,source_refs=((first,"0"*64),)),confirmed=True)
    with chats.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body=? WHERE account=? AND project=? AND id=?",
                   ("Altered","alpha",project,first))
    with pytest.raises(HistoryError,match="digest"):
        service.send(plan,confirmed=True)
    assert not received
    with chats.history._db() as db:
        db.execute("UPDATE ai_project_sources SET body=? WHERE account=? AND project=? AND id=?",
                   ("Original","alpha",project,first))
    sources.remove("alpha",project,2,first)
    with pytest.raises(HistoryError,match="changed"):
        service.send(plan,confirmed=True)
    assert not received


def test_widget_source_picker_and_review_cancel(workspace,monkeypatch):
    from goreecloud_ai.project_sources import ProjectSources
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received = workspace
        first = ProjectSources(accounts).add("alpha",project,1,title="Selected",provenance="Fixture",body="Saved text")
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog = view.composer
        assert dialog.source_ids == ()
        def choose():
            picker = next(w for w in dialog.root.winfo_children() if isinstance(w,tk.Toplevel))
            children = [c for w in picker.winfo_children() for c in w.winfo_children()]
            next(w for w in children if isinstance(w,tk.Listbox)).selection_set(0)
            next(w for w in children if w.winfo_class()=="TButton" and w.cget("text")=="Use selected sources").invoke()
        dialog.root.after(20,choose)
        dialog.source_button.invoke()
        assert dialog.source_ids == (first,)
        dialog.text.insert("1.0","Question")
        def deny(plan,question):
            assert "Saved text" in plan.request_prompt
            return False
        monkeypatch.setattr(dialog,"_confirm_context",deny)
        dialog.send_button.invoke()
        assert not received
        dialog.refresh_target()
        assert dialog.source_ids == () and dialog.draft()=="Question"
    finally:
        root.destroy()


@pytest.mark.parametrize("streaming",[False,True])
def test_selected_items_mixed_context_and_provenance(workspace,streaming):
    from goreecloud_ai.prompts import PromptLibrary
    from goreecloud_ai.history import HistoryStore
    from goreecloud_ai.project_sources import ProjectSources
    from goreecloud_ai.projects import build_project_prompt
    accounts,chats,project,chat,received = workspace
    library = PromptLibrary(accounts)
    prompt = library.add("alpha","Selected prompt","Reference 😀")
    first = chats.copy_prompt("alpha",project,1,prompt,0)
    history = HistoryStore(accounts)
    conversation = history.create("alpha")
    history.append("alpha",conversation,0,"Selected question","Selected answer")
    history.append("alpha",conversation,1,"Excluded question","Excluded answer")
    second = chats.copy_chat("alpha",project,2,conversation,2,[1],"Reviewed chat")
    sources = ProjectSources(accounts)
    source = sources.add("alpha",project,3,title="Source",provenance="Fixture",body="Saved source")
    chats.set_instructions("alpha",project,4,"Be concise")
    library.edit("alpha",prompt,0,"Changed prompt","Changed body")
    service = ConversationComposer(accounts,"alpha",project)
    assert service.prepare(chat,5,1,"Question").request_prompt == "Question"
    plan = service.prepare(chat,5,1,"Question",item_ids=(first,second),source_ids=(source,),
                           include_instructions=True,history_count=1,streaming=streaming)
    expected = build_project_prompt("Question",chats.select_context("alpha",project,5,
                items=(first,second),sources=(source,),include_instructions=True))
    assert plan.request_prompt == expected
    assert "Reference 😀" in expected and "Selected answer" in expected
    assert "Changed body" not in expected and "Excluded answer" not in expected
    service.send(plan,confirmed=True)
    assert received[0][2]["messages"] == [{"role":"user","content":"Old private text"},
        {"role":"assistant","content":"Old answer"},{"role":"user","content":expected}]
    saved = chats.read_chat("alpha",project,chat)[1][-1]
    assert saved["user"] == "Question"
    assert saved["provenance"]["item_ids"] == [first,second]
    assert saved["provenance"]["source_refs"][0]["id"] == source
    assert received[0][2]["stream"] is streaming


def test_item_selection_scope_budget_and_staleness(workspace):
    from goreecloud_ai.prompts import PromptLibrary
    from goreecloud_ai.project_sources import ProjectSources
    accounts,chats,project,chat,received = workspace
    prompt = PromptLibrary(accounts).add("alpha","Fixture","Reference")
    item = chats.copy_prompt("alpha",project,1,prompt,0)
    other = chats.create("alpha","Other")
    foreign = chats.copy_prompt("alpha",other,0,prompt,0)
    source = ProjectSources(accounts).add("alpha",project,2,title="Source",provenance="Fixture",body="Body")
    service = ConversationComposer(accounts,"alpha",project)
    assert [r["id"] for r in service.item_inventory(3)] == [item]
    for ids,source_ids in (((foreign,),()),((item,item),()),((item,)*4,(source,))):
        with pytest.raises(HistoryError):
            service.prepare(chat,3,1,"Question",item_ids=ids,source_ids=source_ids)
    with pytest.raises(HistoryError):
        service.prepare(chat,3,1,"x"*32760,item_ids=(item,))
    plan = service.prepare(chat,3,1,"Question",item_ids=(item,))
    chats.remove_item("alpha",project,3,item)
    with pytest.raises(HistoryError,match="changed"):
        service.send(plan,confirmed=True)
    assert not received and chats.read_chat("alpha",project,chat)[0] == 1


def test_widget_item_picker_cancel_and_reset(workspace,monkeypatch):
    from goreecloud_ai.prompts import PromptLibrary
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received = workspace
        prompt = PromptLibrary(accounts).add("alpha","Selected prompt","Saved reference")
        first = chats.copy_prompt("alpha",project,1,prompt,0)
        view = ConversationBrowser(root,ConversationSession(accounts,"alpha",project))
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog = view.composer
        assert dialog.item_ids == ()
        def choose():
            picker = next(w for w in dialog.root.winfo_children() if isinstance(w,tk.Toplevel))
            children = [c for w in picker.winfo_children() for c in w.winfo_children()]
            next(w for w in children if isinstance(w,tk.Listbox)).selection_set(0)
            next(w for w in children if w.winfo_class()=="TButton" and w.cget("text")=="Use selected items").invoke()
        dialog.root.after(20,choose)
        dialog.item_button.invoke()
        assert dialog.item_ids == (first,)
        dialog.text.insert("1.0","Question")
        def deny(plan,question):
            assert "Saved reference" in plan.request_prompt
            return False
        monkeypatch.setattr(dialog,"_confirm_context",deny)
        dialog.send_button.invoke()
        assert not received
        dialog.refresh_target()
        assert dialog.item_ids == () and dialog.draft()=="Question"
    finally:
        root.destroy()


def test_themed_composer_and_nested_review(workspace):
    from goreecloud_ai.project_theme import PALETTES
    tk = pytest.importorskip("tkinter")
    try:
        root = tk.Tk()
    except tk.TclError:
        pytest.skip("No graphical display")
    try:
        root.withdraw()
        accounts,chats,project,chat,received = workspace
        session = ConversationSession(accounts,"alpha",project)
        session.change_theme(session.project_theme(),"dark",confirmed=True)
        session.refresh()
        view = ConversationBrowser(root,session)
        view.chats.selection_set(chat)
        root.update()
        view.compose_button.invoke()
        dialog = view.composer
        assert dialog.root.gc_project_theme=="dark"
        assert dialog.text.cget("background")==PALETTES["dark"][1]
        assert dialog.preview.cget("foreground")==PALETTES["dark"][2]
        observations = []
        def cancel_picker():
            picker = next(w for w in dialog.root.winfo_children() if isinstance(w,tk.Toplevel))
            try:
                listing = next(c for w in picker.winfo_children() for c in w.winfo_children() if isinstance(c,tk.Listbox))
                observations.append((picker.gc_project_theme,listing.cget("background")))
            finally:
                picker.destroy()
        dialog.root.after(20,cancel_picker)
        dialog.source_button.invoke()
        assert observations==[("dark",PALETTES["dark"][1])]
        plan = dialog.service.prepare(chat,2,1,"Question")
        def cancel_review():
            review = next(w for w in dialog.root.winfo_children() if isinstance(w,tk.Toplevel))
            try:
                observations.append((review.gc_project_theme,review.cget("background")))
            finally:
                review.destroy()
        dialog.root.after(20,cancel_review)
        assert dialog._confirm_context(plan,"Review")==False
        assert observations[-1]==("dark",PALETTES["dark"][0])
        assert not received
    finally:
        root.destroy()
