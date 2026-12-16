import pytest

from goreecloud_ai.document_navigation import find_spans, python_spans
from goreecloud_ai.history import HistoryError


def test_literal_find_unicode_case_and_bounds():
    body = "😀 a.b A.B aXb"
    spans,truncated = find_spans(body,"a.b")
    assert [body[a:b] for a,b in spans] == ["a.b","A.B"]
    assert not truncated
    assert find_spans(body,"a.b",match_case=True)[0] == [(2,5)]
    assert find_spans("a"*300,"a")[1]
    assert len(find_spans("a"*300,"a")[0]) == 256
    for body,query in [("a"*16385,"a"),("ok",""),("ok","é"*129)]:
        with pytest.raises(HistoryError):
            find_spans(body,query)


def test_python_annotations_exact_and_incomplete():
    body = 'if True:\r\n    x = "😀" # comment\r\n    n = 12\r\n    unfinished = ('
    tokens = [(kind,body[start:end]) for kind,start,end in python_spans(body)]
    assert ("keyword","if") in tokens
    assert ("keyword","True") in tokens
    assert ("string",'"😀"') in tokens
    assert ("comment","# comment") in tokens
    assert ("number","12") in tokens
    assert python_spans("x"*16385) == []
