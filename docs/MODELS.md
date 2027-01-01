# Profile model catalog

Development-only owner-local model metadata. Each existing account retains its configured default model and numeric loopback endpoint. Register up to 16 additional aliases per profile; alias "default" is reserved. Catalog records contain alias, model ID and operator-declared streaming support, stored transactionally in the existing private SQLite state database. No credential values in model records. Explicit selection changes only the request model ID, never endpoint, profile or token. Unknown aliases fail; no automatic fallback. Alias removal does not delete weights or change provider configuration.

Alternate aliases support both explicit saved conversations and unsaved requests, including private mode; streaming requires the alias's explicit streaming declaration. The original default model retains existing behavior, including saved conversation streaming. Operator declarations are not verified provider capabilities. Explicit selection is sampled at request initiation; removing an alias is not in-flight revocation. No automatic routing, model discovery, artifact installation, model admission, authenticated isolation, provider retention guarantees or production deployment. Catalog metadata may remain in local SQLite deleted pages or backups. Private request mode does not delete existing profile metadata.

## CLI
Run from the development source checkout with the existing qualified Python environment:
- `python3 -m goreecloud_ai accounts --state-dir <absolute-private-state-dir> model-add --id personal --alias small --model <provider-model-id> --streaming`
- `python3 -m goreecloud_ai accounts --state-dir <absolute-private-state-dir> model-list --id personal`
- `python3 -m goreecloud_ai accounts --state-dir <absolute-private-state-dir> chat --id personal --model-alias small --private --stream` (prompt via stdin; requires existing profile token).
- `python3 -m goreecloud_ai accounts --state-dir <absolute-private-state-dir> model-remove --id personal --alias small`

Examples use placeholders; tests use disposable synthetic profiles. Actual provider verification remains outstanding. Saved turns record the requested model ID and alias, not proof of the actual provider or weights. Historical turns without metadata remain unknown. Alias changes or removal do not rewrite historical provenance.

## Paid models have limits, local models do not

Founder direction, 2026-12-24: limits on the length, time and cost of an answer are for paid models only.

| | Paid models, through OpenRouter | Local models |
| --- | --- | --- |
| Length of one answer | A token limit, because every token costs money | None. Only 1 MiB of text for memory, about 250,000 tokens |
| Time for one answer | A limit | None, unless the person sets one. Stop works at once |
| Price limits and the daily limit | Apply | Do not apply. A local answer costs nothing and does not count as spending |

This holds for every client. When an app with a daily limit can use local models, reaching that limit must not
stop them. Limits that protect privacy, memory or the computer still apply to both. The connected Android app
cannot use local models yet, so today its limits only ever meet paid ones.
