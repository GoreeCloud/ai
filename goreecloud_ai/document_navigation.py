"""Bounded passive editor annotations; offsets are Python Unicode code points."""
import io
import keyword
import re
import token
import tokenize

from .history import HistoryError
from .project_sources import MAX_SOURCE_BYTES

MAX_FIND_QUERY_BYTES = 256
MAX_FIND_MATCHES = 256


def _bounded(body):
    if not isinstance(body, str) or len(body) > MAX_SOURCE_BYTES:
        return False
    try:
        return len(body.encode("utf-8")) <= MAX_SOURCE_BYTES
    except UnicodeError:
        return False


def document_statistics(body):
    """Bounded draft metrics: Unicode code points, whitespace tokens and LF lines."""
    if not isinstance(body, str):
        raise HistoryError("Invalid draft text")
    if len(body) > MAX_SOURCE_BYTES:
        raise HistoryError("Draft exceeds document size limit")
    try:
        size = len(body.encode("utf-8"))
    except UnicodeError:
        raise HistoryError("Invalid draft text encoding") from None
    if size > MAX_SOURCE_BYTES:
        raise HistoryError("Draft exceeds document size limit")
    return {"characters": len(body), "words": len(body.split()),
            "lines": body.count("\n") + 1, "bytes": size,
            "limit": MAX_SOURCE_BYTES,
            "valid_text": bool(body.strip()) and "\x00" not in body}


def find_spans(body, query, *, match_case=False):
    """Literal nonoverlapping matches, no user-supplied regular expressions."""
    if not _bounded(body):
        raise HistoryError("Draft exceeds navigation size limit")
    if not isinstance(query,str) or not query or len(query)>MAX_FIND_QUERY_BYTES:
        raise HistoryError("Enter a nonempty search term (up to 256 UTF-8 bytes)")
    try:
        if len(query.encode("utf-8"))>MAX_FIND_QUERY_BYTES:
            raise HistoryError("Search term exceeds size limit")
    except UnicodeError:
        raise HistoryError("Invalid search term encoding") from None
    spans = []
    for match in re.finditer(re.escape(query),body,0 if match_case else re.IGNORECASE):
        if len(spans) == MAX_FIND_MATCHES:
            return spans, True
        spans.append(match.span())
    return spans, False


def replace_literal(body, query, replacement, *, match_case=False):
    """Return a bounded replacement draft and exact nonoverlapping match count."""
    spans, truncated = find_spans(body, query, match_case=match_case)
    if truncated:
        raise HistoryError("More than 256 matches; narrow the search before replacing")
    if not isinstance(replacement, str) or len(replacement) > MAX_FIND_QUERY_BYTES:
        raise HistoryError("Replacement exceeds 256 UTF-8 bytes")
    try:
        if len(replacement.encode("utf-8")) > MAX_FIND_QUERY_BYTES:
            raise HistoryError("Replacement exceeds 256 UTF-8 bytes")
    except UnicodeError:
        raise HistoryError("Invalid replacement encoding") from None
    if "\x00" in replacement:
        raise HistoryError("Replacement cannot contain a NUL character")
    pieces = []
    previous = 0
    for start, end in spans:
        pieces.extend((body[previous:start], replacement))
        previous = end
    pieces.append(body[previous:])
    proposed = "".join(pieces)
    if not _bounded(proposed):
        raise HistoryError("Replacement draft exceeds document size limit")
    if spans and not proposed.strip():
        raise HistoryError("Replacement would leave an empty document")
    return proposed, len(spans)


def python_spans(body):
    """Use the standard tokenizer, never compile or execute document code."""
    if not _bounded(body):
        return []
    offsets = [0]
    for line in body.split("\n")[:-1]:
        offsets.append(offsets[-1]+len(line)+1)
    spans = []
    kinds = {token.STRING:"string", token.NUMBER:"number", tokenize.COMMENT:"comment"}
    try:
        for item in tokenize.generate_tokens(io.StringIO(body).readline):
            kind = kinds.get(item.type)
            if item.type == token.NAME and keyword.iskeyword(item.string):
                kind = "keyword"
            if kind is None:
                continue
            (line,col),(end_line,end_col) = item.start,item.end
            if not (1<=line<=len(offsets) and 1<=end_line<=len(offsets)):
                continue
            start,end = offsets[line-1]+col,offsets[end_line-1]+end_col
            if 0<=start<end<=len(body) and body[start:end] == item.string:
                spans.append((kind,start,end))
    except (tokenize.TokenError,IndentationError,SyntaxError,UnicodeError):
        # Incomplete drafts are normal. Keep only verified preceding tokens.
        pass
    return spans


HIGHLIGHT_FORMATS = frozenset(("local-file:py","local-file:json","local-file:xml",
                               "local-file:html","local-file:htm"))
_JSON_TOKENS = re.compile(
    r'(?P<string>"(?:[^"\\\r\n]|\\[^\r\n])*(?:"|$))'
    r'|(?P<number>-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)'
    r'|(?P<keyword>\b(?:true|false|null)\b)'
    r'|(?P<other>[^\s])')


def json_spans(body):
    """Display lexical JSON tokens even in incomplete drafts; no decoding."""
    if not _bounded(body):
        return []
    return [(m.lastgroup,*m.span()) for m in _JSON_TOKENS.finditer(body)
            if m.lastgroup != "other"]


def markup_spans(body):
    """Conservative lexical markup annotations, without parsing entities or URLs."""
    if not _bounded(body):
        return []
    spans = []
    tag_pattern = re.compile(r"</?[A-Za-z_:][A-Za-z0-9_.:-]*")
    i = 0
    while i < len(body):
        start = body.find("<",i)
        if start < 0:
            break
        if body.startswith("<!--",start):
            close = body.find("-->",start+4)
            end = len(body) if close < 0 else close+3
            spans.append(("comment",start,end))
            i = end
            continue
        if body.startswith("<![CDATA[",start):
            close = body.find("]]>",start+9)
            i = len(body) if close < 0 else close+3
            continue
        # Leave declarations, including internal DTD subsets, literal.
        if body.startswith("<!",start):
            break
        tag = tag_pattern.match(body,start)
        if not tag:
            i = start+1
            continue
        end = tag.end()
        spans.append(("keyword",start,end))
        i = end
        while i < len(body):
            char = body[i]
            if char == ">":
                spans.append(("keyword",i,i+1))
                i += 1
                break
            if char == "<":
                break
            if char in ('"',"'"):
                close = body.find(char,i+1)
                end = len(body) if close < 0 else close+1
                spans.append(("string",i,end))
                i = end
            else:
                i += 1
    return spans


def syntax_spans(body, provenance):
    if provenance == "local-file:py":
        return python_spans(body)
    if provenance == "local-file:json":
        return json_spans(body)
    if provenance in {"local-file:xml","local-file:html","local-file:htm"}:
        return markup_spans(body)
    return []
