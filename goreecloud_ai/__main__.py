import argparse
import os
import sys
from .gateway import ModelGateway, GatewayError, MAX_PROMPT_BYTES

def main():
    if len(sys.argv) > 1 and sys.argv[1] == "mcp-library":
        from .mcp_library import main as library_main
        return library_main(sys.argv[2:])
    if len(sys.argv) > 1 and sys.argv[1] == "accounts":
        from .account_cli import main as accounts_main
        return accounts_main(sys.argv[2:])
    if len(sys.argv) > 1 and sys.argv[1] == "server":
        from .server import main as server_main
        return server_main(sys.argv[2:])
    p = argparse.ArgumentParser(description="GoreeCloud AI local-only development client")
    p.add_argument("--endpoint", required=True)
    p.add_argument("--model", required=True)
    a = p.parse_args()
    try:
        raw = sys.stdin.buffer.read(MAX_PROMPT_BYTES + 1)
        if len(raw) > MAX_PROMPT_BYTES:
            raise GatewayError("Prompt exceeds size limit")
        prompt = raw.decode("utf-8")
        answer = ModelGateway(a.endpoint, os.environ.get("GCAI_LOCAL_TOKEN", "")).chat(a.model, prompt)
        # Prevent model-controlled terminal escape sequences and control characters.
        print("".join(c if c in "\n\t" or c.isprintable() else "\\u%04x" % ord(c) for c in answer))
        return 0
    except (GatewayError, UnicodeError) as exc:
        print("GoreeCloud AI: " + (str(exc) if isinstance(exc, GatewayError) else "Invalid input encoding"), file=sys.stderr)
        return 1

if __name__ == "__main__":
    raise SystemExit(main())
