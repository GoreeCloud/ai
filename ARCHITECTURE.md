# Architecture

Original interfaces (web, Linux desktop, Android, CLI, API) -> GoreeCloud-owned API and policy boundary -> Intelligence Core (routing, context, retrieval, agent orchestration) -> replaceable model, knowledge and tool adapters. Storage ownership stays with GoreeCloud; external engines cannot bypass authorization or privacy policies.

Current: Python CLI -> ModelGateway -> LoopbackChat transport -> independently configured local OpenAI-compatible inference service. No direct cloud, background worker, remote tool execution, database or public HTTP listener. For a Context chat, the CLI starts the local GoreeCloud Context program first and passes its text on after the person allows it; the model gets no tools. Embedding codec is a separate knowledge adapter.

Target: model gateway (LiteLLM OSS and llama.cpp), Pydantic AI orchestration, Docling ingestion, pgvector storage and MCP SDK. Evaluate before admission; never import unnecessary UI, branding, telemetry or enterprise code. Optional vLLM, whisper.cpp, ComfyUI and selective LibreChat backend logic are not dependencies yet.

MIPS boundaries: UI owns native experience/accessibility; Mesh owns authorized discovery/routing; Identity owns identity and scoped permissions; Open Sync owns authorized continuity; Wardveil owns security qualification; GoreeShield owns privacy/consent/minimization. All six are planned; no contract/integration is certified. Additional Search, Drive, Work, Vault and Notify adapters require independently qualified endpoints.

Do not embed operator infrastructure or fallback credentials. Installations configure their own backend. Threats include untrusted prompts/documents, injection, data leakage, overprivileged agents, cross-tenant access and malformed model outputs. Treat generated output as untrusted text, not instructions. Preserve source ownership, recovery and failure isolation. Current local-only CLI does not establish multiuser authorization.
