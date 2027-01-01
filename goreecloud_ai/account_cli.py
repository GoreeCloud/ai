"""Account-scoped local development commands."""
import argparse
import os
from pathlib import Path
import sys
from .accounts import Account, AccountStore, AccountError
from .reasoning import EFFORTS, MAX_QUESTION_BYTES, ReasoningLimits, reason
from .gateway import GatewayError, MAX_PROMPT_BYTES, MAX_CONTEXT_TURNS, MAX_RESPONSE_BYTES
from .history import HistoryStore, HistoryError, MAX_EXPORT_BYTES
from .models import ModelCatalog
from .share_view import render_chat_copy
from .settings import SettingsRegistry, THEMES
from .agents import AgentProfiles, OUTPUT_STYLES, MAX_AGENT_INSTRUCTIONS_BYTES
from .document_sources import extract_document, MAX_DOCUMENT_BYTES, DocumentSources
from .retrieval import ProjectRetrieval, MAX_QUERY_BYTES
from .chat_blocks import message_blocks
from .web_search import search_web, search_prompt, MAX_SEARCH_QUERY_BYTES
from .context_link import AMOUNTS as CONTEXT_AMOUNTS, ContextLink, Question, left_out, readable, MAX_RECORDS as MAX_CONTEXT_RECORDS
from .terminal import ask_yes
from .mcp_profiles import MCPProfiles, PURPOSES
from .mcp_library import library_entry
from .mcp_review import MCPToolReview, MAX_MANIFEST_BYTES
from .prompts import PromptLibrary, MAX_COPY_BYTES
from .projects import ProjectStore, MAX_INSTRUCTION_BYTES, PROJECT_GLYPHS, DEFAULT_PROJECT_GLYPH, DEFAULT_PROJECT_COLOR, build_project_prompt
from .project_chats import ProjectChats, MAX_CHAT_QUERY_BYTES, MAX_CHAT_SEARCH_RESULTS
from .project_connections import ProjectConnections
from .project_models import ProjectModels
from .project_sources import ProjectSources, MAX_SOURCE_BYTES, MAX_SOURCE_QUERY_BYTES, MAX_SOURCE_RESULTS
from .memory import MemoryStore, KINDS as MEMORY_KINDS, MAX_SNAPSHOT_BYTES, build_context_prompt

def main(argv):
    p = argparse.ArgumentParser(prog="goreecloud_ai accounts", description="Owner-local profiles; not authenticated user sessions")
    p.add_argument("--state-dir", required=True, type=Path)
    sub = p.add_subparsers(dest="action", required=True)
    create = sub.add_parser("create")
    create.add_argument("--id", required=True)
    create.add_argument("--name", required=True)
    create.add_argument("--endpoint", required=True)
    create.add_argument("--model", required=True)
    sub.add_parser("list")
    for action in ("settings-show", "settings-search", "settings-theme-set", "settings-theme-reset"):
        q = sub.add_parser(action)
        q.add_argument("--id", required=True)
        q.add_argument("--project", help="Explicit independent project scope")
        if action == "settings-search":
            q.add_argument("--query", required=True)
        if action in ("settings-theme-set", "settings-theme-reset"):
            q.add_argument("--revision", type=int, required=True)
        if action == "settings-theme-set":
            q.add_argument("--theme", choices=THEMES, required=True)

    for action in ("agent-list", "agent-show", "agent-create", "agent-update", "agent-archive", "agent-restore"):
        q = sub.add_parser(action)
        q.add_argument("--id", required=True)
        q.add_argument("--project", help="Explicit independent project scope")
        if action not in ("agent-list", "agent-create"):
            q.add_argument("--agent", required=True)
        if action not in ("agent-list", "agent-show"):
            q.add_argument("--revision", type=int, required=True)
        if action in ("agent-update", "agent-archive", "agent-restore"):
            q.add_argument("--agent-revision", type=int, required=True)
        if action in ("agent-create", "agent-update"):
            q.add_argument("--name", required=action=="agent-create")
            q.add_argument("--purpose", required=action=="agent-create")
            q.add_argument("--output-style", choices=OUTPUT_STYLES)
            q.add_argument("--instructions-stdin", action="store_true",
                           help="Read reviewed instructions; empty input clears")

    for action in ("document-preview", "project-document-import"):
        q = sub.add_parser(action)
        q.add_argument("--id", required=True)
        q.add_argument("--filename", required=True, help="File basename; read document bytes from stdin")
        if action == "project-document-import":
            q.add_argument("--project", required=True)
            q.add_argument("--revision", type=int, required=True)
            q.add_argument("--retain-original", action="store_true",
                           help="Explicitly retain uploaded bytes as well as extracted text")

    browser = sub.add_parser("project-chat-browser", help="browse saved project conversations locally")
    browser.add_argument("--id",required=True)
    browser.add_argument("--project",required=True)

    workspace = sub.add_parser("project-document-workspace")
    workspace.add_argument("--id",required=True)
    workspace.add_argument("--project",required=True)

    for action in ("project-document-edit-preview", "project-document-revise", "project-document-lineage",
                   "project-document-history", "project-document-restore", "project-document-export",
                   "project-document-original-status", "project-document-original-export",
                   "project-document-editor", "project-retrieve", "project-rag-ask"):
        q = sub.add_parser(action)
        q.add_argument("--id", required=True)
        q.add_argument("--project", required=True)
        if action != "project-document-lineage":
            q.add_argument("--revision", type=int, required=True)
        if action.startswith("project-document-"):
            q.add_argument("--source", required=True)
        if action == "project-document-revise":
            q.add_argument("--expected-plan", help="Exact reviewed document edit plan digest")
        if action in ("project-document-restore", "project-document-export", "project-document-original-export"):
            q.add_argument("--expected-digest", required=True)
        if action == "project-document-restore":
            q.add_argument("--ancestor", required=True)
            q.add_argument("--confirm-restore", action="store_true", required=True)
        if action == "project-rag-ask":
            q.add_argument("--confirm-send", action="store_true", required=True)

    for action in ("mcp-add","mcp-list","mcp-remove","mcp-add-catalog","mcp-show","mcp-update","mcp-disable","mcp-restore"):
        q = sub.add_parser(action)
        q.add_argument("--id",required=True)
        q.add_argument("--project")
        q.add_argument("--agent")
        if action not in ("mcp-list","mcp-show"):
            q.add_argument("--revision",required=True,type=int)
        if action == "mcp-add":
            q.add_argument("--label",required=True)
            q.add_argument("--endpoint",required=True)
            q.add_argument("--purpose",choices=PURPOSES,default="general")
        if action == "mcp-add-catalog":
            q.add_argument("--catalog-id",required=True)
            q.add_argument("--endpoint",required=True)
            q.add_argument("--label",help="Optional custom connection name")
        if action in ("mcp-remove","mcp-show","mcp-update","mcp-disable","mcp-restore"):
            q.add_argument("--connection",required=True)
        if action == "mcp-list":
            q.add_argument("--query",default="")
            q.add_argument("--status",choices=("unconnected","disabled"))
        if action == "mcp-update":
            q.add_argument("--label")
            q.add_argument("--endpoint")
            q.add_argument("--purpose",choices=PURPOSES)
    for action in ("mcp-tools-summary","mcp-tools-status","mcp-tools-preview","mcp-tools-record","mcp-tools-forget"):
        q = sub.add_parser(action)
        q.add_argument("--id",required=True)
        q.add_argument("--project")
        q.add_argument("--agent")
        if action != "mcp-tools-summary":
            q.add_argument("--connection",required=True)
        q.add_argument("--revision",required=True,type=int)
        if action=="mcp-tools-record":
            q.add_argument("--expected-digest",required=True)
            q.add_argument("--confirm-review",action="store_true",required=True)
    q = sub.add_parser("web-search",help="Explicit native web search, no MCP required")
    q.add_argument("--id",required=True)
    q.add_argument("--confirm-search",action="store_true",required=True)

    for action, about in (("context-connect", "Save which GoreeCloud Context this profile may ask; it stays off"),
                          ("context-on", "Let chats ask Context, with permission each time"),
                          ("context-off", "Stop every Context request that has not been sent yet"),
                          ("context-status", "Show the Context connection"),
                          ("context-amount", "Choose how much Context may send for one question; its policy can allow less"),
                          ("context-window", "Open a window to ask with Context, see the files first, and use the switch"),
                          ("context-log", "Show when Context was used, and which files were sent"),
                          ("context-log-clear", "Delete the record of Context use"),
                          ("context-disconnect", "Forget the Context connection; the record stays")):
        q = sub.add_parser(action, help=about)
        q.add_argument("--id", required=True)
        if action == "context-connect":
            q.add_argument("--program", required=True, help="full path of the gc-context program")
            q.add_argument("--home", required=True, help="full path of the agent's Context folder")
            q.add_argument("--agent-key-file", required=True, help="full path of agent.key; only its path is saved")
        if action == "context-amount":
            q.add_argument("--kb", type=int, choices=[a >> 10 for a in CONTEXT_AMOUNTS], required=True, help="more lets longer rules go along; answers take longer")
        if action == "context-window":
            q.add_argument("--theme", choices=("computer", "light", "dark"), help="for this window only; the choice in its settings stays")
        if action == "context-log":
            q.add_argument("--limit", type=int, default=50, help=f"newest records to show, up to {MAX_CONTEXT_RECORDS}")
        if action == "context-log-clear":
            q.add_argument("--confirm-clear", action="store_true", required=True)

    q = sub.add_parser("message-blocks", help="Parse inert chat text/code blocks from stdin")
    q.add_argument("--id", required=True)

    q = sub.add_parser("project-chat-search", help="find saved project turns without exposing excerpts")
    q.add_argument("--id", required=True)
    q.add_argument("--project", required=True)
    q.add_argument("--revision", type=int, required=True, help="reviewed workspace revision")
    q.add_argument("--limit", type=int, default=MAX_CHAT_SEARCH_RESULTS)
    reasoning = sub.add_parser("reason", help="Explicit unsaved local model-assisted reasoning")
    reasoning.add_argument("--id", required=True)
    reasoning.add_argument("--effort", choices=EFFORTS, required=True)
    defaults = ReasoningLimits()
    reasoning.add_argument("--prompt-budget-bytes", type=int, default=defaults.prompt_bytes,
                           help="Maximum UTF-8 bytes in each complete composed prompt")
    reasoning.add_argument("--intermediate-budget-bytes", type=int, default=defaults.intermediate_bytes,
                           help="Maximum UTF-8 bytes accepted per intermediate reply")
    reasoning.add_argument("--final-budget-bytes", type=int, default=defaults.final_bytes,
                           help="Maximum UTF-8 bytes accepted in the final reply")
    reasoning.add_argument("--acceptance-deadline-seconds", type=int,
                           help="Reject late results at execution checkpoints (1–300 seconds)")
    reasoning.add_argument("--shared-transport-deadline", action="store_true",
                           help="Apply the acceptance deadline across all model socket I/O")
    reasoning.add_argument("--execution-receipt", action="store_true",
                           help="Include minimized successful execution receipt")
    chat = sub.add_parser("chat")
    chat.add_argument("--id", required=True)
    chat.add_argument("--web-search", help="Exact user-reviewed public search query, not the chat prompt")
    chat.add_argument("--confirm-search",action="store_true",help="Permit sending only the explicit search query to the search service")

    chat.add_argument("--context", action="store_true", help="Ask GoreeCloud Context for approved files first; unsaved, and asks for permission")
    chat.add_argument("--allow-context", action="store_true", help="For scripts: permit sending the files for this one request without asking")

    chat.add_argument("--model-alias", help="Select a registered alternative model for this request")
    chat.add_argument("--conversation", help="Opt in to saving successful turns to this conversation")
    chat.add_argument("--resume", action="store_true", help="Include recent turns from the explicitly selected personal or project conversation")
    chat.add_argument("--stream", action="store_true", help="Incrementally display text; save only after successful completion with --conversation")
    chat.add_argument("--stream-deadline-seconds", type=int,
                      help="Opt-in streaming transport budget (1–300 seconds)")
    chat.add_argument("--private", action="store_true", help="Do not use saved conversation or memory context in this request")
    chat.add_argument("--use-memory", action="append", nargs=2, metavar=("ID","REVISION"), help="Explicitly select an enabled memory at its reviewed revision; unsaved requests only")
    chat.add_argument("--project-context",nargs=2,metavar=("ID","REVISION"),help="Explicit reviewed project context; optional dedicated project conversation")
    chat.add_argument("--project-conversation",help="Save completed turns to an explicit project conversation")
    chat.add_argument("--project-item",action="append",default=[],help="Select an immutable project item")
    chat.add_argument("--project-source",action="append",default=[],help="Explicitly include a reviewed project text source in this model request")
    chat.add_argument("--project-instructions",action="store_true",help="Include reviewed project instructions")
    turn = sub.add_parser("project-chat-turn-show", help="review one saved turn at exact revisions")
    turn.add_argument("--id", required=True)
    turn.add_argument("--project", required=True)
    turn.add_argument("--revision", type=int, required=True, help="reviewed workspace revision")
    turn.add_argument("--project-conversation", required=True)
    turn.add_argument("--conversation-revision", type=int, required=True)
    turn.add_argument("--turn", type=int, required=True)
    for action in ("project-connection-add","project-connection-list","project-connection-remove",
                   "project-source-add","project-source-list","project-source-show","project-source-remove","project-source-search"):
        q=sub.add_parser(action)
        q.add_argument("--id",required=True)
        q.add_argument("--project",required=True)
        if action.endswith(("-add","-remove")) or action=="project-source-search":
            q.add_argument("--revision",type=int,required=True)
        if action=="project-source-search":
            q.add_argument("--limit",type=int,default=MAX_SOURCE_RESULTS)
        if action=="project-connection-add":
            q.add_argument("--label",required=True)
            q.add_argument("--provider",required=True)
            q.add_argument("--account-label",required=True)
        if action=="project-connection-remove":
            q.add_argument("--connection",required=True)
        if action=="project-source-add":
            q.add_argument("--title",required=True)
            q.add_argument("--provenance",required=True)
        if action in ("project-source-show","project-source-remove"):
            q.add_argument("--source",required=True)
    q = sub.add_parser("project-chat-regenerate", help="regenerate one reviewed turn in an independent branch")
    q.add_argument("--id", required=True)
    q.add_argument("--project", required=True)
    q.add_argument("--project-conversation", required=True)
    q.add_argument("--revision", type=int, required=True)
    q.add_argument("--conversation-revision", type=int, required=True)
    q.add_argument("--turn", type=int, required=True)
    q.add_argument("--resume", action="store_true", help="Include bounded earlier complete turns")
    q.add_argument("--confirm-send", action="store_true", required=True,
                   help="Confirm sending selected prompt and requested history to configured local model")
    for action in ("project-chat-fork", "project-chat-lineage"):
        q = sub.add_parser(action)
        q.add_argument("--id", required=True)
        q.add_argument("--project", required=True)
        q.add_argument("--project-conversation", required=True)
        if action == "project-chat-fork":
            q.add_argument("--revision", type=int, required=True)
            q.add_argument("--conversation-revision", type=int, required=True)
            q.add_argument("--through", type=int, required=True, help="Complete prefix length, including zero")
    for action in ("project-chat-create","project-chat-list","project-chat-show","project-chat-share-copy"):
        q=sub.add_parser(action)
        q.add_argument("--id",required=True)
        q.add_argument("--project",required=True)
        if action=="project-chat-create":
            q.add_argument("--revision",type=int,required=True)
        if action in ("project-chat-show","project-chat-share-copy"):
            q.add_argument("--project-conversation",required=True)
        if action=="project-chat-share-copy":
            q.add_argument("--format", choices=("json", "html"), default="json")
            q.add_argument("--revision",type=int,required=True,help="reviewed project revision")
            q.add_argument("--conversation-revision",type=int,required=True,help="reviewed project conversation revision")
            q.add_argument("--turn",action="append",type=int,required=True,help="complete turn number, repeat to select more")
    for action in ("project-model-show", "project-model-set", "project-model-clear"):
        q = sub.add_parser(action)
        q.add_argument("--id", required=True)
        q.add_argument("--project", required=True)
        if action != "project-model-show":
            q.add_argument("--revision", type=int, required=True)
        if action == "project-model-set":
            q.add_argument("--model", required=True)
            q.add_argument("--streaming", action="store_true", help="Operator declares streaming support")
    for action in ("project-appearance-show", "project-appearance-set", "project-appearance-reset"):
        q=sub.add_parser(action)
        q.add_argument("--id",required=True)
        q.add_argument("--project",required=True)
        if action != "project-appearance-show":
            q.add_argument("--revision",type=int,required=True)
        if action == "project-appearance-set":
            q.add_argument("--description",default="")
            q.add_argument("--glyph",choices=PROJECT_GLYPHS,required=True)
            q.add_argument("--color",required=True)
    for action in ("project-create","project-list","project-show","project-rename","project-copy-prompt","project-copy-chat","project-item-show","project-item-remove","project-instructions-show","project-instructions-set","project-instructions-clear"):
        q=sub.add_parser(action)
        q.add_argument("--id",required=True)
        if action not in ("project-create","project-list"):
            q.add_argument("--project",required=True)
        if action in ("project-create","project-rename","project-copy-chat"):
            q.add_argument("--name",required=True)
        if action in ("project-rename","project-copy-prompt","project-copy-chat","project-item-remove","project-instructions-set","project-instructions-clear"):
            q.add_argument("--revision",type=int,required=True)
        if action in ("project-copy-prompt","project-copy-chat"):
            q.add_argument("--source-revision",type=int,required=True)
        if action=="project-copy-prompt":
            q.add_argument("--prompt-id",required=True)
        if action=="project-copy-chat":
            q.add_argument("--conversation",required=True)
            q.add_argument("--turn",type=int,action="append",required=True)
        if action in ("project-item-show","project-item-remove"):
            q.add_argument("--item",required=True)
    for action in ("prompt-add","prompt-list","prompt-show","prompt-edit","prompt-remove","prompt-export","prompt-import","prompt-organize","prompt-browse"):
        q=sub.add_parser(action)
        q.add_argument("--id",required=True)
        if action in ("prompt-show","prompt-edit","prompt-remove","prompt-export","prompt-organize"):
            q.add_argument("--prompt-id",required=True)
        if action in ("prompt-add","prompt-edit"):
            q.add_argument("--title",required=True)
        if action in ("prompt-edit","prompt-remove","prompt-export","prompt-organize"):
            q.add_argument("--revision",type=int,required=True)
        if action=="prompt-organize":
            q.add_argument("--collection",default="")
            q.add_argument("--tag",action="append",default=[])
            q.add_argument("--favorite",action="store_true")
        if action=="prompt-browse":
            q.add_argument("--collection")
            q.add_argument("--tag")
            q.add_argument("--favorites",action="store_true")
            q.add_argument("--search",action="store_true",help="Read a literal search query from stdin")
    for action in ("model-add","model-list","model-remove"):
        m=sub.add_parser(action)
        m.add_argument("--id",required=True)
        if action!="model-list":
            m.add_argument("--alias",required=True)
        if action=="model-add":
            m.add_argument("--model",required=True)
            m.add_argument("--streaming",action="store_true",help="Operator declares streaming support")
    for action in ("history-create", "history-list", "history-show", "history-fork", "history-export", "history-share-copy", "history-import-copy"):
        h = sub.add_parser(action)
        h.add_argument("--id", required=True)
        if action in ("history-show", "history-fork", "history-export", "history-share-copy"):
            h.add_argument("--conversation", required=True)
        if action in ("history-show","history-export"):
            h.add_argument("--include-models",action="store_true",help="Include recorded requested model metadata")
        if action == "history-share-copy":
            h.add_argument("--format", choices=("json", "html"), default="json")
            h.add_argument("--revision",type=int,required=True)
            h.add_argument("--turn",type=int,action="append",required=True)
        if action == "history-fork":
            h.add_argument("--through", type=int, required=True, help="Number of complete turns to copy from the beginning")
    for action in ("memory-add", "memory-list", "memory-remove", "memory-edit", "memory-search", "memory-export", "memory-restore", "memory-policy", "memory-policy-set", "memory-recommend", "memory-duplicates", "memory-consolidation-review"):
        m = sub.add_parser(action)
        m.add_argument("--id", required=True)
        if action in ("memory-add","memory-edit","memory-search","memory-list"):
            m.add_argument("--kind", choices=sorted(MEMORY_KINDS), required=action in ("memory-add","memory-edit"))
        if action in ("memory-remove","memory-edit"):
            m.add_argument("--memory", required=True)
        if action == "memory-add":
            m.add_argument("--expires-in-days", type=int)
        if action == "memory-edit":
            m.add_argument("--revision", type=int, required=True)
            retention = m.add_mutually_exclusive_group()
            retention.add_argument("--expires-in-days", type=int)
            retention.add_argument("--keep-indefinitely", action="store_true")
        if action == "memory-consolidation-review":
            m.add_argument("--select", action="append", nargs=2, required=True, metavar=("ID","REVISION"))
        if action == "memory-recommend":
            m.add_argument("--limit", type=int, default=4)
        if action == "memory-policy-set":
            m.add_argument("--kind", choices=sorted(MEMORY_KINDS), required=True)
            m.add_argument("--context", choices=("allow","deny"), required=True)
        if action == "memory-list":
            m.add_argument("--include-expired", action="store_true")
    a = p.parse_args(argv)
    try:
        if a.action == "chat" and a.resume and not (a.conversation or a.project_conversation):
            raise HistoryError("Resume requires an explicit conversation ID")
        if a.action == "chat" and ((a.private and (a.conversation or a.resume or a.use_memory)) or (a.use_memory and (a.conversation or a.resume))):
            raise HistoryError("Private or memory-assisted requests cannot use saved conversation history")
        if a.action == "chat" and a.stream and a.use_memory:
            raise HistoryError("Streaming does not yet support saved memory selection")
        if a.action=="chat":
            if a.stream_deadline_seconds is not None:
                if not a.stream or not 1 <= a.stream_deadline_seconds <= 300:
                    raise HistoryError("Streaming deadline requires --stream and 1–300 seconds")
            if a.web_search is not None:
                if not a.confirm_search or a.private or a.stream or a.resume or a.conversation or a.project_conversation or a.use_memory or a.project_item or a.project_source or a.project_instructions or a.model_alias not in (None,"default"):
                    raise HistoryError("Web search requires explicit consent, default model selection and an unsaved non-private request without attached context")
            elif a.confirm_search:
                raise HistoryError("Specify an explicit web search query")
            if a.context:
                if (a.web_search is not None or a.private or a.stream or a.resume or a.conversation or a.project_conversation or a.use_memory
                        or a.project_context or a.project_item or a.project_source or a.project_instructions or a.model_alias not in (None,"default")):
                    raise HistoryError("Context works only in an unsaved personal chat with the default model and nothing else attached")
            elif a.allow_context:
                raise HistoryError("--allow-context needs --context")
            if (a.project_item or a.project_source or a.project_instructions or a.project_conversation) and not a.project_context:
                raise HistoryError("Project selections require explicit project context")
            if a.project_context and (a.private or a.conversation or a.use_memory or (a.resume and not a.project_conversation)):
                raise HistoryError("Project context cannot use private mode, personal history or personal memory")
        store = AccountStore(a.state_dir)
        if a.action == "create":
            account = Account(a.id, a.name, a.endpoint, a.model)
            store.add(account)
            print(f"Created {account.id} ({account.name}); token variable: {account.token_variable}")
        elif a.action == "list":
            for account in store.list():
                print(f"{account.id}\t{account.name}")
        elif a.action == "reason":
            import json
            limits = ReasoningLimits(a.prompt_budget_bytes, a.intermediate_budget_bytes,
                                     a.final_budget_bytes)
            account = store.get(a.id)
            gateway = account.gateway(os.environ)
            raw = sys.stdin.buffer.read(MAX_QUESTION_BYTES + 1)
            if len(raw) > MAX_QUESTION_BYTES:
                raise GatewayError("Question exceeds size limit")

            def check_scope():
                if store.get(a.id) != account:
                    raise AccountError("Account changed; review current profile")

            try:
                result = reason(gateway, account.model, raw.decode("utf-8"),
                                effort=a.effort, check_scope=check_scope, limits=limits,
                                acceptance_seconds=a.acceptance_deadline_seconds,
                                include_receipt=a.execution_receipt,
                                shared_transport=a.shared_transport_deadline)
            except KeyboardInterrupt:
                print("GoreeCloud AI: Reasoning interrupted", file=sys.stderr)
                return 130
            print(json.dumps(result, ensure_ascii=True))
        elif a.action.startswith("mcp-tools-"):
            import json
            review=MCPToolReview(store)
            args=(a.id,a.project,a.agent,a.revision)
            if a.action=="mcp-tools-summary":
                print(json.dumps(review.summary(*args),ensure_ascii=True))
            elif a.action=="mcp-tools-forget":
                review.forget_review(*args,a.connection)
            elif a.action=="mcp-tools-status":
                print(json.dumps(review.status(*args,a.connection), ensure_ascii=True))
            else:
                raw=sys.stdin.buffer.read(MAX_MANIFEST_BYTES+1)
                result=(review.preview(*args,a.connection,raw) if a.action=="mcp-tools-preview"
                        else review.record(*args,a.connection,raw,expected_digest=a.expected_digest))
                print(json.dumps(result,ensure_ascii=True))
        elif a.action.startswith("mcp-"):
            import json
            profiles=MCPProfiles(store)
            if a.action=="mcp-list":
                print(json.dumps(profiles.inventory(a.id,a.project,a.agent,query=a.query,status=a.status),ensure_ascii=True))
            elif a.action=="mcp-show":
                print(json.dumps(profiles.show(a.id,a.project,a.agent,a.connection),ensure_ascii=True))
            elif a.action=="mcp-update":
                profiles.update(a.id,a.project,a.agent,a.revision,a.connection,label=a.label,endpoint=a.endpoint,purpose=a.purpose)
            elif a.action in ("mcp-disable","mcp-restore"):
                profiles.set_disabled(a.id,a.project,a.agent,a.revision,a.connection,disabled=a.action=="mcp-disable")
            elif a.action=="mcp-add-catalog":
                entry=library_entry(a.catalog_id)
                print(profiles.add(a.id,a.project,a.agent,a.revision,label=a.label or entry["name"],
                                   endpoint=a.endpoint,purpose=entry["purpose"],catalog_id=entry["id"]))
            elif a.action=="mcp-add":
                print(profiles.add(a.id,a.project,a.agent,a.revision,label=a.label,endpoint=a.endpoint,purpose=a.purpose))
            else:
                profiles.remove(a.id,a.project,a.agent,a.revision,a.connection)
        elif a.action.startswith("context-"):
            import json
            link = ContextLink(store)
            if a.action == "context-connect":
                print(json.dumps(link.connect(a.id, program=a.program, home=a.home, key_file=a.agent_key_file), ensure_ascii=True))
            elif a.action in ("context-on", "context-off"):
                link.switch(a.id, a.action == "context-on")
                print(json.dumps(link.status(a.id), ensure_ascii=True))
            elif a.action == "context-amount":
                link.allow(a.id, a.kb << 10)
                print(json.dumps(link.status(a.id), ensure_ascii=True))
            elif a.action == "context-status":
                print(json.dumps(link.status(a.id), ensure_ascii=True))
            elif a.action == "context-window":
                from .context_window import launch
                launch(store, a.id, os.environ, theme=a.theme)
            elif a.action == "context-log":
                print(json.dumps(link.records(a.id, a.limit), ensure_ascii=True))
            elif a.action == "context-log-clear":
                print(json.dumps({"deleted": link.clear(a.id)}))
            else:
                link.disconnect(a.id)
        elif a.action=="web-search":
            import json
            store.get(a.id)
            raw=sys.stdin.buffer.read(MAX_SEARCH_QUERY_BYTES+1)
            if len(raw)>MAX_SEARCH_QUERY_BYTES:
                raise HistoryError("Search query exceeds size limit")
            print(json.dumps(search_web(raw.decode("utf-8"),confirm=a.confirm_search),ensure_ascii=True))
        elif a.action == "message-blocks":
            import json
            store.get(a.id)
            raw = sys.stdin.buffer.read(MAX_RESPONSE_BYTES+1)
            if len(raw)>MAX_RESPONSE_BYTES:
                raise HistoryError("Chat message exceeds rendering limit")
            print(json.dumps({"blocks":message_blocks(raw.decode("utf-8"))},ensure_ascii=True))
        elif a.action in ("document-preview","project-document-import"):
            import json
            store.get(a.id)
            raw = sys.stdin.buffer.read(MAX_DOCUMENT_BYTES+1)
            if a.action == "document-preview":
                print(json.dumps(extract_document(a.filename,raw),ensure_ascii=True))
            else:
                print(DocumentSources(store).import_document(a.id,a.project,a.revision,
                      filename=a.filename,raw=raw,retain_original=a.retain_original))
        elif a.action == "project-chat-browser":
            from .conversation_browser import launch_browser
            launch_browser(store,a.id,a.project)
        elif a.action == "project-document-workspace":
            from .document_workspace import launch_workspace
            launch_workspace(store,a.id,a.project)
        elif a.action in ("project-document-edit-preview","project-document-revise","project-document-lineage",
                          "project-document-history","project-document-restore","project-document-export",
                          "project-document-original-status","project-document-original-export",
                          "project-document-editor","project-retrieve","project-rag-ask"):
            import json
            if a.action in ("project-document-edit-preview", "project-document-revise"):
                raw = sys.stdin.buffer.read(MAX_SOURCE_BYTES+1)
                if len(raw)>MAX_SOURCE_BYTES:
                    raise HistoryError("Source text exceeds size limit")
                documents = DocumentSources(store)
                body = raw.decode("utf-8")
                if a.action == "project-document-edit-preview":
                    print(json.dumps(documents.preview_edit(a.id,a.project,a.revision,a.source,body=body),ensure_ascii=True))
                else:
                    print(documents.revise_text(a.id,a.project,a.revision,a.source,body=body,expected_plan=a.expected_plan))
            elif a.action == "project-document-lineage":
                print(json.dumps(DocumentSources(store).lineage(a.id,a.project,a.source),ensure_ascii=True))
            elif a.action == "project-document-history":
                print(json.dumps(DocumentSources(store).version_history(a.id,a.project,a.revision,a.source),ensure_ascii=True))
            elif a.action == "project-document-restore":
                print(DocumentSources(store).restore_version(a.id,a.project,a.revision,a.source,a.ancestor,
                      expected_digest=a.expected_digest,confirm_restore=a.confirm_restore))
            elif a.action == "project-document-export":
                print(json.dumps(DocumentSources(store).export_text(a.id,a.project,a.revision,a.source,
                      expected_digest=a.expected_digest),ensure_ascii=True))
            elif a.action == "project-document-original-status":
                print(json.dumps(DocumentSources(store).original_status(a.id,a.project,a.revision,a.source),
                                 ensure_ascii=True))
            elif a.action == "project-document-original-export":
                print(json.dumps(DocumentSources(store).export_original(a.id,a.project,a.revision,a.source,
                      expected_digest=a.expected_digest),ensure_ascii=True))
            elif a.action == "project-document-editor":
                from .document_editor import launch
                launch(store,a.id,a.project,a.revision,a.source)
            else:
                raw = sys.stdin.buffer.read(MAX_QUERY_BYTES+1)
                if len(raw)>MAX_QUERY_BYTES:
                    raise HistoryError("Retrieval query exceeds size limit")
                query = raw.decode("utf-8")
                retrieval = ProjectRetrieval(store)
                result = (retrieval.retrieve(a.id,a.project,a.revision,query) if a.action=="project-retrieve"
                          else retrieval.answer(a.id,a.project,a.revision,query,env=os.environ,confirm_send=a.confirm_send))
                print(json.dumps(result,ensure_ascii=True))
        elif a.action.startswith("agent-"):
            import json
            agents = AgentProfiles(store)
            if a.action == "agent-list":
                print(json.dumps(agents.inventory(a.id,a.project),ensure_ascii=True))
            elif a.action == "agent-show":
                print(json.dumps(agents.read_agent(a.id,a.project,a.agent),ensure_ascii=True))
            elif a.action in ("agent-create","agent-update"):
                instructions = None
                if a.instructions_stdin:
                    raw = sys.stdin.buffer.read(MAX_AGENT_INSTRUCTIONS_BYTES+1)
                    if len(raw)>MAX_AGENT_INSTRUCTIONS_BYTES:
                        raise HistoryError("Agent instructions exceed size limit")
                    instructions = raw.decode("utf-8")
                if a.action == "agent-create":
                    print(agents.create_agent(a.id,a.project,a.revision,name=a.name,purpose=a.purpose,
                                              instructions=instructions or "",output_style=a.output_style or "balanced"))
                else:
                    agents.update_agent(a.id,a.project,a.agent,a.revision,a.agent_revision,name=a.name,
                                        purpose=a.purpose,instructions=instructions,output_style=a.output_style)
            else:
                agents.update_agent(a.id,a.project,a.agent,a.revision,a.agent_revision,
                                    archived=a.action=="agent-archive")
        elif a.action.startswith("settings-"):
            import json
            settings = SettingsRegistry(store)
            if a.action == "settings-show":
                print(json.dumps(settings.snapshot(a.id, a.project), ensure_ascii=True))
            elif a.action == "settings-search":
                print(json.dumps(settings.search(a.id, a.project, a.query), ensure_ascii=True))
            else:
                settings.set_theme(a.id, a.project, a.revision,
                                   a.theme if a.action == "settings-theme-set" else "system")
        elif a.action.startswith("project-"):
            import json
            projects=ProjectStore(store)
            if a.action=="project-chat-turn-show":
                result = ProjectChats(store).read_turn(
                    a.id, a.project, a.revision, a.project_conversation, a.conversation_revision, a.turn)
                print(json.dumps(result, ensure_ascii=True))
            elif a.action=="project-connection-add":
                print(ProjectConnections(store).add(a.id,a.project,a.revision,label=a.label,provider=a.provider,account_label=a.account_label))
            elif a.action=="project-connection-list":
                print(json.dumps(ProjectConnections(store).inventory(a.id,a.project),ensure_ascii=True))
            elif a.action=="project-connection-remove":
                ProjectConnections(store).remove(a.id,a.project,a.revision,a.connection)
            elif a.action=="project-source-add":
                raw=sys.stdin.buffer.read(MAX_SOURCE_BYTES+1)
                if len(raw)>MAX_SOURCE_BYTES:
                    raise HistoryError("Source text exceeds size limit")
                print(ProjectSources(store).add(a.id,a.project,a.revision,title=a.title,provenance=a.provenance,body=raw.decode("utf-8")))
            elif a.action=="project-source-list":
                print(json.dumps(ProjectSources(store).inventory(a.id,a.project),ensure_ascii=True))
            elif a.action=="project-source-search":
                raw=sys.stdin.buffer.read(MAX_SOURCE_QUERY_BYTES+1)
                if len(raw)>MAX_SOURCE_QUERY_BYTES:
                    raise HistoryError("Source search query exceeds size limit")
                print(json.dumps(ProjectSources(store).search(a.id,a.project,a.revision,raw.decode("utf-8"),limit=a.limit),ensure_ascii=True))
            elif a.action=="project-source-show":
                print(json.dumps(ProjectSources(store).read_source(a.id,a.project,a.source),ensure_ascii=True))
            elif a.action=="project-source-remove":
                ProjectSources(store).remove(a.id,a.project,a.revision,a.source)
            elif a.action == "project-chat-regenerate":
                print(ProjectChats(store).regenerate_chat(
                    a.id, a.project, a.revision, a.project_conversation,
                    a.conversation_revision, a.turn, resume=a.resume, env=os.environ))
            elif a.action == "project-chat-fork":
                print(ProjectChats(store).fork_chat(a.id, a.project, a.revision,
                      a.project_conversation, a.conversation_revision, a.through))
            elif a.action == "project-chat-lineage":
                print(json.dumps(ProjectChats(store).chat_lineage(
                      a.id, a.project, a.project_conversation), ensure_ascii=True))
            elif a.action=="project-chat-create":
                print(ProjectChats(store).create_chat(a.id,a.project,a.revision))
            elif a.action=="project-chat-list":
                print(json.dumps(ProjectChats(store).list_chats(a.id,a.project),ensure_ascii=True))
            elif a.action=="project-chat-share-copy":
                copy = ProjectChats(store).share_project_copy(
                    a.id,a.project,a.revision,a.project_conversation,a.conversation_revision,a.turn)
                print(render_chat_copy(copy, theme=SettingsRegistry(store).theme(a.id, a.project, a.revision)) if a.format == "html" else copy)
            elif a.action=="project-chat-show":
                revision,records=ProjectChats(store).read_chat(a.id,a.project,a.project_conversation)
                print(json.dumps({"revision":revision,"turns":records},ensure_ascii=True))
            elif a.action=="project-chat-search":
                raw = sys.stdin.buffer.read(MAX_CHAT_QUERY_BYTES + 3)
                query = raw.removesuffix(b"\n").removesuffix(b"\r") if raw.endswith(b"\n") else raw
                if len(query) > MAX_CHAT_QUERY_BYTES:
                    raise HistoryError("Project conversation search query exceeds size limit")
                result = ProjectChats(store).search_chats(
                    a.id, a.project, a.revision, query.decode("utf-8"), limit=a.limit)
                print(json.dumps(result, ensure_ascii=True))
            elif a.action=="project-create":
                print(projects.create(a.id,a.name))
            elif a.action=="project-list":
                print(json.dumps(projects.list(a.id),ensure_ascii=True))
            elif a.action=="project-show":
                print(json.dumps(projects.read(a.id,a.project),ensure_ascii=True))
            elif a.action=="project-rename":
                projects.rename(a.id,a.project,a.revision,a.name)
            elif a.action=="project-copy-prompt":
                print(projects.copy_prompt(a.id,a.project,a.revision,a.prompt_id,a.source_revision))
            elif a.action=="project-copy-chat":
                print(projects.copy_chat(a.id,a.project,a.revision,a.conversation,a.source_revision,a.turn,a.name))
            elif a.action == "project-model-show":
                print(json.dumps(ProjectModels(store).settings(a.id, a.project), ensure_ascii=True))
            elif a.action == "project-model-set":
                ProjectModels(store).set_model(a.id, a.project, a.revision, a.model, streaming=a.streaming)
            elif a.action == "project-model-clear":
                ProjectModels(store).clear_model(a.id, a.project, a.revision)
            elif a.action=="project-appearance-show":
                print(json.dumps(projects.appearance(a.id,a.project),ensure_ascii=True))
            elif a.action=="project-appearance-set":
                projects.set_appearance(a.id,a.project,a.revision,description=a.description,glyph=a.glyph,color=a.color)
            elif a.action=="project-appearance-reset":
                projects.set_appearance(a.id,a.project,a.revision,description="",glyph=DEFAULT_PROJECT_GLYPH,color=DEFAULT_PROJECT_COLOR)
            elif a.action=="project-instructions-show":
                print(json.dumps(projects.instructions(a.id,a.project),ensure_ascii=True))
            elif a.action in ("project-instructions-set","project-instructions-clear"):
                body=""
                if a.action=="project-instructions-set":
                    raw=sys.stdin.buffer.read(MAX_INSTRUCTION_BYTES+1)
                    if len(raw)>MAX_INSTRUCTION_BYTES or not raw.strip():
                        raise HistoryError("Invalid project instruction input")
                    body=raw.decode("utf-8")
                projects.set_instructions(a.id,a.project,a.revision,body)
            elif a.action=="project-item-show":
                print(json.dumps(projects.read_item(a.id,a.project,a.item),ensure_ascii=True))
            else:
                projects.remove_item(a.id,a.project,a.revision,a.item)
        elif a.action.startswith("prompt-"):
            import json
            library=PromptLibrary(store)
            if a.action in ("prompt-add","prompt-edit","prompt-import"):
                limit=MAX_COPY_BYTES if a.action=="prompt-import" else MAX_PROMPT_BYTES
                raw=sys.stdin.buffer.read(limit+1)
                if len(raw)>limit:
                    raise HistoryError("Prompt input exceeds limit")
                if a.action=="prompt-import":
                    print(library.import_copy(a.id,raw))
                elif a.action=="prompt-add":
                    print(library.add(a.id,a.title,raw.decode("utf-8")))
                else:
                    library.edit(a.id,a.prompt_id,a.revision,a.title,raw.decode("utf-8"))
            elif a.action=="prompt-organize":
                library.organize(a.id,a.prompt_id,a.revision,collection=a.collection,tags=a.tag,favorite=a.favorite)
            elif a.action=="prompt-browse":
                query=""
                if a.search:
                    raw=sys.stdin.buffer.read(1025)
                    if len(raw)>1024:
                        raise HistoryError("Prompt query exceeds size limit")
                    query=raw.decode("utf-8").removesuffix("\n").removesuffix("\r")
                    if not query.strip():
                        raise HistoryError("Prompt query cannot be blank")
                print(json.dumps(library.browse(a.id,query=query,collection=a.collection,tag=a.tag,favorites_only=a.favorites),ensure_ascii=True))
            elif a.action=="prompt-list":
                print(json.dumps(library.list(a.id),ensure_ascii=True))
            elif a.action=="prompt-show":
                print(json.dumps(library.get(a.id,a.prompt_id),ensure_ascii=True))
            elif a.action=="prompt-export":
                print(library.export(a.id,a.prompt_id,a.revision))
            else:
                library.remove(a.id,a.prompt_id,a.revision)
        elif a.action.startswith("model-"):
            catalog=ModelCatalog(store)
            if a.action=="model-add":
                catalog.add(a.id,a.alias,a.model,streaming=a.streaming)
            elif a.action=="model-list":
                import json
                print(json.dumps(catalog.list(a.id),ensure_ascii=True))
            else:
                catalog.remove(a.id,a.alias)
        elif a.action.startswith("memory-"):
            memory = MemoryStore(store)
            if a.action in ("memory-add", "memory-edit", "memory-search"):
                limit = 256 if a.action == "memory-search" else 4096
                raw = sys.stdin.buffer.read(limit+1)
                if len(raw)>limit:
                    raise HistoryError("Memory input exceeds development size limit")
                content = raw.decode("utf-8")
                if a.action == "memory-add":
                    print(memory.add(a.id, a.kind, content, expires_in_days=a.expires_in_days))
                elif a.action == "memory-edit":
                    memory.edit(a.id, a.memory, a.revision, a.kind, content, expires_in_days=a.expires_in_days, keep_indefinitely=a.keep_indefinitely)
                else:
                    import json
                    print(json.dumps(memory.search(a.id, content, kind=a.kind), ensure_ascii=True))
            elif a.action == "memory-consolidation-review":
                import json
                try:
                    selections=[(identifier,int(revision)) for identifier,revision in a.select]
                except ValueError:
                    raise HistoryError("Invalid memory revision") from None
                print(json.dumps(memory.consolidation_review(a.id,selections),ensure_ascii=True))
            elif a.action == "memory-duplicates":
                import json
                print(json.dumps(memory.duplicates(a.id),ensure_ascii=True))
            elif a.action == "memory-recommend":
                import json
                raw=sys.stdin.buffer.read(257)
                if len(raw)>256:
                    raise HistoryError("Memory recommendation query exceeds size limit")
                print(json.dumps(memory.recommend(a.id,raw.decode("utf-8"),limit=a.limit),ensure_ascii=True))
            elif a.action == "memory-policy":
                import json
                print(json.dumps(memory.context_policy(a.id), ensure_ascii=True))
            elif a.action == "memory-policy-set":
                memory.set_context_policy(a.id,a.kind,a.context=="allow")
            elif a.action == "memory-export":
                print(memory.export(a.id))
            elif a.action == "memory-restore":
                raw = sys.stdin.buffer.read(MAX_SNAPSHOT_BYTES+1)
                print(memory.restore(a.id,raw))
            elif a.action == "memory-list":
                import json
                print(json.dumps(memory.list(a.id, kind=a.kind, include_expired=a.include_expired), ensure_ascii=True))
            else:
                memory.remove(a.id, a.memory)
        elif a.action.startswith("history-"):
            history = HistoryStore(store)
            if a.action == "history-create":
                print(history.create(a.id))
            elif a.action == "history-list":
                for identifier, revision in history.list(a.id):
                    print(f"{identifier}\t{revision}")
            elif a.action == "history-fork":
                print(history.fork(a.id, a.conversation, a.through))
            elif a.action == "history-import-copy":
                print(history.import_chat_copy(a.id,sys.stdin.buffer.read(MAX_EXPORT_BYTES+1)))
            elif a.action == "history-share-copy":
                copy = history.share_copy(a.id,a.conversation,a.revision,a.turn)
                print(render_chat_copy(copy, theme=SettingsRegistry(store).theme(a.id)) if a.format == "html" else copy)
            elif a.action == "history-export":
                print(history.export(a.id, a.conversation, include_models=a.include_models))
            else:
                import json
                revision, turns = history.read_records(a.id,a.conversation) if a.include_models else history.read(a.id,a.conversation)
                print(json.dumps({"revision": revision, "turns": turns}, ensure_ascii=True))
        else:
            account = store.get(a.id)
            project_model = False
            model_alias = a.model_alias or "default"
            if a.project_context:
                project, rev = a.project_context
                try:
                    project_revision = int(rev)
                except ValueError:
                    raise HistoryError("Invalid project revision") from None
                preference = ProjectModels(store).settings(a.id, project, project_revision)
                project_model = preference["model"] is not None
                if project_model:
                    if a.model_alias is not None:
                        raise HistoryError("Configured project model cannot use a profile model alias")
                    if a.stream and not preference["streaming_declared"]:
                        raise HistoryError("Configured project model has no streaming declaration")
                    model = preference["model"]
                    model_alias = "project-default"
            if not project_model:
                model = account.model if a.model_alias in (None,"default") else ModelCatalog(store).resolve(a.id,a.model_alias,streaming=a.stream)
            gateway = account.gateway(os.environ)
            history = HistoryStore(store) if a.conversation else None
            if history is not None:
                revision, turns = history.read(a.id, a.conversation, limit=MAX_CONTEXT_TURNS if a.resume else 0)
            project_chats = ProjectChats(store) if a.project_conversation else None
            if project_chats is not None:
                project,rev=a.project_context
                chat_revision,records=project_chats.read_chat(a.id,project,a.project_conversation,limit=MAX_CONTEXT_TURNS if a.resume else 0)
                turns=[(r["user"],r["assistant"]) for r in records]
            raw = sys.stdin.buffer.read(MAX_PROMPT_BYTES + 1)
            if len(raw) > MAX_PROMPT_BYTES:
                raise GatewayError("Prompt exceeds size limit")
            prompt = original_prompt = raw.decode("utf-8")
            source_refs=[]
            if a.project_context:
                if a.project_item or a.project_source or a.project_instructions or (project_chats is None and not project_model and a.web_search is None):
                    context=ProjectStore(store).select_context(a.id,project,project_revision,a.project_item,include_instructions=a.project_instructions,sources=a.project_source)
                    source_refs=[{"id":r["copy"]["id"],"sha256":r["copy"]["sha256"]} for r in context["references"] if r["kind"]=="source"]
                    prompt=build_project_prompt(prompt,context)
                elif ProjectStore(store).read(a.id,project)["revision"]!=project_revision:
                    raise HistoryError("Project changed; review current revision")
            if a.web_search is not None:
                import json
                if not prompt.strip():
                    raise HistoryError("A nonempty chat prompt is required")
                evidence=search_web(a.web_search,confirm=a.confirm_search)
                if a.project_context:
                    if ProjectModels(store).settings(a.id,project,project_revision)!=preference:
                        raise HistoryError("Project changed; review current revision")
                if store.get(a.id)!=account:
                    raise HistoryError("Account changed; review current profile")
                answer=gateway.chat(model,search_prompt(prompt,evidence))
                if store.get(a.id)!=account:
                    raise HistoryError("Account changed; review current profile")
                if a.project_context and ProjectModels(store).settings(a.id,project,project_revision)!=preference:
                    raise HistoryError("Project changed; review current revision")
                print(json.dumps({"answer":answer,"search":evidence,"requested_model":model},ensure_ascii=True))
                return 0
            if a.context:
                question = Question(store, a.id, os.environ)
                question.prepare(prompt)
                try:
                    allowed = a.allow_context or ask_yes(question.describe(), "Send it for this one question?")
                except HistoryError:
                    question.fail()
                    raise
                if not allowed:
                    question.decline()
                    raise HistoryError("Not sent; the model was not asked")
                print(readable(question.send()))
                print(f"Context record {question.number}: {len(question.items)} item(s) were sent to the model.", file=sys.stderr)
                if question.rules_left_out:
                    print(left_out(question.rules_left_out, sent=True), file=sys.stderr)
                return 0
            def save_project(answer):
                project_chats.append_chat(a.id,project,project_revision,a.project_conversation,chat_revision,original_prompt,answer,items=a.project_item,include_instructions=a.project_instructions,sources=source_refs,requested_model=model,model_alias=model_alias,project_model=project_model)
            if a.stream:
                from contextlib import closing
                fragments = []
                bounded = a.stream_deadline_seconds is not None

                def check_stream_scope():
                    if store.get(a.id) != account:
                        raise HistoryError("Account changed; review current profile")
                    if a.model_alias not in (None, "default"):
                        if ModelCatalog(store).resolve(a.id, a.model_alias, streaming=True) != model:
                            raise HistoryError("Model selection changed; review current profile")
                    if a.project_context:
                        if ProjectModels(store).settings(a.id, project, project_revision) != preference:
                            raise HistoryError("Project model selection changed; review current revision")
                        if project_chats is not None:
                            current, _ = project_chats.read_chat(a.id, project, a.project_conversation, limit=0)
                            if current != chat_revision:
                                raise HistoryError("Project conversation changed; no turn saved")

                if bounded:
                    check_stream_scope()
                    stream = gateway.stream_chat_with_history_and_deadline(
                        model, prompt, turns if a.resume else (), seconds=a.stream_deadline_seconds)
                else:
                    stream = gateway.stream_chat_with_history(model,prompt,turns) if a.resume else gateway.stream_chat(model,prompt)
                try:
                    with closing(stream) as chunks:
                        for chunk in chunks:
                            if bounded:
                                check_stream_scope()
                            if history is not None or project_chats is not None:
                                fragments.append(chunk)
                            print("".join(c if c in "\n\t" or c.isprintable() else "\\u%04x" % ord(c) for c in chunk),end="",flush=True)
                    if bounded:
                        check_stream_scope()
                except KeyboardInterrupt:
                    if not bounded:
                        raise
                    print("GoreeCloud AI: Stream interrupted; no turn saved", file=sys.stderr)
                    return 130
                if history is not None:
                    history.append(a.id,a.conversation,revision,prompt,"".join(fragments),requested_model=model,model_alias=a.model_alias or "default")
                if project_chats is not None:
                    save_project("".join(fragments))
                print()
                return 0
            if a.use_memory:
                try:
                    selections = [(identifier,int(revision)) for identifier,revision in a.use_memory]
                except ValueError:
                    raise HistoryError("Invalid memory revision") from None
                records = MemoryStore(store).select_context(a.id,selections)
                answer = gateway.chat(model,build_context_prompt(prompt,records))
            else:
                answer = gateway.chat_with_history(model, prompt, turns) if a.resume else gateway.chat(model, prompt)
            if history is not None:
                history.append(a.id, a.conversation, revision, prompt, answer, requested_model=model, model_alias=a.model_alias or "default")
            if project_chats is not None:
                save_project(answer)
            print("".join(c if c in "\n\t" or c.isprintable() else "\\u%04x" % ord(c) for c in answer))
        return 0
    except (AccountError, GatewayError, HistoryError, UnicodeError) as exc:
        print("GoreeCloud AI: " + (str(exc) if not isinstance(exc, UnicodeError) else "Invalid input encoding"), file=sys.stderr)
        return 1
