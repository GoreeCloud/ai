# Agent, settings, service integration and sharing direction

Founder requirements received December 15, 2026 CST. This describes product requirements and proposed engineering contracts, not operational integrations.

## Agent setup and lifecycle

Provide a guided create-agent experience: name, purpose, project or personal scope, model, reviewed instructions and explicit capabilities. Start with no device access or external write grants. Offer optional advanced controls for model preferences, context/memory selection, budgets, scheduling, output format, retention, cancellation and activity history. Keep basic and advanced views on the same typed settings model; show the resolved effective value and provenance for each configurable preference. No automatic tool authorization from a prompt, imported template, agent output or parent agent.

Allow concurrent independent agents for authorized text and analysis workloads, with a bounded per-account/project scheduler, visible state, explicit input handoff, isolation, aggregate resource limits, cancellation and clear partial failures. Serialize conflicting operations. Keep remote-device administration user-supervised, with separate verified device enrollment, explicit operation review and a visible audit history; no unattended general-purpose remote command execution. Establish real provider contracts, permission checks and synthetic tests before exposing provider actions. No automatic device discovery beyond the owner's enrolled inventory, implicit tool grant or permission inheritance.

## Settings information architecture

Provide one consistent searchable settings experience. Top-level groups: General and appearance; account and identity; models and inference; chats and sharing; projects; memory and knowledge; agents; integrations and devices; privacy and security; storage, sync and recovery; notifications; accessibility; advanced diagnostics and developer settings. Every field has a typed value, explicit scope, validation, documented default, description, and reset semantics. Account, project and agent preferences are distinct; a user sees where a value is stored, whether inherited and whether editable. Independent project instructions, source inventory, connections, memory, appearance and model settings remain independently scoped. No implicit copying of credentials or authority. Use progressive disclosure and accessible controls, not separate conflicting preference stores.

## Service integration boundaries

GoreeCloud AI must support both existing Remote Desktop Commander and the first-party GoreeCloud Remote Commander (canonical Commander project). Present providers consistently and preserve separate enrollment, permissions, availability, user supervision and revocation. Use Mobile Commander as the owner of applicable mobile-agent capabilities. Do not treat the current engineering MCP connection as a product credential. Commander is currently planning-stage; no live first-party endpoint is assumed.

Prefer qualified Nexus API capability descriptors and Mesh transport where applicable, with owner-service authorization. Existing Nexus API read profiles are experimental and integrated in Mesh source, not qualified production endpoints. Do not invent endpoint contracts. Nexus Agent Protocol is a separate prospective inter-agent contract. Direct owner-service access remains possible under qualified contracts. Use Identity for authenticated accounts and membership, GoreeCloud UI for native accessible experiences, Open Sync for eligible application state, Wardveil and GoreeShield for security and privacy. Vault/Keyring may own eligible credential custody, Notify delivery, Link guest-link routing if qualified, and Drive/Artifacts approved share storage. Verify each dependency independently before claiming support.

## Guest sharing

Offer selected-turn or whole-conversation review and explicit snapshot sharing. Guest recipients should see a responsive, branded, accessible browser view without an AI account. Initial implementation is a passive downloadable HTML snapshot, escaped message text, no script, external resource, source metadata, account/project identifiers, model metadata or automatic delivery. Existing JSON copy remains the importable interchange format. Sender must review included text; copies cannot be revoked.

A later hosted guest viewer requires explicit opt-in publication, recipient access choices, expiration, revocation, minimized logs, no search indexing, preview/redaction, independent storage and server-side authorization. Use qualified services rather than introducing unauthenticated general chat endpoints. Never expose private chats by default. Link lifecycle cannot retract previously saved copies. Full rich Markdown, attachments and artifacts require separate safe rendering and consent qualification. No production host or guest links created by this change.

## Acceptance gates

- Easy setup and advanced settings use the same validated model and scopes.
- Parallel benign agent tasks are isolated, bounded, observable and cancellable.
- Remote provider actions are explicitly supervised, independently authorized, and tested on approved fixtures.
- Settings are searchable, accessible, scope-aware, portable and resettable.
- Guest browser views preserve only selected content, do not execute message content or automatically contact outside services, and are tested without recipient login.
- Hosted sharing must pass lifecycle, unauthorized access, revocation, retention, rendering and privacy tests.
- Exact protected revision and all applicable six MIPS integrations required for release qualification.

Current implementation: local HTML export merged; typed settings registry and independent sharing themes merged. See [structured settings](SETTINGS.md). [Persistent agent profiles](AGENT-PROFILES.md) are a development candidate; agent runner, settings UI, provider adapters and hosted links remain planned.
