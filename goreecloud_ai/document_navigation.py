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
