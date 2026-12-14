"""Bounded, operator-configured local chat transport; no cloud fallback."""
from dataclasses import dataclass
import http.client
import ipaddress
import json
from urllib.parse import urlsplit

MAX_PROMPT_BYTES = 32768
MAX_RESPONSE_BYTES = 1048576

class GatewayError(RuntimeError):
    """Sanitized gateway failure."""

@dataclass(frozen=True)
class LocalEndpoint:
    host: str
    port: int
    @classmethod
    def parse(cls, endpoint: str):
        try:
            u = urlsplit(endpoint)
            ip = ipaddress.ip_address(u.hostname or "")
            port = u.port
            if (u.scheme != "http" or not ip.is_loopback or port is None
                    or not 1 <= port <= 65535 or u.username is not None
                    or u.password is not None or u.path not in ("", "/")
                    or u.query or u.fragment):
                raise ValueError
            return cls(str(ip), port)
        except (ValueError, TypeError):
            raise GatewayError("An explicit numeric loopback HTTP endpoint and port are required") from None

class ModelGateway:
    def __init__(self, endpoint: str, token: str):
        self._endpoint = LocalEndpoint.parse(endpoint)
        if not isinstance(token, str) or not token or len(token) > 4096 or not token.isascii() or any(ord(c) < 33 or ord(c) > 126 for c in token):
            raise GatewayError("A valid operator-configured local token is required")
        self._token = token

    def chat(self, model: str, prompt: str) -> str:
        if not isinstance(model, str) or not model.strip() or len(model) > 256 or any(ord(c) < 32 for c in model):
            raise GatewayError("A valid model ID is required")
        if not isinstance(prompt, str) or not prompt.strip():
            raise GatewayError("A nonempty prompt is required")
        try:
            if len(prompt.encode("utf-8")) > MAX_PROMPT_BYTES:
                raise GatewayError("Prompt exceeds size limit")
            payload = json.dumps({"model": model, "messages": [{"role": "user", "content": prompt}], "stream": False}).encode("utf-8")
        except UnicodeError:
            raise GatewayError("Prompt encoding is invalid") from None
        c = http.client.HTTPConnection(self._endpoint.host, self._endpoint.port, timeout=30)
        try:
            c.request("POST", "/v1/chat/completions", body=payload,
                      headers={"Content-Type": "application/json", "Authorization": "Bearer " + self._token})
            r = c.getresponse()
            if r.status != 200:
                raise GatewayError(f"Local model returned HTTP {r.status}")
            data = r.read(MAX_RESPONSE_BYTES + 1)
            if len(data) > MAX_RESPONSE_BYTES:
                raise GatewayError("Local model response exceeds size limit")
            result = json.loads(data)
            content = result["choices"][0]["message"]["content"]
            if not isinstance(content, str):
                raise GatewayError("Invalid model response")
            return content
        except GatewayError:
            raise
        except (OSError, http.client.HTTPException, ValueError, KeyError, IndexError, TypeError, UnicodeError):
            raise GatewayError("Local model request or response failed") from None
        finally:
            c.close()
