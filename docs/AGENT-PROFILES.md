# Agent profiles

The owner-local agent profile foundation uses one validated configuration for
simple and advanced setup. This is a persistent definition, not a running
agent, authenticated tenant, or grant of execution authority.

## Guided setup and lifecycle

Use the accounts CLI with an explicit private state directory and profile:

- agent-list [--project ID]
- agent-create --revision N --name NAME --purpose TEXT [--project ID]
- agent-show --agent ID [--project ID]
- agent-update --agent ID --revision N --agent-revision N [--project ID]
- agent-archive / agent-restore --agent ID --revision N --agent-revision N [--project ID]

Optional creation and update controls: --output-style concise|balanced|detailed
and --instructions-stdin. The default style is balanced; instructions default
to empty. An update changes only supplied fields. Empty explicit stdin clears
instructions. The name and purpose are required at creation. Names are bounded,
purpose is limited to 1024 UTF-8 bytes, and instructions to 4096 bytes.
Control characters other than newline and tab in text are rejected.

Read the current scope revision using agent-list; mutations also require the
reviewed agent revision for existing profiles. The personal collection has an
independent revision, while project definitions use the existing workspace
revision. All writes are atomic and scoped. There are at most 32 profiles per
scope including archived profiles. Archive is reversible and retains the
definition; there is no destructive delete or scope transfer in this slice.

List output contains identifiers, names, revisions and lifecycle states only.
Show includes the requested definition and a current model preview sourced
from the owning project preference or personal account default. It is not
a provider qualification or pinned execution admission. The structured
settings registry includes the actual active profile count for each scope.
It does not duplicate agent settings or include instructions.

## Security and next steps

Profiles never grant tools, credentials, remote access, model invocation,
context retrieval, scheduled runs or external writes. Stored instructions and
output style are configuration only until the runner is implemented. No
project or personal context is automatically attached. All profiles report
empty capabilities and execution_available false. No automatic inheritance of
authority from projects, accounts, templates, or other agents.

Next implement explicit reviewed, bounded text-only execution using existing
qualified local transport, isolated task state, and independently tested
cancellation, concurrency limits, and conflict handling. Remote administration
requires separate supervised authorization and verified provider contracts.
Native settings and guided graphical creation, global configuration,
per-agent model selection, sync, retention, authenticated isolation and MIPS
qualification remain outstanding. Existing private OS-owned SQLite storage is
not encrypted tenant storage. Preserve additive tables on a reviewed rollback.
