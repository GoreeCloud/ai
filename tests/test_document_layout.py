import pytest
from goreecloud_ai.document_layout import markdown_blocks
from goreecloud_ai.history import HistoryError


def test_markdown_blocks_literal_active_content():
    body = "# Heading\r\n- item\n> quote\n~~~py\n# not a heading\n~~~\n<img src='https://example.invalid/x'>\n![image](https://example.invalid/x)\n[link](https://example.invalid)"
    result = markdown_blocks(body)
    assert result == [
        ("heading1","Heading"),("list","- item"),("quote","> quote"),
        ("code_label","py"),("code","# not a heading"),
        ("body","<img src='https://example.invalid/x'>"),
        ("body","![image](https://example.invalid/x)"),
        ("body","[link](https://example.invalid)"),
    ]


def test_markdown_fence_and_bounds():
    assert markdown_blocks("````\n```\n# literal\n````\n## Heading ##") == [
        ("code","```"),("code","# literal"),("heading2","Heading")]
    assert markdown_blocks("~~~\n# incomplete") == [("code","# incomplete")]
    assert markdown_blocks("a\n") == [("body","a"),("body","")]
    with pytest.raises(HistoryError):
        markdown_blocks("x"*16385)
