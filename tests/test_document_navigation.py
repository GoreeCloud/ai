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


def test_json_highlighting_literal_strings_and_bounds():
    from goreecloud_ai.document_navigation import json_spans
    body = '{"emoji":"😀 true 123","x":-12.5e+2,"yes":true,"nil":null,"unfinished":"draft'
    spans = json_spans(body)
    assert [(kind,body[a:b]) for kind,a,b in spans] == [
        ("string",'"emoji"'),("string",'"😀 true 123"'),("string",'"x"'),
        ("number","-12.5e+2"),("string",'"yes"'),("keyword","true"),
        ("string",'"nil"'),("keyword","null"),("string",'"unfinished"'),
        ("string",'"draft')]
    assert json_spans("x"*16385)==[]


def test_markup_highlighting_is_lexical_and_inert():
    from goreecloud_ai.document_navigation import markup_spans,syntax_spans
    body = '<x a="😀 > literal"><!-- <fake> --><![CDATA[<hidden>]]></x>'
    assert [(kind,body[a:b]) for kind,a,b in markup_spans(body)] == [
        ("keyword","<x"),("string",'"😀 > literal"'),("keyword",">"),
        ("comment","<!-- <fake> -->"),("keyword","</x"),("keyword",">")]
    assert markup_spans('<!DOCTYPE x [<!ENTITY a "literal">]><x>&a;</x>')==[]
    assert syntax_spans(body,"local-file:txt")==[]
    assert markup_spans("<x a='incomplete")==[("keyword",0,2),("string",5,16)]


def test_literal_replace_exact_case_and_removal():
    from goreecloud_ai.document_navigation import replace_literal
    assert replace_literal("😀 a.b A.B axb", "a.b", r"\1") == (r"😀 \1 \1 axb", 2)
    assert replace_literal("a A a", "a", "", match_case=True) == (" A ", 2)
    assert replace_literal("unchanged", "absent", "x") == ("unchanged", 0)


@pytest.mark.parametrize("body,query,replacement", [
    ("a"*257, "a", "b"), ("a"*256, "a", "é"*128),
    ("ok", "o", "é"*129), ("ok", "o", "\x00"), ("all", "all", ""),
    ("ok", "", "b"), ("ok", "o", "\ud800"),
])
def test_literal_replace_rejects_unsafe_drafts(body,query,replacement):
    from goreecloud_ai.document_navigation import replace_literal
    with pytest.raises(HistoryError):
        replace_literal(body,query,replacement)


def test_document_statistics_unicode_and_logical_lines():
    from goreecloud_ai.document_navigation import document_statistics
    assert document_statistics("Café\r\nold 😀\n") == {
        "characters": 12, "words": 3, "lines": 3, "bytes": 16,
        "limit": 16384, "valid_text": True}
    assert document_statistics("")["lines"] == 1
    assert not document_statistics("  \n")["valid_text"]
    assert not document_statistics("a\x00")["valid_text"]
    assert document_statistics("é"*8192)["bytes"] == 16384


@pytest.mark.parametrize("body", ["x"*16385, "é"*8193, "\ud800", None])
def test_document_statistics_refuses_unbounded_or_invalid_encoding(body):
    from goreecloud_ai.document_navigation import document_statistics
    with pytest.raises(HistoryError):
        document_statistics(body)
