"""Declarative, non-executable fenced code blocks for future native clients."""
import re

from .gateway import MAX_RESPONSE_BYTES
from .history import HistoryError

_OPEN = re.compile(r" {0,3}(`{3,}|~{3,})[ \t]*([a-zA-Z0-9_+.#-]{0,32})[ \t]*$")
MAX_BLOCKS = 256


def message_blocks(message):
    """Lossless text fallback for unsupported or incomplete fenced blocks."""
    if not isinstance(message,str):
        raise HistoryError("Invalid chat message")
    try:
        if len(message.encode("utf-8")) > MAX_RESPONSE_BYTES:
            raise HistoryError("Chat message exceeds rendering limit")
    except UnicodeError:
        raise HistoryError("Invalid chat message encoding") from None
    # Use newline only, not Unicode splitlines which would change code semantics.
    chunks = message.split("\n")
    lines = [line+"\n" for line in chunks[:-1]]
    if chunks[-1]:
        lines.append(chunks[-1])
    blocks = []
    pending = []
    fence = None
    code = []
    for line in lines:
        marker = line.removesuffix("\n").removesuffix("\r")
        if fence is None:
            match = _OPEN.fullmatch(marker)
            if match is None:
                pending.append(line)
                continue
            fence = match.group(1)
            language = match.group(2).lower() or "text"
            opening = line
            code = []
        elif (re.fullmatch(r" {0,3}"+re.escape(fence[0])+r"{"+str(len(fence))+r",}[ \t]*",marker)
              is not None):
            if pending:
                blocks.append({"type":"text","text":"".join(pending)})
                pending=[]
            blocks.append({"type":"code","language":language,"text":"".join(code)})
            if len(blocks)>MAX_BLOCKS:
                return [{"type":"text","text":message}]
            fence=None
        else:
            code.append(line)
    if fence is not None:
        pending.extend([opening,*code])
    if pending:
        blocks.append({"type":"text","text":"".join(pending)})
    if len(blocks)>MAX_BLOCKS:
        return [{"type":"text","text":message}]
    return blocks
