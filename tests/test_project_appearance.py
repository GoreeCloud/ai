import json
from unittest.mock import patch

import pytest

from goreecloud_ai.accounts import Account, AccountStore
from goreecloud_ai.account_cli import main
from goreecloud_ai.history import HistoryError
from goreecloud_ai.projects import ProjectStore


@pytest.fixture
def profiles(tmp_path):
    store = AccountStore(tmp_path / "profiles")
    for name in ("personal", "engineering"):
        store.add(Account(name,name,"http://127.0.0.1:8080","fixture"))
    return store


def test_appearance_independent_and_persistent(profiles):
    p = ProjectStore(profiles)
    first = p.create("personal","First")
    second = p.create("personal","Second")
    default = {"revision":0,"description":"","glyph":"folder","color":"#64748B"}
    assert p.appearance("personal",first) == default
    p.set_appearance("personal",first,0,description="Research",glyph="book",color="#12abef")
    assert ProjectStore(profiles).appearance("personal",first) == {"revision":1,"description":"Research","glyph":"book","color":"#12ABEF"}
    assert p.appearance("personal",second) == default
    assert p.read("personal",first)["revision"] == 1
    assert p.instructions("personal",first)["instructions"] == ""


def test_cross_profile_and_stale_write(profiles):
    p = ProjectStore(profiles)
    project = p.create("personal","First")
    p.set_instructions("personal",project,0,"Reviewed")
    for account,rev in (("engineering",1),("personal",0)):
        with pytest.raises(HistoryError):
            p.set_appearance(account,project,rev,description="",glyph="star",color="#FFFFFF")
    with pytest.raises(HistoryError):
        p.appearance("engineering",project)
    assert p.appearance("personal",project)["revision"] == 1
    assert p.instructions("personal",project)["instructions"] == "Reviewed"


@pytest.mark.parametrize("description,glyph,color", [
    ("x"*1025,"folder","#123456"), (" leading","folder","#123456"),
    ("x\n","folder","#123456"), ("\ud800","folder","#123456"),
    ("","<svg>","#123456"), ("","folder","red"), ("","folder","#12345"),
    ("","folder","#123456\n"), (None,"folder","#123456"),
    ("",[], "#123456"), ("","folder",None),
])
def test_invalid_input_does_not_advance(profiles,description,glyph,color):
    p = ProjectStore(profiles)
    project = p.create("personal","First")
    with pytest.raises(HistoryError):
        p.set_appearance("personal",project,0,description=description,glyph=glyph,color=color)
    assert p.appearance("personal",project) == {"revision":0,"description":"","glyph":"folder","color":"#64748B"}


def test_cli_set_show_reset_no_transport(profiles,capsys):
    p = ProjectStore(profiles)
    project = p.create("personal","First")
    base = ["--state-dir",str(profiles.root)]
    scope = ["--id","personal","--project",project]
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as conn:
        assert main(base+["project-appearance-set"]+scope+["--revision","0","--glyph","code","--color","#123abc","--description","Build"]) == 0
        assert main(base+["project-appearance-show"]+scope) == 0
        assert json.loads(capsys.readouterr().out) == {"revision":1,"description":"Build","glyph":"code","color":"#123ABC"}
        assert main(base+["project-appearance-reset"]+scope+["--revision","1"]) == 0
        assert main(base+["project-appearance-show"]+scope) == 0
        assert json.loads(capsys.readouterr().out) == {"revision":2,"description":"","glyph":"folder","color":"#64748B"}
        conn.assert_not_called()
