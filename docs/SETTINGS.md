# Structured settings registry

The owner-local registry provides a machine-readable, scope-specific settings
snapshot and search for future native and web clients. It does not introduce
a second copy of existing model, project appearance or memory-policy state.

## Commands

Use the existing accounts CLI with explicit private state directory and profile:

- settings-show [--project ID]
- settings-search --query TEXT [--project ID]
- settings-theme-set --revision N --theme system|light|dark [--project ID]
- settings-theme-reset --revision N [--project ID]

Read the current revision before changing a theme. Account presentation has its
own revision; project settings use the shared workspace revision. Every
successful theme set/reset advances its revision. A stale or wrong-scope
request changes nothing. A new account or project starts with system theme,
independently of other profiles or workspaces.

The v1 snapshot contains ordered categories, availability flags and typed
fields with key, category, label, configured value, effective value, default,
source, command, reset and choices metadata. Categories without exposed fields
are unavailable; they are not claims of implemented features. Search matches
keys, labels, descriptions and category names, not private values.

Existing owner commands remain authoritative for model, memory and appearance
changes. Related appearance or model fields may require a grouped update/reset
using their owning command. Account presentation revision does not version
the account profile file or memory policies; this is explicit in revision_domain.
Model fallback is described, not an implicit permission grant. Account memory
policies are not presented as project preferences. No credentials, endpoints,
instruction bodies or source content are included.

HTML sharing uses the current reviewed project theme or the account's
independent personal theme. The theme changes CSS color-scheme only, not the
sharing format or included turns. JSON remains unchanged and the default.
No arbitrary CSS, remote resources, authority grants or publication.

Future work: global and agent scopes, additional owner-backed fields,
native settings interface, accessibility acceptance, sync/recovery and
qualified MIPS. The current registry is owner-local, not authenticated
tenant isolation or a complete settings inventory. Retain additive
presentation tables on a reviewed source rollback.
