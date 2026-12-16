import json

from goreecloud_ai.chat_blocks import message_blocks
from goreecloud_ai.share_view import render_chat_copy


def test_code_and_text_blocks_preserve_copyable_content():
    message="Example\n```HTML\n<div>hello</div>\n```\nAfter"
    assert message_blocks(message)==[
        {"type":"text","text":"Example\n"},
        {"type":"code","language":"html","text":"<div>hello</div>\n"},
        {"type":"text","text":"After"},
    ]


def test_unclosed_and_unsupported_markers_remain_literal():
    for text in ("before\n```html\n<script>", "```<script>\ntext\n```", "inline ```"):
        assert message_blocks(text)==[{"type":"text","text":text}]


def test_variable_fence_and_exact_line_endings():
    text="~~~~python\r\n~~~\r\nx=1\r\n~~~~\r\n"
    assert message_blocks(text)==[{"type":"code","language":"python","text":"~~~\r\nx=1\r\n"}]


def test_too_many_blocks_fall_back_to_text():
    text="```txt\nx\n```\n"*257
    assert message_blocks(text)==[{"type":"text","text":text}]


def test_shared_view_renders_code_without_running_it():
    raw=json.dumps({"format":"goreecloud-ai-chat-copy","version":1,
        "turns":[{"user":"Show HTML","assistant":"```html\n<script>alert(1)</script>\n```"}]})
    view=render_chat_copy(raw)
    assert '<pre><code>&lt;script&gt;alert(1)&lt;/script&gt;' in view
    assert '<div class="code-label">html</div>' in view
    assert "<script>" not in view
