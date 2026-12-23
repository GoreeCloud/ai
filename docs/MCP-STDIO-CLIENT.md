# Local MCP client

Internal document revision: rev.2. Last edited: 2026-12-23T00:12:00+00:00.

`goreecloud_ai.mcp_stdio` lets GoreeCloud AI use a tool server that runs on the
same machine. It is a library for development. Nothing in the application
starts it, and saved MCP definitions still do not connect to anything.

It speaks one version of the Model Context Protocol, `2026-07-28`, over the
server's standard input and output. There is no handshake, session, HTTP,
automatic discovery or fallback to older versions. It uses only the Python
standard library.

```python
from goreecloud_ai.mcp_stdio import McpSession

with McpSession(["/path/to/server", "option"]) as server:
    note = server.discover()          # The server's usage note
    tools = server.tools()            # Names, descriptions and inputs
    result = server.call("name", {})  # Text, structured data, refused or not
```

## What it protects

- The caller names the program with an absolute path. No shell is used.
- The server gets none of this process's environment, which may hold tokens.
- Every request has one absolute time limit. A server that is late, talks out
  of turn or sends a malformed message is stopped.
- Messages, tools and descriptions have size limits.
- Error text from the server is not passed on.
- Closing a session also stops programs the server started and left running,
  unless they moved to a session of their own. This needs Linux.

## What it does not do

- It does not ask for consent. The caller must have it before starting.
- It does not limit what the server program can reach. That is the job of the
  operating system or a sandbox.
- It does not make tool answers safe. Treat them as untrusted text.
- It has no credentials, scopes or audit record. Identity, Mesh, Wardveil and
  GoreeShield are not integrated.

## Evidence

The tests use a small server that can be told to misbehave. A manual trial on
2026-12-22 used it with the GoreeCloud Context lab service, a local Qwen3-4B
model and made-up files. See the GoreeCloud Context records for results.
