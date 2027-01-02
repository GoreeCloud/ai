import hashlib
import io
import os
from pathlib import Path
import sqlite3
import threading

import pytest

pytest.importorskip("cryptography")

from goreecloud_ai import account_data as module
from goreecloud_ai.account_data import (DAY, FILE, AccountData, Conflict, DataError, Missing, NoRoom, NotValid, StartAgain,
                                        make_data_key, read_data_key)
from goreecloud_ai.server import main

KEY = bytes(range(32))
SECRET = "what I asked about tomorrow"
HERE = "https://identity.example"


@pytest.fixture
def data(tmp_path):
    return AccountData(tmp_path / "state", KEY)


@pytest.fixture
def me(data):
    return data.person(HERE, "one")


@pytest.fixture
def other(data):
    return data.person(HERE, "two")


def change(name="a", base=0, value=SECRET, kind="chat", mark=None, **more):
    return {"kind": kind, "id": name, "base": base, "change": mark or f"c-{name}-{base}", "value": value} | more


def gone(name, base, kind="chat"):
    return {"kind": kind, "id": name, "base": base, "change": f"d-{name}-{base}", "deleted": True}


def put(data, person, content):
    digest = hashlib.sha256(content).hexdigest()
    data.put_file(person, digest, len(content), io.BytesIO(content).read)
    return digest


def get(data, person, digest):
    length, pieces = data.get_file(person, digest)
    content = b"".join(pieces())
    assert len(content) == length
    return content


def everything(folder):
    return b"".join(path.read_bytes() for path in sorted(Path(folder).rglob("*")) if path.is_file())


# People

def test_a_person_is_known_by_issuer_and_subject_only(data, me, tmp_path):
    assert data.person(HERE, "one").id == me.id
    assert len({me.id, data.person(HERE, "two").id, data.person("https://other.example", "one").id}) == 3
    assert AccountData(tmp_path / "state", KEY).person(HERE, "one") == me


@pytest.mark.parametrize("who", [("", "one"), (HERE, ""), (HERE, None), (HERE, "a\nb"), (HERE, "x" * 256), (None, "one")])
def test_a_sign_in_without_a_person_is_refused(data, who):
    with pytest.raises(NotValid):
        data.person(*who)
    assert data.people() == []


def test_nobody_reaches_the_data_of_somebody_else(data, me, other):
    digest = put(data, me, b"my photo")
    data.save(me, [change(files=[digest])])
    assert data.changes(other)["records"] == []
    assert data.missing(other, [digest]) == [digest]
    with pytest.raises(Missing):
        data.get_file(other, digest)
    with pytest.raises(Missing):  # Not even as a file of a chat of their own.
        data.save(other, [change(files=[digest])])
    # The same names in another account are other things.
    data.save(other, [change(value="theirs")])
    data.save(other, [gone("a", 1)])
    assert data.changes(me)["records"][0]["value"] == SECRET
    assert get(data, me, digest) == b"my photo"


def test_the_same_file_of_two_people_is_kept_twice_and_does_not_look_the_same(data, me, other, tmp_path):
    digest = put(data, me, b"a well-known file")
    put(data, other, b"a well-known file")
    kept = [path for path in (tmp_path / "state" / "files").rglob("*") if path.is_file()]
    assert len({path.name for path in kept}) == 2 and digest not in {path.name for path in kept}
    data.remove(other.id)
    assert get(data, me, digest) == b"a well-known file"


def test_a_removed_account_is_gone_and_an_open_app_notices(data, me, other, tmp_path):
    put(data, me, b"photo")
    data.save(me, [change()])
    data.save(other, [change(value="stays")])
    data.remove(me.id)
    assert not (tmp_path / "state" / "files" / me.id).exists()
    for action in (lambda: data.changes(me), lambda: data.save(me, [change("b")]), lambda: data.about(me),
                   lambda: put(data, me, b"x"), lambda: data.remove(me.id)):
        with pytest.raises(Missing):
            action()
    assert data.changes(other)["records"][0]["value"] == "stays"
    with sqlite3.connect(tmp_path / "state" / FILE) as db:
        for table in ("records", "files", "links"):
            assert db.execute(f"SELECT COUNT(*) FROM {table} WHERE person=?", (me.id,)).fetchone() == (0,)
    # Signing in again starts empty, with a new key.
    again = data.person(HERE, "one")
    assert again.id != me.id and again.key != me.key and data.changes(again)["records"] == []


def test_the_number_of_accounts_is_limited(data, me, monkeypatch):
    monkeypatch.setattr(module, "MAX_PEOPLE", 1)
    with pytest.raises(NoRoom):
        data.person(HERE, "two")
    assert data.person(HERE, "one") == me


# Records

def test_changes_arrive_in_order_and_only_once(data, me):
    data.save(me, [change("a", value={"title": "Größe 📦", "at": 1.5}), change("b", kind="project", value=None)])
    first = data.changes(me)
    assert [(one["kind"], one["id"], one["revision"], one["value"]) for one in first["records"]] == [
        ("chat", "a", 1, {"title": "Größe 📦", "at": 1.5}), ("project", "b", 1, None)]
    assert not first["more"]
    data.save(me, [change("a", 1, "newer")])
    data.save(me, [gone("b", 1, "project")])
    news = data.changes(me, first["next"], first["epoch"])
    assert news["records"] == [{"kind": "chat", "id": "a", "revision": 2, "value": "newer"},
                               {"kind": "project", "id": "b", "revision": 2, "deleted": True}]
    assert data.changes(me, news["next"], news["epoch"])["records"] == []


def test_a_device_cannot_overwrite_what_it_has_not_seen(data, me):
    data.save(me, [change("a"), change("b")])
    data.save(me, [change("a", 1, "from the tablet", mark="tablet")])
    with pytest.raises(Conflict) as problem:
        data.save(me, [change("b", 1, "would be fine"), change("a", 1, "from the phone", mark="phone")])
    assert problem.value.records == [{"kind": "chat", "id": "a", "revision": 2}]
    # All or nothing: the good half was not saved either.
    assert {one["id"]: one["value"] for one in data.changes(me)["records"]} == {"a": "from the tablet", "b": SECRET}
    with pytest.raises(Conflict):
        data.save(me, [gone("a", 1)])
    with pytest.raises(Conflict):
        data.save(me, [change("never-seen", 3)])


def test_sending_again_after_a_lost_answer_changes_nothing(data, me):
    first = data.save(me, [change("a"), change("b")])
    newest = data.about(me)["newest"]
    assert data.save(me, [change("a"), change("b")]) == first and data.about(me)["newest"] == newest
    data.save(me, [change("a", 1, "newer")])
    with pytest.raises(Conflict):  # Too late: the first one was replaced since.
        data.save(me, [change("a")])


def test_two_devices_at_the_same_moment(data, me):
    data.save(me, [change("a")])
    results, start = [], threading.Barrier(6)

    def device(number):
        start.wait()
        try:
            data.save(me, [change("a", 1, number, mark=f"device-{number}"), change(f"own-{number}", kind="message")])
            results.append(number)
        except Conflict:
            pass

    threads = [threading.Thread(target=device, args=(number,)) for number in range(6)]
    [one.start() for one in threads]
    [one.join() for one in threads]
    assert len(results) == 1
    found = {one["id"]: one for one in data.changes(me)["records"]}
    assert found["a"]["value"] == results[0] and found["a"]["revision"] == 2 and set(found) == {"a", f"own-{results[0]}"}


def test_long_lists_come_in_pages(data, me, monkeypatch):
    monkeypatch.setattr(module, "PAGE_RECORDS", 3)
    for start in range(0, 8, 4):
        data.save(me, [change(f"m{number}", kind="message") for number in range(start, start + 4)])
    seen, page = [], {"next": 0, "epoch": None, "more": True}
    while page["more"]:
        page = data.changes(me, page["next"], page["epoch"])
        seen.append([one["id"] for one in page["records"]])
    assert seen == [["m0", "m1", "m2"], ["m3", "m4", "m5"], ["m6", "m7"]]
    monkeypatch.setattr(module, "PAGE_BYTES", 1)  # Something large still arrives, one at a time.
    assert [one["id"] for one in data.changes(me)["records"]] == ["m0"]


def test_a_key_is_never_told_again(data, me, other, tmp_path):
    data.save(me, [change("openrouter", kind="secret", value="sk-made-up")])
    assert data.changes(me)["records"] == [{"kind": "secret", "id": "openrouter", "revision": 1, "set": True}]
    assert data.secret(me, "openrouter") == "sk-made-up"
    with pytest.raises(Missing):
        data.secret(other, "openrouter")
    data.save(me, [gone("openrouter", 1, "secret")])
    with pytest.raises(Missing):
        data.secret(me, "openrouter")
    assert b"sk-made-up" not in everything(tmp_path)


@pytest.mark.parametrize("bad", [
    None, {}, change(kind="other"), change(kind=["chat"]), change(name=""), change(name="../x"), change(name="a" * 65), change(name="a\n"),
    change(base=-1), change(base=True), change(base="0"), change(mark="ä"), change(extra=1), change(value=float("nan")),
    change(deleted=True), {**gone("a", 1), "deleted": False}, {**gone("a", 1), "files": ["0" * 64]}, change(value="\ud800"),
    change(files="0" * 64), change(files=["0" * 63]), change(files=["0" * 64] * 2), change(files=[f"{n:064x}" for n in range(65)]),
    {key: value for key, value in change().items() if key != "value"}])
def test_a_change_that_is_not_possible_is_refused(data, me, bad):
    with pytest.raises(NotValid):
        data.save(me, [change("good"), bad])
    assert data.about(me)["newest"] == 0


def test_the_size_and_number_of_changes_are_limited(data, me, monkeypatch):
    monkeypatch.setattr(module, "MAX_VALUE", 100)
    data.save(me, [change(value="x" * 98)])
    with pytest.raises(NotValid):
        data.save(me, [change("b", value="x" * 99)])
    for many in ([], [change(f"n{n}") for n in range(201)], [change("b"), change("b", mark="z")]):
        with pytest.raises(NotValid):
            data.save(me, many)
    monkeypatch.setattr(module, "MAX_RECORDS", 2)
    data.save(me, [change("b", value=1)])
    with pytest.raises(NoRoom):
        data.save(me, [change("c", value=1)])
    data.save(me, [change("b", 1, 2)])


# Files

@pytest.mark.parametrize("size", [0, 1, 99, 100, 101, 200, 250])
def test_a_file_comes_back_exactly(data, me, monkeypatch, size):
    monkeypatch.setattr(module, "PIECE", 100)
    content = os.urandom(size)
    assert get(data, me, put(data, me, content)) == content


def test_a_file_that_is_cut_short_or_wrong_never_counts(data, me, tmp_path):
    digest = hashlib.sha256(b"whole file").hexdigest()
    for length, content in ((10, b"whole"), (10, b"other file"), (4, b"whole file")):
        with pytest.raises(NotValid):
            data.put_file(me, digest, length, io.BytesIO(content).read)

    def broken(size):
        raise TimeoutError

    with pytest.raises(DataError):
        data.put_file(me, digest, 10, broken)
    assert data.missing(me, [digest]) == [digest] and data.about(me)["used"] == 0
    assert [path for path in (tmp_path / "state" / "files").rglob("*") if path.is_file()] == []


def test_an_account_can_be_full(tmp_path):
    data = AccountData(tmp_path / "state", KEY, room=1000)
    me, other = data.person(HERE, "one"), data.person(HERE, "two")
    put(data, me, b"x" * 900)
    with pytest.raises(NoRoom):
        put(data, me, b"y" * 101)
    with pytest.raises(NoRoom):
        data.save(me, [change(value="z" * 200)])
    assert data.about(me)["used"] == 900
    put(data, me, b"x" * 900)  # The same file again takes no more room.
    assert data.about(me)["used"] == 900
    put(data, other, b"y" * 101)
    data.save(me, [change(value="z")])
    used = data.about(me)["used"]
    data.save(me, [gone("a", 1)])
    assert used > 900 == data.about(me)["used"]


def test_files_that_nothing_uses_are_removed_after_a_day(tmp_path):
    clock = [1_000_000]
    data = AccountData(tmp_path / "state", KEY, now=lambda: clock[0])
    me = data.person(HERE, "one")
    used, old = put(data, me, b"in a chat"), put(data, me, b"never used")
    data.save(me, [change(files=[used])])
    clock[0] += DAY - 1
    assert data.tidy() == 0
    clock[0] += 2
    new = put(data, me, b"just arrived")
    assert data.tidy() == 1
    assert data.missing(me, [used, old, new]) == [old]
    data.save(me, [gone("a", 1)])
    assert data.tidy() == 1 and data.missing(me, [used]) == [used]
    assert data.about(me)["used"] == len(b"just arrived")


# Locked on the disk

def test_nothing_can_be_read_on_the_disk(data, me, tmp_path):
    digest = put(data, me, b"PHOTO" * 50)
    data.save(me, [change(value={"text": SECRET}, files=[digest])])
    disk = everything(tmp_path)
    assert SECRET.encode() not in disk and b"PHOTO" not in disk and me.key not in disk and KEY not in disk and digest.encode() not in disk
    for path in (tmp_path / "state").rglob("*"):
        assert path.stat().st_mode & 0o077 == 0 or path.name.endswith(("-wal", "-shm")), path


def test_another_data_key_is_noticed_at_once(data, me, tmp_path):
    with pytest.raises(DataError, match="not the data key"):
        AccountData(tmp_path / "state", bytes(32))


@pytest.mark.parametrize("trick", [
    "UPDATE records SET value=(SELECT value FROM records WHERE id='b') WHERE id='a'",
    "UPDATE records SET kind='prompt' WHERE id='a'",
    "UPDATE records SET revision=7 WHERE id='a'",
    "UPDATE records SET value=x'00' WHERE id='a'",
    "UPDATE people SET key=(SELECT key FROM people WHERE subject='two') WHERE subject='one'"])
def test_a_value_opens_only_in_its_own_place(data, me, other, tmp_path, trick):
    data.save(me, [change("a"), change("b", value="other")])
    data.save(other, [change("a", value="theirs")])
    with sqlite3.connect(tmp_path / "state" / FILE) as db:
        db.execute(trick)
    with pytest.raises(DataError, match="damaged"):
        data.changes(data.person(HERE, "one"))
    with pytest.raises(DataError):
        data.check()


@pytest.mark.parametrize("damage", ["flip", "cut", "longer", "swap", "gone"])
def test_a_damaged_file_is_never_passed_on_as_whole(data, me, tmp_path, monkeypatch, damage):
    monkeypatch.setattr(module, "PIECE", 100)
    digest, second = put(data, me, b"a" * 200), put(data, me, b"b" * 200)
    first, other = (tmp_path / "state" / "files" / me.id / data._file_name(me, one) for one in (digest, second))
    content = bytearray(first.read_bytes())
    if damage == "flip":
        content[150] ^= 1
    first.write_bytes({"cut": content[:132], "longer": content + b"x", "swap": other.read_bytes()}.get(damage, content))
    if damage == "gone":
        first.unlink()
    with pytest.raises(DataError, match="damaged or gone"):
        get(data, me, digest)
    with pytest.raises(DataError):
        data.check()
    assert get(data, me, second) == b"b" * 200


def test_a_folder_or_key_that_others_can_open_is_refused(tmp_path):
    (tmp_path / "open").mkdir()
    (tmp_path / "open").chmod(0o755)  # Whatever the computer usually does.
    with pytest.raises(DataError):
        AccountData(tmp_path / "open", KEY)
    with pytest.raises(DataError):
        AccountData(Path("here"), KEY)
    key = tmp_path / "key"
    make_data_key(key)
    assert len(read_data_key(key)) == 32 and key.stat().st_mode & 0o777 == 0o600
    before = key.read_bytes()
    with pytest.raises(DataError, match="never replaced"):
        make_data_key(key)
    assert key.read_bytes() == before
    key.chmod(0o640)
    with pytest.raises(DataError):
        read_data_key(key)
    (tmp_path / "link").symlink_to(key)
    with pytest.raises(DataError):
        read_data_key(tmp_path / "link")
    (tmp_path / "short").write_text("00")
    (tmp_path / "short").chmod(0o600)
    with pytest.raises(DataError):
        read_data_key(tmp_path / "short")


# Backup

def test_a_copy_brings_everything_back_and_apps_notice(data, me, other, tmp_path):
    digest = put(data, me, b"photo" * 1000)
    data.save(me, [change(files=[digest]), change("openrouter", kind="secret", value="sk-made-up")])
    data.save(other, [change(value="theirs")])
    data.copy_to(tmp_path / "copy")
    before = data.changes(me)
    data.save(me, [change("a", 1, "after the backup"), change("late")])
    lost = data.changes(me)

    back = AccountData(tmp_path / "copy", KEY)
    again = back.person(HERE, "one")
    assert again == me and back.check() == (3, 1)
    assert back.changes(again)["records"] == before["records"]
    assert get(back, again, digest) == b"photo" * 1000 and back.secret(again, "openrouter") == "sk-made-up"
    assert back.changes(back.person(HERE, "two"))["records"][0]["value"] == "theirs"
    # An app that had seen more has to compare everything, also when the numbers have caught up.
    with pytest.raises(StartAgain):
        back.changes(again, lost["next"], lost["epoch"])
    back.save(again, [change(f"n{number}") for number in range(5)])
    with pytest.raises(StartAgain):
        back.changes(again, lost["next"], lost["epoch"])
    with pytest.raises(DataError):
        data.copy_to(tmp_path / "copy")
    with pytest.raises(DataError):
        AccountData(tmp_path / "copy", bytes(32))


def test_a_copy_is_complete_while_people_go_on_writing(data, me, tmp_path):
    stop, failed = threading.Event(), []

    def write():
        number = 0
        try:
            while not stop.is_set():
                digest = put(data, me, f"file {number}".encode())
                data.save(me, [change(f"c{number}", files=[digest]), change(f"m{number}", kind="message")])
                number += 1
        except Exception as problem:
            failed.append(problem)

    writer = threading.Thread(target=write)
    writer.start()
    try:
        for number in range(4):
            data.copy_to(tmp_path / f"copy{number}")
            records, files = AccountData(tmp_path / f"copy{number}", KEY).check()
            assert records % 2 == 0 and files >= records // 2
    finally:
        stop.set()
        writer.join()
    assert not failed


def test_nothing_is_tidied_while_a_copy_runs(data, me, tmp_path):
    with data._keeping_files(alone=False):
        assert data.tidy() == 0
        with pytest.raises(DataError, match="copy is being made"):
            data.remove(me.id)
    data.remove(me.id)


def test_a_copy_holds_the_files_while_it_runs(data, me, tmp_path, monkeypatch):
    put(data, me, b"photo")
    copy, seen = module.shutil.copyfile, []

    def slow(*args, **more):
        with pytest.raises(DataError, match="copy is being made"):
            data.remove(me.id)
        seen.append(True)
        return copy(*args, **more)

    monkeypatch.setattr(module.shutil, "copyfile", slow)
    data.copy_to(tmp_path / "copy")
    assert seen and AccountData(tmp_path / "copy", KEY).check() == (0, 1)


def test_the_commands(tmp_path, capsys):
    key, state = tmp_path / "key", tmp_path / "state"
    folder = ["--state-dir", str(state)]
    assert main([*folder, "make-data-key", str(key)]) == 0
    assert main([*folder, "make-data-key", str(key)]) == 1
    data = AccountData(state, read_data_key(key))
    me = data.person(HERE, "one")
    data.save(me, [change()])
    capsys.readouterr()
    assert main([*folder, "accounts", "--data-key", str(key)]) == 0
    shown = capsys.readouterr().out
    assert me.id in shown and "one" in shown and SECRET not in shown
    assert main([*folder, "check-accounts", "--data-key", str(key)]) == 0
    assert "1 things and 0 files" in capsys.readouterr().out
    assert main([*folder, "copy-accounts", "--data-key", str(key), str(tmp_path / "copy")]) == 0
    assert main(["--state-dir", str(tmp_path / "copy"), "check-accounts", "--data-key", str(key)]) == 0
    with pytest.raises(SystemExit):
        main([*folder, "remove-account", "--data-key", str(key), me.id])
    assert main([*folder, "remove-account", "--data-key", str(key), "--yes", me.id]) == 0
    assert data.people() == []
    assert main([*folder, "accounts", "--data-key", str(tmp_path / "none")]) == 1


def test_it_names_the_kinds_it_keeps_and_takes_what_projects_remember(data, me):
    assert "memory" in data.about(me)["kinds"] and set(data.about(me)["kinds"]) == module.KINDS
    note = {**change("0" * 32), "kind": "memory", "value": {"words": "Uses metric", "at": 5}}
    assert data.save(me, [note])[0]["revision"] == 1
    assert data.about(me)["counts"] == {"memory": 1}
    assert data.changes(me)["records"][0]["value"] == {"words": "Uses metric", "at": 5}
