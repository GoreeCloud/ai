"""Render an already-reviewed chat copy as a passive offline HTML document."""
import html
import json

from .history import HistoryError, MAX_EXPORT_BYTES, MAX_PORTABLE_TEXT_BYTES
from .chat_blocks import message_blocks
from .gateway import MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES

# Constant markup and CSS; no user-controlled attributes, URLs, or executable content.
_HEADER = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<meta name="referrer" content="no-referrer">
<title>Shared conversation | GoreeCloud AI</title>
<style>
:root { color-scheme: light dark; font-family: system-ui, sans-serif; }
body { margin: 0; background: Canvas; color: CanvasText; line-height: 1.65; }
main { max-width: 46rem; margin: auto; padding: 2rem 1.1rem 3rem; }
header { border-bottom: 1px solid GrayText; margin-bottom: 2rem; padding-bottom: 1rem; }
h1 { font-size: 1.65rem; line-height: 1.25; margin: .3rem 0; }
.brand { font-weight: 700; font-size: .9rem; letter-spacing: .02em; }
.note { font-size: .9rem; }
section { margin: 0 0 1.7rem; }
h2 { font-size: .85rem; margin: 0 0 .35rem; }
.message { padding: .85rem 1rem; border: 1px solid GrayText; border-radius: .8rem;
  white-space: pre-wrap; overflow-wrap: anywhere; unicode-bidi: plaintext; }
.user .message { background: color-mix(in srgb, CanvasText 6%, Canvas); }
.assistant .message { border-color: transparent; padding-left: 0; }
.code-label { font-size: .8rem; font-weight: 600; }
pre { border: 1px solid GrayText; border-radius: .5rem; padding: .65rem; white-space: pre-wrap; overflow-wrap: anywhere; }
code { font-family: ui-monospace, monospace; }
footer { border-top: 1px solid GrayText; padding-top: 1rem; font-size: .85rem; }
@media print { main { max-width: none; padding: 0; } .message { color: black; background: white; } }
</style>
</head>
<body><main>
<header><div class="brand">GoreeCloud AI</div><h1>Shared conversation</h1>
<p class="note">A static copy of selected conversation turns. It may omit other context. AI responses can contain mistakes.</p></header>
"""
_FOOTER = """<footer>Offline snapshot · No account required · Not a live conversation</footer>
</main></body></html>
"""
MAX_HTML_BYTES = 32 * 1024 * 1024


def _unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate field")
        result[key] = value
    return result


def _text(value):
    # Preserve ordinary line breaks and tabs. Render control and bidi-format
    # characters visibly so a shared message cannot disguise the layout.
    return html.escape("".join(
        c if c in "\n\t" or c.isprintable() else f"\\u{{{ord(c):x}}}"
        for c in value
    ), quote=True)


def render_chat_copy(copy, *, theme="system"):
    """Accept only the minimized v1 copy schema; never render arbitrary markup."""
    if not isinstance(theme, str) or theme not in ("system", "light", "dark"):
        raise HistoryError("Invalid HTML sharing theme")
    if not isinstance(copy, str) or len(copy) > MAX_EXPORT_BYTES:
        raise HistoryError("Invalid chat view input size")
    try:
        if len(copy.encode("utf-8")) > MAX_EXPORT_BYTES:
            raise ValueError("Invalid copy size")
        data = json.loads(copy, object_pairs_hook=_unique)
        if (not isinstance(data, dict) or set(data) != {"format", "version", "turns"}
                or data["format"] != "goreecloud-ai-chat-copy"
                or type(data["version"]) is not int or data["version"] != 1
                or not isinstance(data["turns"], list) or not 1 <= len(data["turns"]) <= 20):
            raise ValueError("Invalid copy schema")
        parts = [_HEADER if theme == "system" else _HEADER.replace(
            "color-scheme: light dark;", "color-scheme: " + theme + ";", 1)]
        total = 0
        for turn in data["turns"]:
            if not isinstance(turn, dict) or set(turn) != {"user", "assistant"}:
                raise ValueError("Invalid turn")
            prompt, answer = turn["user"], turn["assistant"]
            if not isinstance(prompt, str) or not prompt.strip() or not isinstance(answer, str):
                raise ValueError("Invalid message")
            pbytes, abytes = len(prompt.encode("utf-8")), len(answer.encode("utf-8"))
            total += pbytes + abytes
            if pbytes > MAX_PROMPT_BYTES or abytes > MAX_RESPONSE_BYTES or total > MAX_PORTABLE_TEXT_BYTES:
                raise ValueError("Text limit exceeded")
            for role, label, text in (("user", "You", prompt), ("assistant", "AI", answer)):
                parts.append(f'<section class="{role}"><h2>{label}</h2><div class="message">')
                for block in message_blocks(text):
                    if block["type"] == "code":
                        parts.append(f'<div class="code-label">{_text(block["language"])}</div>'
                                     f'<pre><code>{_text(block["text"])}</code></pre>')
                    else:
                        parts.append(_text(block["text"]))
                parts.append('</div></section>\n')
        parts.append(_FOOTER)
        result = "".join(parts)
        if len(result.encode("utf-8")) > MAX_HTML_BYTES:
            raise ValueError("Output limit exceeded")
        return result
    except (ValueError, TypeError, RecursionError, UnicodeError):
        raise HistoryError("Invalid or oversized chat view") from None
