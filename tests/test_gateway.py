import json
from unittest.mock import patch, MagicMock
import pytest
from goreecloud_ai.gateway import ModelGateway, LocalEndpoint, GatewayError, MAX_PROMPT_BYTES, MAX_RESPONSE_BYTES
from goreecloud_ai.knowledge import encode_embedding
from engines.pgvector_python.pgvector import Vector

@pytest.mark.parametrize("endpoint", ["http://example.com:80", "http://localhost:80", "https://127.0.0.1:80", "http://127.0.0.1", "http://127.0.0.1:80/path", "http://127.0.0.1:80?x=y", "http://user@127.0.0.1:80", "http://0.0.0.0:80"])
def test_reject_endpoint(endpoint):
    with pytest.raises(GatewayError):
        LocalEndpoint.parse(endpoint)

def test_ipv6():
    assert LocalEndpoint.parse("http://[::1]:8080").host == "::1"

@pytest.mark.parametrize("token", ["", "x\r\ny", "token space"])
def test_reject_token(token):
    with pytest.raises(GatewayError):
        ModelGateway("http://127.0.0.1:8080", token)

def test_local_chat():
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as http:
        c = http.return_value
        r = c.getresponse.return_value
        r.status = 200
        r.read.return_value = b'{"choices":[{"message":{"content":"fixture"}}]}'
        assert ModelGateway("http://127.0.0.1:8080", "fixture-token").chat("fixture-model", "hello") == "fixture"
        http.assert_called_once_with("127.0.0.1", 8080, timeout=30)
        assert c.request.call_args.args == ("POST", "/v1/chat/completions")
        assert json.loads(c.request.call_args.kwargs["body"])["messages"][0]["content"] == "hello"
        assert c.request.call_args.kwargs["headers"]["Authorization"] == "Bearer fixture-token"
        c.close.assert_called_once()

@pytest.mark.parametrize("status,body", [(302,b""),(401,b""),(500,b""),(200,b"bad"),(200,b"{}"),(200,b'{"choices":[{"message":{"content":42}}]}'),(200,b"x"*(MAX_RESPONSE_BYTES+1))])
def test_fail_closed(status,body):
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as http:
        c = http.return_value
        r = c.getresponse.return_value
        r.status = status
        r.read.return_value = body
        with pytest.raises(GatewayError):
            ModelGateway("http://127.0.0.1:8080", "fixture-token").chat("fixture", "hello")
        http.assert_called_once()
        c.close.assert_called_once()

def test_prompt_limit():
    with patch("goreecloud_ai.gateway.http.client.HTTPConnection") as http:
        with pytest.raises(GatewayError):
            ModelGateway("http://127.0.0.1:8080", "fixture-token").chat("fixture", "x"*(MAX_PROMPT_BYTES+1))
        http.assert_not_called()

def test_embedding_codec():
    assert Vector.from_binary(encode_embedding([1.5, -2.0, 0])).to_list() == [1.5,-2.0,0]

@pytest.mark.parametrize("values", [[], [float("nan")], [float("inf")], [1e100], [True], ["1"], [0]*16001])
def test_invalid_embedding(values):
    with pytest.raises(ValueError):
        encode_embedding(values)
