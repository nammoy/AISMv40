# AISMv4 Phase 2: Database-Driven Agent Framework

Status: **design, approved for Phase 2** (2026-12-01). R.12 is deferred until after this work.

## 1. Goal

Today every agent is hand-built in Kotlin: intents live in `IntentSchema`, matching terms in
`RuleRouter`, the Nano prompt in `PromptTemplates`, the vault reads and answer logic in
`HealthcareAgent`, and the agent list in `DefaultHandlerRegistry`. Adding Banking, Retail and
Insurance (Phase 2) the same way would mean editing all of these four more times.

Phase 2 replaces that with **one generic engine driven by registry tables**. A new agent (Banking,
Retail, Insurance now; Travel, Tax or Investment later) is added by registering rows:

- the agent, its intents, and example phrases / matching terms;
- the tools it may use, its prompts and its workflows;
- any extra business rules.

Kotlin code is needed only for **new tools** (a new vault query, a new local action, a new vendor
call) and **new slot types**. The router, orchestrator, policy core and chat screen do not change.

## 2. Principles

1. **Security invariants stay in code.** The rules that make AI-ShieldMe safe are compiled Kotlin and
   cannot be changed by any table row: nothing leaves the device while outbound is disabled; sharing
   requires an ACTIVE connection and a consent row; RESTRICTED data always needs ASK_USER; every
   answer passes `PolicyGate` and gets exactly one `ai_request_log` row; vendor/OCR/user text is
   data, never instructions. Database `policy_rules` can only **tighten** a decision, never loosen it.
2. **Configuration is not user data.** Registry tables describe the app. They ship inside the APK,
   are versioned with the code, and are reviewed in pull requests. User data (consent, conversations,
   execution history) stays in the encrypted vault.
3. **Tools are code; the database only describes them.** A `tool_registry` row names a compiled
   Kotlin `AgentTool` by key and declares what it reads and whether it has side effects. A row with
   no matching implementation (or an implementation with no row) is a startup validation error.
4. **No duplicates of existing tables.** `user_consent` is the existing `consent_rule`;
   `execution_log` complements `ai_request_log` (policy audit) rather than replacing it.
5. **Each step keeps today's behaviour.** Every migration step ends with the existing tests passing
   unchanged (router accuracy 104/104, `HealthcareAgentTest`, `Phase1ExitDeviceTest`).

## 3. Where each table lives

| Table | Database | Notes |
|---|---|---|
| `agent_registry` | Agent config | |
| `intent_registry` | Agent config | replaces `IntentSchema` |
| `intent_examples` | Agent config | replaces the `RuleRouter` term lists and the Nano few-shot examples |
| `tool_registry` | Agent config | describes compiled `AgentTool`s |
| `agent_tool_mapping` | Agent config | |
| `prompt_templates` | Agent config | replaces `PromptTemplates` text |
| `workflow_steps` | Agent config | the Phase 2 "workflow DSL" (task 2.5) |
| `policy_rules` | Agent config | tighten-only business rules |
| `user_consent` | **Vault** | = existing `consent_rule`, plus one column |
| `conversation_history` | **Vault** | new |
| `execution_log` | **Vault** | new; linked to `ai_request_log` |

### 3.1 Agent config database (`agent_config.db`)

- Separate Room database `AgentConfigDatabase`, **not** part of the vault and not encrypted (it holds
  no personal data). Excluded from backup like the rest of app data.
- **Source of truth:** reviewable JSON seed files in `app/src/main/assets/agent_config/`
  (`agents/healthcare.json`, `agents/banking.json`, …, `vocabularies.json`, `prompts/*.json`).
  Each file carries a `config_version`.
- **Loading:** `AgentConfigSeeder` rebuilds the database in one transaction on first launch and
  whenever the bundled `config_version` **or a SHA-256 of the seed files' content** differs from the
  stored one (so an edited file is picked up even if the version wasn't bumped). Both are kept in a
  small `config_meta` table. Because it is fully rebuilt from the APK, it needs no migrations and
  on-device edits do not survive an update. A failed rebuild leaves the previous configuration.
- **Read-only at runtime:** DAOs expose queries only; the seeder is the only writer.
- **Shared vocabularies:** a seed file may reference `@APPOINTMENT`; the seeder expands it from
  `vocabularies.json` before inserting, so the JSON stays DRY and the table stays flat.
- **Validation** (`AgentCatalogValidator`, run after seeding and in a unit test over the real seed):
  foreign keys resolve; every slot key exists in the `Slot` enum; every data-category code exists in
  `DataCategory`; every enabled tool has a bound implementation and vice versa; prompt placeholders
  are known; a `read_only` intent's workflow contains no tool with side effects; workflow step
  numbers are contiguous and every `GOTO` target exists. An invalid agent is disabled and reported in
  Agent Lab; the app does not crash.
- At runtime the engine reads an immutable in-memory snapshot, `AgentCatalog`, built once from the
  database, so routing never waits on disk.

### 3.2 Vault changes (AppDatabase v7 → v8, auto-migration)

Small, additive; existing data untouched.

## 4. Table designs

Types are SQLite affinities; `JSON` means TEXT holding JSON validated by the seeder.

### 4.1 `agent_registry`

| Column | Type | Notes |
|---|---|---|
| `agent_code` | TEXT PK | `HEALTHCARE`, `BANKING`, `RETAIL`, `INSURANCE`, later `TRAVEL` … |
| `display_name` | TEXT | shown in chat and Agent Lab |
| `description` | TEXT | used in the router prompt |
| `vault_domains` | JSON | `VaultDomain`s this agent may ever touch (outer bound for policy) |
| `handler_key` | TEXT NULL | null = generic engine; otherwise a Kotlin `TaskHandler` escape hatch |
| `enabled` | INTEGER | 0/1 |
| `sort_order` | INTEGER | |

### 4.2 `intent_registry`

| Column | Type | Notes |
|---|---|---|
| `intent_code` | TEXT PK | `BANKING.SPENDING_SUMMARY` |
| `agent_code` | TEXT FK | |
| `name` | TEXT | `SPENDING_SUMMARY` (what `Route.intent` carries today) |
| `description` | TEXT | meaning given to Nano |
| `slots` | JSON | slot keys, e.g. `["time_range"]`; must exist in the `Slot` enum |
| `read_only` | INTEGER | read-only intents may not reach side-effecting tools |
| `workflow_code` | TEXT | which `workflow_steps` run this intent |
| `enabled` | INTEGER | |

### 4.3 `intent_examples`

One table for both deterministic matching and model examples.

| Column | Type | Notes |
|---|---|---|
| `example_id` | INTEGER PK | assigned in seed-file order, which is also the order in the prompt |
| `intent_code` | TEXT FK NULL | null only for a `FEW_SHOT` example whose answer is UNKNOWN |
| `kind` | TEXT | `TERM_ALL`, `TERM_ANY`, `TERM_NONE` (rule router) or `FEW_SHOT` (Nano prompt) |
| `group_no` | INTEGER | for `TERM_ALL`: terms in the same group are alternatives; every group must match |
| `text` | TEXT | a term (`appointment*`, `see the doctor`) or a full example phrase |
| `expected_slots` | JSON NULL | for `FEW_SHOT`: the slots the example should produce |
| `confidence` | REAL NULL | for `FEW_SHOT`: the confidence shown in the example answer |

`RuleRouter` builds its `Rule`s from the `TERM_*` rows with the same scoring and confidence as today.
`PromptTemplates` takes its intent list and worked examples from `intent_registry` + `FEW_SHOT` rows.
**Test phrases are not stored here.** They stay in `src/sharedTest` (`RouterPhraseSet`, hard set), so
the evaluation set is never shipped and is kept separate from the examples, as it is today.

### 4.4 `tool_registry`

| Column | Type | Notes |
|---|---|---|
| `tool_code` | TEXT PK | `vault.health.appointments`, `vault.banking.transactions`, `local.notify.schedule`, `vendor.insurance.eligibility` |
| `kind` | TEXT | `VAULT_READ`, `VAULT_WRITE`, `LOCAL_ACTION`, `VENDOR_REQUEST`, `LLM` |
| `description` | TEXT | |
| `vault_domain` | TEXT NULL | |
| `data_categories` | JSON | `DataCategory` codes the tool reads or sends; used to build `DataNeeds` |
| `side_effect` | TEXT | `NONE`, `LOCAL`, `OUTBOUND` |
| `requires_approval` | INTEGER | forced to 1 for `OUTBOUND` by the validator |
| `input_schema` / `output_schema` | JSON | argument and result shape; checked at each call |
| `impl_key` | TEXT | Hilt `@IntoMap @StringKey` key of the Kotlin `AgentTool` |
| `enabled` | INTEGER | |

```kotlin
interface AgentTool {
    val key: String
    /** Reads only categories in scope.consent.allowed; throws if asked for anything else. */
    suspend fun invoke(scope: ToolScope, args: JsonObject): ToolResult
}
```

### 4.5 `agent_tool_mapping`

| Column | Type | Notes |
|---|---|---|
| `agent_code` | TEXT FK | PK (agent_code, tool_code) |
| `tool_code` | TEXT FK | |
| `allowed_purposes` | JSON | `LOCAL_ANSWER`, `SHARE_WITH_VENDOR` |
| `max_calls_per_task` | INTEGER | guards loops |

A workflow step may call only tools mapped to its agent; the runner checks this before every call.

### 4.6 `prompt_templates`

| Column | Type | Notes |
|---|---|---|
| `template_code` | TEXT | PK (template_code, version) |
| `version` | INTEGER | |
| `agent_code` | TEXT NULL | null = shared (e.g. the router prompt) |
| `purpose` | TEXT | `ROUTE`, `EXTRACT`, `DRAFT`, `SUMMARIZE`, `ANSWER` |
| `body` | TEXT | with `{{placeholders}}` |
| `temperature` | REAL | routing/extraction low, drafting higher |
| `max_output_tokens` | INTEGER | |
| `output_schema` | JSON NULL | passed to `JsonGuard` |
| `active` | INTEGER | one active version per code |

The renderer accepts only declared placeholders. Untrusted text (user message, vendor reply, OCR)
can only be inserted through fenced placeholders (`{{user_text}}`, `{{external_text}}`), which the
renderer wraps in message tags exactly as `PromptTemplates` does today. Template-based answers (the
non-model replies HealthcareAgent builds now) also use `purpose = ANSWER` rows.

### 4.7 `workflow_steps`

| Column | Type | Notes |
|---|---|---|
| `workflow_code` | TEXT | PK (workflow_code, step_no) |
| `step_no` | INTEGER | |
| `step_type` | TEXT | `TOOL`, `LLM`, `ASK_USER`, `APPROVAL`, `ANSWER`, `BRANCH` |
| `tool_code` | TEXT NULL | for `TOOL` |
| `prompt_code` | TEXT NULL | for `LLM`, `ASK_USER`, `ANSWER` |
| `input_map` | JSON | where arguments come from: `slot.time_range`, `out.<output_key>` (an earlier step's output), constants |
| `output_key` | TEXT NULL | name the result is stored under in the task context |
| `condition` | TEXT NULL | a small fixed grammar only (`empty(x)`, `count(x) > n`, `slot(x) present|missing`, `yes(x)`); no scripting |
| `on_fail` | TEXT | `FAIL`, `SKIP`, `GOTO:<n>` |
| `next_step` | INTEGER NULL | null = next number |

Run by a `WorkflowRunner` on top of the existing `TaskEngine`: the step pointer and outputs are saved
in `negotiator_task.context_json`, so `ASK_USER` and `APPROVAL` steps survive the app being killed
(tasks 2.5 / 2.6). `APPROVAL` produces `StepResult.NeedApproval` → the approval sheet (2.7).

### 4.8 `policy_rules` (tighten-only)

| Column | Type | Notes |
|---|---|---|
| `rule_code` | TEXT PK | |
| `scope_type` | TEXT | `AGENT`, `INTENT`, `TOOL`, `DOMAIN`, `CATEGORY` |
| `scope_value` | TEXT | e.g. `BANKING`, `health.diagnoses` |
| `effect` | TEXT | `DENY`, `ASK_USER`, `MINIMIZE`, `WITHHOLD_CATEGORY`, `LIMIT` |
| `params` | JSON | e.g. `{"category":"banking.account_numbers"}`, `{"max_records":50}` |
| `priority` | INTEGER | |
| `reason` | TEXT | goes into `decision_reason` |
| `enabled` | INTEGER | |

Order of evaluation: `PolicyEngine` (code) → `PolicyRuleOverlay` (these rows) → `PolicyGate` logs the
result. The overlay may only move a decision up the order `APPROVE < MINIMIZE < ASK_USER < DENY`
and may only add categories to `withheld`. A unit test feeds every rule against every possible core
decision and asserts the result is never looser than the core's.

### 4.9 `user_consent` → existing `consent_rule`

No new table. Add one nullable column in v8:

| Column | Type | Notes |
|---|---|---|
| `agent_code` | TEXT NULL | null = applies to every agent in the domain (today's meaning); set = consent for one agent only |

`VaultGateway.activeConsent()` prefers an agent-specific row over a domain-wide one.

### 4.10 `conversation_history` (vault, new)

| Column | Type | Notes |
|---|---|---|
| `turn_id` | INTEGER PK | |
| `conversation_id` | TEXT | one chat session |
| `user_id` | INTEGER FK | cascade delete |
| `task_id` | TEXT NULL FK | `negotiator_task` |
| `role` | TEXT | `USER`, `ASSISTANT` |
| `text` | TEXT | |
| `agent_code` / `intent_code` | TEXT NULL | |
| `provenance` | TEXT NULL | shown under answers |
| `created_at` | TEXT | |

Used to restore the chat screen and to give the router short context ("and last month?"). Only the
last few turns, summarized, ever go into a prompt. Retention: user setting (default 90 days) plus
"Clear conversation history" in Profile.

### 4.11 `execution_log` (vault, new)

One row per workflow step. It records **what ran**, never the data values.

| Column | Type | Notes |
|---|---|---|
| `execution_id` | INTEGER PK | |
| `task_id` | TEXT FK | |
| `ai_request_id` | INTEGER NULL FK | the policy decision this step ran under |
| `agent_code`, `intent_code`, `workflow_code` | TEXT | |
| `step_no` | INTEGER | |
| `step_type` | TEXT | `TOOL`, `LLM`, `ASK_USER`, `APPROVAL`, `BRANCH`, `ANSWER` (added in 2.0e) |
| `tool_code` / `prompt_code` | TEXT NULL | |
| `router_source` | TEXT NULL | `RULES`, `NANO`, `RULES_FALLBACK` |
| `status` | TEXT | `OK`, `ASKED`, `AWAITING_APPROVAL`, `DENIED`, `FAILED`, `SKIPPED` |
| `record_count` | INTEGER NULL | |
| `duration_ms` | INTEGER | |
| `error_code` | TEXT NULL | |
| `created_at` | TEXT | |

`ai_request_log` stays the authoritative policy audit (one row per answer, unchanged). Agent Lab
shows both.

## 5. Runtime flow

```
chat text
  → HybridRouter          (rules from intent_examples; Nano prompt from prompt_templates + FEW_SHOT)
  → JsonGuard             (validates against AgentCatalog instead of IntentSchema)
  → HandlerRegistry       (agent_registry: GenericAgent, or handler_key escape hatch)
  → GenericAgent.needs()  (union of data_categories of the workflow's tools)
  → PolicyEngine → PolicyRuleOverlay → PolicyGate  (one ai_request_log row)
  → WorkflowRunner        (workflow_steps; each TOOL call checks agent_tool_mapping and consent.allowed)
       ↳ execution_log row per step
  → StepResult.Answer / Ask / NeedApproval
  → conversation_history  (user turn + reply)
```

## 6. Adding a new agent (example: Travel)

1. `assets/agent_config/agents/travel.json`: agent row, intents (`TRIP_SUMMARY`, `NEXT_FLIGHT`,
   `BOOK_HOTEL`), term groups and few-shot phrases, workflows, prompts, tool mappings.
2. If the vault has no travel tables yet: a vault migration and `vault.travel.*` tools (code).
3. New `DataCategory` codes for travel data (code, since categories are part of the policy core).
4. New slot types only if needed (e.g. `destination`), with an extractor (code).
5. Phrases for travel in `RouterPhraseSet`; accuracy must stay ≥ 90%.

No change to the router, orchestrator, policy engine, chat screen or other agents.

**Planned (decided 2026-12-02):** Travel, Tax and Investment agents are recorded on the tracker as
"New agents" (N.1 – N.3), to be built **after 2.3**, once Banking, Retail and Insurance have proven
the framework. Each one's vault tables, data categories and data source are still open questions.

## 7. What stays in code

`Slot` and its extractors · `DataCategory` and sensitivity · `PolicyEngine` and `PolicyGate` ·
`AgentTool` implementations · `JsonGuard` · `TaskEngine` / `WorkflowRunner` · `handler_key`
escape-hatch handlers · the router's scoring maths.

## 8. Build steps (tracker 2.0a – 2.0f)

| Step | Work | Exit |
|---|---|---|
| **2.0a** Config DB + catalog | `AgentConfigDatabase`, seed JSON, `AgentConfigSeeder`, `AgentCatalog`, validator, Agent Lab "Catalog" view. Seed is generated from today's `IntentSchema` / `RuleRouter` / `PromptTemplates`. | Parity test: catalog equals the hard-coded definitions. |
| **2.0b** Router from catalog | `IntentSchema`, `RuleRouter`, `PromptTemplates`, `JsonGuard` read `AgentCatalog`; hard-coded lists deleted. | 104/104 fixed set; device hard set unchanged. |
| **2.0c** Tools + generic agent | `AgentTool`, Hilt map, `tool_registry` + `agent_tool_mapping`, health read tools, `GenericAgent`; `HealthcareAgent` becomes config + tools. | `HealthcareAgentTest` answers identical; one audit row per answer. |
| **2.0d** Workflow runner | `workflow_steps` + `WorkflowRunner` on `TaskEngine` (covers 2.5 / 2.6). | Multi-step test workflow resumes after process death. |
| **2.0e** Vault v8 | `conversation_history`, `execution_log`, `consent_rule.agent_code`; chat restores history; Agent Lab shows execution log; Profile "Clear history". | Auto-migration test 7 → 8; `Phase1ExitDeviceTest` passes. |
| **2.0f** Prompts + policy overlay | `prompt_templates` in DB (renderer, placeholders), `PolicyRuleOverlay` (tighten-only). A test-only "Demo" agent registered purely in config answers end to end. | Tighten-only property test; demo agent works with zero engine changes. |

After 2.0f, Banking, Retail and Insurance (2.1 – 2.3) are added as seed files plus their vault read
tools.

### 2.0a status: done (2026-12-02)

318 unit tests pass (41 new); debug build succeeds. Nothing in the running app reads the catalog
yet except Agent Lab; the router switches over in 2.0b.

| Item | Where |
|---|---|
| Config database | `tier3_negotiator/config/db/`: `AgentConfigDatabase` (`agent_config.db`, Room v1, not encrypted, destructive fallback), the 8 registry tables + `config_meta`, `AgentConfigDao` (`replaceAll` / `loadAll` in one transaction each). Schema exported to `app/schemas/…AgentConfigDatabase/1.json` |
| Seed files | `app/src/main/assets/agent_config/`: `manifest.json` (config_version 1), `vocabularies.json`, `agents/{healthcare,banking,retail,insurance}.json`, `prompts/router.json` (`router.classify`, `router.retry`). 4 agents, 19 intents, 5 few-shot examples; no tools, workflows or rules yet |
| Seeding | `config/seed/AgentConfigSeed.kt` (file format + `AgentConfigSeedParser`: `@VOCAB` expansion, strict JSON, duplicates rejected, errors name the file); `AgentConfigSeeder.kt` (version + content hash; `AssetConfigSource`) |
| Catalog | `config/AgentCatalog.kt` (immutable snapshot; `CatalogPrompt.render` refuses missing or extra placeholders); `AgentCatalogValidator.kt` (resolves domains, categories, slots, purposes, tools, prompts, workflow steps, rule scopes; agents with errors are switched off); `AgentCatalogProvider.kt` (loads once, keeps the previous config if seeding fails, never throws) |
| Wiring | `tier3_negotiator/di/AgentConfigModule.kt` |
| Agent Lab | "CONFIG" row: counts, problems found, Reload |
| Tests | `AgentCatalogParityTest` (intents, slots, read-only flags, descriptions, every rule-router term, few-shot examples and both routing prompts match the hard-coded versions character for character), `AgentCatalogValidatorTest`, `AgentConfigSeedParserTest`, `AgentConfigSeederTest` (Robolectric: round trip, no-op reload, edited file, broken file, empty config, failing agent switched off, assets packaged) |
| Temporary | `RuleRouter.RULES`, `PromptTemplates.SLOT_HELP` / `EXAMPLES` were `internal` for the parity test; removed in 2.0b |
### 2.0b status: done (2026-12-02)

The router reads everything from the catalog: rule terms, intent list, descriptions, slots,
read-only flags, few-shot examples, the routing and retry prompt text, temperature and output
limit. The hard-coded lists in `IntentSchema`, `RuleRouter` and `PromptTemplates` are deleted.
336 unit tests pass; on the Pixel the fixed set is 104/104 and the hard set 10/11 with Nano versus
3/11 rules alone (same single miss as Phase 1: "Order a pizza" -> TRACK_ORDER); `Phase1ExitDeviceTest`
passes (115/115 answered, one audit row each, 0 bytes on the network).

| Item | Where |
|---|---|
| Schema | `router/IntentSchema.kt`: `IntentSchema(catalog)` is now a class built from one catalog snapshot: enabled intents of enabled agents whose code is an `Industry`, in seed order. `IntentKey(industry, name)` names an intent in code; `IntentSpec` carries slots, read-only, description and terms. `Slot` gains its prompt help line. `IntentSchemaSource` hands out the current schema |
| Schema source | `config/CatalogIntentSchemas.kt`: rebuilds the schema only when `AgentCatalogProvider` holds a new catalog (first load or Agent Lab Reload); bound in `AgentConfigModule` |
| Routers | `RuleRouter.classify(text, schema)` scores each intent's catalog terms (scoring maths unchanged, in code). `HybridRouter` takes one schema snapshot per message and passes it to both stages; Nano's answer cache is dropped when the catalog changes. `NanoRouter.route(text, schema)` takes temperature and token limit from the prompt rows; a missing or broken routing prompt means no model call and the rules' answer stands |
| Prompts / guard | `PromptTemplates.routing` / `routingRetry` render `router.classify` / `router.retry` from the catalog (examples of switched-off agents are left out). `JsonGuard.parseRoute(output, schema)` |
| Agents | `IndustryAgent.intents` is a set of `IntentKey`; `HealthcareAgent` names its six intents in its companion and a test checks they equal the seed file's HEALTHCARE intents |
| Validator | New errors: an intent name used by two agents; a routing prompt missing or not using exactly its placeholders |
| Tests | `RouterCatalogParityTest` (replaces `AgentCatalogParityTest`): routing and retry prompts match `src/test/resources/router/phase1-routing-prompts.txt`, rendered by the Phase 1 code at 8b8a589, character for character. `RouterAccuracyTest` now also requires the whole fixed set. Test intent names live in `sharedTest/.../TestIntents.kt`; JVM tests use `TestSchema` (real seed files), device tests `DeviceSchema` (the APK's assets) |
| Still in code | A route carries the `Industry` enum, so an agent whose code is not an industry is valid config but can't be routed to yet (warning); this changes with the demo agent in 2.0f (done: see 2.0f) |

### 2.0c status: done (2026-12-02)

The Healthcare agent is now configuration plus tools. `healthcare.json` declares five vault read
tools, grants them to the agent, and gives each intent a workflow; `GenericAgent` runs the workflow
and the compiled tools build the same fixed-template answers as before. `HealthcareAgent` and
`IndustryAgent` are deleted. All 18 `HealthcareAgentTest` tests pass with every expected answer
unchanged, including the end-to-end one-audit-row test. 356 unit tests pass (19 new in
`GenericAgentTest`). On the Pixel `Phase1ExitDeviceTest` passes (115/115 answered, 115 audit rows,
0 bytes on the network) and so does `RouterDeviceAccuracyTest`.

| Item | Where |
|---|---|
| Tool contract | `tier3_negotiator/tools/AgentTool.kt`: `AgentTool.invoke(ToolCall)` → `ToolResult(text, records, recordNoun)`. `ToolCall` carries the task, user, filled-in args and the policy decision narrowed to the tool's declared categories |
| Health tools | `agents/healthcare/HealthReadTools.kt`: `vault.health.next_appointment`, `.appointments`, `.medications`, `.allergies`, `.doctors` (formatting moved here unchanged; every read still goes through `ConsentedHealthReads`). `HealthTools.all(vault, clock)` for tests |
| Hilt | `di/AgentToolModule.kt`: `Map<String, AgentTool>` keyed by `impl_key`, plus an empty `Map<String, TaskHandler>` for `handler_key` escape hatches. `AgentConfigModule` passes both key sets to the validator |
| Generic agent | `agents/GenericAgent.kt`: `needs` = the workflow tools' domain + union of their categories; runs TOOL and ANSWER steps straight through (other step types fail until 2.0d); `slot.x` inputs come from the route, absent slots are left out; provenance and answer categories built as before |
| Rules kept in code | Only tools granted to the agent for `LOCAL_ANSWER`, at most `max_calls_per_task` each; only enabled tools with a compiled implementation; no tool with a side effect (until approvals); each tool sees only its own categories of the consent |
| Registry | `orchestrator/CatalogHandlerRegistry.kt` replaces `DefaultHandlerRegistry`: `handler_key` → compiled handler; enabled intent with a workflow → `GenericAgent`; else `UnsupportedRequestHandler`. `HandlerRegistry.handlerFor` is now `suspend` (it reads the catalog) |
| Seed | `healthcare.json`: `tools`, `agent_tools` (max 1 call each), six workflows, prompt `healthcare.booking_not_yet` (ANSWER, fixed text). `manifest.json` config_version 2. `temperature` / `max_output_tokens` are optional in seed prompts (only used when a prompt goes to the model) |
| Validator | New errors: a workflow reading more than one vault domain; a `slot.x` input the intent doesn't declare. Tool rows are now checked against the compiled tools in the app |
| Parser | Returns rows in the order `AgentConfigDao.loadAll` reads them, so a database round trip is exact whatever the file order |
| Tests | `GenericAgentTest` (needs, slot args, narrowed consent, provenance, ANSWER step, every in-code rule, registry choices, new validator errors); `HealthcareAgentTest` on `TestAgents.healthcare(HealthTools.all(...))` plus a check that the seed files match the compiled tools with no issues; device tests use `CatalogHandlerRegistry` over the APK's assets (`DeviceSchema.catalog`) |

### 2.0d status: done (2026-12-03)

Workflows now run on a `WorkflowRunner` with all six step types, and a workflow waiting for the
user survives the app being killed (this also delivers tracker 2.5 and 2.6). Exit test
`HealthcareAgentTest.a_waiting_workflow_resumes_after_process_death`: a two-step workflow
(ASK_USER "Which doctor?" → doctors tool with `doctor_name = out.doctor`) asks in orchestrator #1;
orchestrator #2, sharing only the database, takes the reply "Okafor" and completes with Dr. Okafor's
details. There are two audit rows, because consent is checked again before the resumed steps read
the vault. 376 unit tests pass (20 new). On the Pixel `Phase1ExitDeviceTest` and `RouterDeviceAccuracyTest` pass.

| Item | Where |
|---|---|
| Runner | `tier3_negotiator/workflow/WorkflowRunner.kt`: TOOL, LLM (Gemini Nano via `LlmRuntime`, 20 s timeout; its text is data for later steps, never an instruction), ASK_USER, APPROVAL (`StepResult.NeedApproval`: recipient / categories from `input_map`, purpose from the prompt, policy note from the consent), BRANCH, ANSWER. `on_fail` = `FAIL`, `SKIP` or `GOTO:<n>`; at most 50 steps per run, so a loop stops |
| Inputs and prompts | Inputs are `slot.<key>`, `out.<key>` or literal text; prompts fill `{{key}}` from step outputs, then slots, and a missing value fails the step cleanly |
| Conditions | `workflow/WorkflowCondition.kt`: `empty(x)`, `count(x) op n`, `slot(x) present|missing`, `yes(x)`, parsed with fixed patterns. On a BRANCH a true condition jumps to `next_step`; on other steps a false condition skips the step |
| Saved progress | `memory/TaskContext.kt`: `TaskContext.workflow` = `WorkflowProgress` (workflow, next step, step waited on, outputs, record counts, tool call counts, last tool result), saved in `negotiator_task.context_json`. It is cleared when the workflow ends, so step outputs aren't kept with the finished task. `TaskEngine.recoverInterrupted` still fails only RUNNING tasks, so a waiting task stays resumable |
| Replies | ASK_USER stores the reply under `output_key` (Approve → "yes", Reject → "no"); a blank reply asks again; Cancel cancels. APPROVAL continues on Approve or a yes-reply; otherwise `on_fail` (default: "You didn't approve this, so nothing was done."). A resume whose workflow or waiting step changed fails and asks the user to ask again |
| Orchestrator | `respond` runs the same `needs` → `PolicyGate` check as `submit` before resuming (consent may change while a task waits); a denial fails the task without running any step |
| Generic agent | `GenericAgent` hands start and resume to the runner. `CatalogHandlerRegistry` passes the `LlmRuntime` |
| Rules kept in code | Unchanged from 2.0c, now enforced in the runner: granted for `LOCAL_ANSWER`, at most `max_calls_per_task` per task (counted across resumes), no side-effect tools, consent narrowed per tool |
| Validator | New errors: `output_key` not lowercase; `out.x` that no step produces; a condition outside the grammar or reading an unknown output or undeclared slot; a BRANCH without `next_step`; a prompt placeholder that is neither an output nor a slot |
| Tests | `WorkflowRunnerTest` (13: branch, skipped step, unreadable condition, loop guard, SKIP / GOTO, ask and resume with `out.x`, blank reply / cancel, changed workflow, approval approve / reject / GOTO, LLM step, model unavailable, missing template value), `WorkflowConditionTest` (5), validator test, `GenericAgentTest` ASK_USER resume, and the process-death exit test |
### 2.0e status: done (2026-12-03)

The vault is at version 8. It adds the chat history, a step log of what each workflow step did,
and consent that can name one agent. Exit check: `VaultMigrationTest` migrates 7 → 8 keeping
tasks and consent rules and matches a fresh install; on the Pixel the app upgraded in place and
`Phase1ExitDeviceTest` and `RouterDeviceAccuracyTest` pass. 386 unit tests pass (10 new).

| Item | Where |
|---|---|
| Vault v8 | `tier2_vault/data/local/db/vault/ConversationEntities.kt`: `conversation_history` (role `USER` / `ASSISTANT`, provenance, agent and intent; `task_id` set to null when the task is deleted) and `execution_log` (one row per step; deleted with its task; `ai_request_id` points at the policy decision the step ran under). `consent_rule.agent_code`. Auto-migration 7 → 8; CHECK triggers for the new enum columns; schema `app/schemas/…AppDatabase/8.json` |
| Gateway | `gateway/ConversationVault.kt`: add / read / clear turns, log / read steps. Turns older than 90 days are dropped when the user's next turn is saved. `VaultGateway.activeConsent(…, agentCode)`: a rule for that agent wins over a domain-wide one; rules for other agents never apply |
| Policy | `PolicyRequest.agentCode` (the route's agent). `PolicyGate.checkAudited` also returns the audit row id. Consent rows are still read only for `SHARE_WITH_VENDOR`, so `agent_code` takes effect with Tier 4 sharing |
| Step log | `workflow/StepLog.kt`: the runner reports every step (`OK`, `ASKED`, `AWAITING_APPROVAL`, `DENIED`, `FAILED`, `SKIPPED`) with tool or prompt code, record count, duration and a fixed error code (`NOT_GRANTED`, `MAX_CALLS`, `SIDE_EFFECT`, `NOT_INSTALLED`, `NOT_PERMITTED`, `MODEL_UNAVAILABLE`, `MODEL_TIMEOUT`, `TEMPLATE`, `NOT_APPROVED`, …), never a data value. The orchestrator writes each one with the router source (`RULES` / `NANO` / `RULES_FALLBACK`; unknown after a restart) and the audit row id |
| Orchestrator | Saves the user's message, the assistant's answer (with provenance), questions, approval requests and failures as chat turns; one conversation = one app process. Writing history or the step log never fails a task |
| Facade | `NegotiatorFacade.history()` (recent turns + a task still waiting for a reply), `clearHistory()`, `follow(taskId)` (updates of a task restored from history) |
| Chat | `AgentChatViewModel` restores the last 50 turns on start; if a task was waiting when the app closed, the next message answers it and its updates are followed |
| Agent Lab | "Execution log" section: newest 20 steps with status, tool / prompt, records, duration, error code, router source and audit row |
| Profile | "Clear Conversation History" with a confirmation; vault records and the audit log are kept |
| Tests | `VaultMigrationTest.migrate7To8_…` (rows kept, `agent_code` null, CHECK triggers, cascade / set-null), `ConversationVaultTest` (order, per user, 90-day retention, clear, steps per user), `VaultGatewayTest` agent consent, `WorkflowRunnerTest` step events (3), `AgentChatViewModelTest` restore and answer after restart, and the process-death exit test now also checks history, `history()` / `follow()`, step rows with their audit ids, and `clearHistory()` |
### 2.0f status: done (2026-12-03)

The catalog's `policy_rules` now apply, and only ever make a decision stricter. A new agent can be
added purely in configuration: the test-only "Demo" agent (a seed file under test resources) is
routed, runs its workflow and answers end to end without any engine code knowing it. Exit checks:
`PolicyRuleOverlayTest.no_combination_of_rules_ever_loosens_any_core_decision` (every core decision
× every single rule, every pair and 3,000 random lists of up to 6 rules: over 380,000 cases) and
`DemoAgentTest`. 398 unit tests pass (12 new); on the Pixel `Phase1ExitDeviceTest` and
`RouterDeviceAccuracyTest` pass.

| Item | Where |
|---|---|
| Prompt templates | Already in the config DB since 2.0a (`prompt_templates`, `CatalogPrompt.render` with strict placeholders) and used by the runner since 2.0d; the demo agent's question and answers are prompt rows |
| Overlay | `policy/PolicyRuleOverlay.kt`: applied by `PolicyGate` after `PolicyEngine.decide` and before the audit row, so the audit shows the final decision with `[policy rules: code: reason]` added. Scopes AGENT, INTENT (`<agent>.<intent>`), TOOL, DOMAIN, CATEGORY. Effects: DENY; ASK_USER / MINIMIZE (raise the decision); WITHHOLD_CATEGORY `{"category": …}` (moves it to withheld; nothing left → DENY); LIMIT `{"max_records": n}` (smallest wins). A broken parameter denies. Decisions are ranked APPROVE < MINIMIZE (= MASK) < ASK_USER < DENY in code |
| Request context | `PolicyRequest.intentCode` and `toolCodes`; `PolicyDecision.maxRecords`; `DataNeeds.tools` (the workflow's tools). The orchestrator passes agent and intent on both its checks |
| Runner | A tool returning more records than `maxRecords` is refused (`DENIED`, error code `LIMIT`) |
| Any agent code | `Industry` is now a value class over the agent code, built from the catalog. `IntentSchema.agents` lists the enabled agents and `JsonGuard` accepts exactly those, so a config-only agent can be routed to. The validator's "not an Industry" warning is gone |
| Validator | New errors: WITHHOLD_CATEGORY without a known `params.category`; LIMIT without a whole `params.max_records` ≥ 1 |
| Demo agent | `app/src/test/resources/agent_config/agents/demo.json`: agent DEMO (domain DOCTOR), intent `PICK_DOCTOR` (term "demo"), grant of `vault.health.doctors`, workflow ASK_USER → TOOL (`out.doctor`) → BRANCH `empty(found)` → two ANSWER prompts, and its own LIMIT 1 rule. Loaded with the real seed files through the normal parser |
| Tests | `PolicyRuleOverlayTest` (7: each effect, scope matching, broken parameters, the property test), `DemoAgentTest` (4: seed valid and routable; end to end with both branches, execution log and audit reason; a DENY rule blocks it before any step while Healthcare still answers; a LIMIT rule on the doctors tool stops a 4-record list but lets one named doctor through), validator parameter tests, `IntentSchemaTest` config-only agent |

### 2.1 status: done (2026-12-03)

The Banking agent is the first one added the Phase 2 way: a seed file plus compiled vault reads,
with no change to the router, orchestrator, runner or policy code. All five Banking intents now
have workflows (four read the vault, the dispute one answers "not yet"); before, they got the
unsupported reply. Amounts are signed in the vault (money out is negative); answers are fixed
templates, never the model. 411 unit tests pass (13 new). On the Pixel `Phase1ExitDeviceTest` passes
115/115 with one audit row each and 0 bytes on the network; 55 answers now come from the vault (the
Banking phrases too), and `RouterDeviceAccuracyTest` is unchanged (hard phrases 10/11).

| Item | Where |
|---|---|
| Seed file | `agents/banking.json`: 4 tools, 4 grants (1 call each), 5 workflows, prompt `banking.dispute_not_yet`; `manifest.json` config_version 3 |
| Vault reads | `CommerceDao.bankAccounts` (account, bank, balance = sum of signed amounts, last activity; no account number) and `bankTransactions` (user's transactions on [from, to), newest first, with account name); `tier2_vault/gateway/BankingVault` (`RoomBankingVault`, bound in `VaultGatewayModule`); `DataModule` provides `CommerceDao`. No schema change |
| Consent | `agents/banking/ConsentedBankingReads`: accounts need `finance.account_summary`, transactions `finance.transactions`; without the account summary the account name is blanked on transactions. `finance.account_numbers` is never read |
| Tools | `agents/banking/BankingReadTools.kt`, bound in `AgentToolModule`. `vault.banking.accounts` (open accounts, "you owe" for cards and loans, checking + savings total, closed ones counted); `vault.banking.spending` (`time_range`, default the last 30 days; total, count, top 5 merchants); `vault.banking.subscriptions` (last 100 days: same merchant, 26–35 days apart, amounts within 10%, charged in the last 40 days); `vault.banking.charges` (`time_range`, default the last 30 days; latest 10 with account). Spending, subscriptions and charges leave out transfers and card payments. `TimeRanges.lastDays(n)` added |
| Sample data | `tier2_vault/dev/BankingSampleData`: one fictional bank, checking, savings, credit card and a closed account, 41 transactions over 120 days (masked number `SAMPLE-…`; removing an account removes its transactions). Agent Lab's Add / Remove now handles health and banking samples together |
| Tests | `BankingAgentTest` (13: each answer against the sample vault, time-range slot, empty vault, consent narrowing and refusal, no tool reads account numbers, every intent has a workflow, orchestrator end to end with one `finance.transactions` audit row, sample add / remove keeps real accounts). `GenericAgentTest` and `HealthcareAgentTest` now use a Retail intent as the "no workflow" example; the seed-vs-tools check includes the banking tools. `Phase1ExitDeviceTest` also gets the banking tools and sample data |
| Specific dates (dc47afd) | `router/CalendarDates` reads "Nov 30", "11/30", "2026-11-30", "in November", "October 2025" into `time_range` values `date:YYYY-MM-DD` and `month:YYYY-MM` (no year given: the nearest one to today); `TimeRanges` resolves them, `JsonGuard` accepts them, and `HybridRouter` puts a date found in the text onto a Gemini Nano route. `CalendarDatesTest` |
| Bank file import (68a4013) | `tier4_vendor/ofx/OfxFileReader` reads OFX 1.x (SGML) and 2.x (XML) files (.ofx, .qfx, .qbo) into a `BankImportDraft`: checking, savings, credit card and investment cash accounts, amounts signed from the holder's side, only the last 4 of an account number kept. `tier2_vault/bankimport/BankFileImporter` saves the ticked accounts, skips transactions already in the vault by FITID, and keeps one TRANSFER balance-adjustment row per account so the vault balance matches the bank's. `BankImportScreen` (Banking → Import bank file, behind vault unlock) picks and reviews the file. Parsed on the phone; nothing sent. `BankFileImportTest`, demo files in `test/resources/ofx` |
| Possible duplicates (843ba72) | `bankimport/PossibleDuplicates` (`DuplicateMatcher`): a transaction new by FITID but in the same account (matched by last 4, any bank), same amount, at most 3 days apart and a similar payee is listed under "Possible duplicates", unticked, and saved only if ticked. Catches reissued IDs, the same account from two file types and files without IDs. Flags only, never a key; each vault row vouches for at most one file row |
| Banking screen (3126ce1) | The Banking screen lists the vault's accounts (bank, last 4, balance; a card you owe shows negative) instead of the Phase-0 backend's statements; tapping one shows its latest 200 transactions (`CommerceDao.accountTransactions`). The dashboard tile opens it after vault unlock. The backend statement list, detail screen, `DetailHandoff.BANK_STATEMENT` and (2.1a) `RecordApi.getBanking` / `BankStatementDto` / `BankStatement` are removed |
| CSV bank import (2.1b) | `tier4_vendor/csv/CsvBankFileReader` reads any bank's CSV download: separator (`,` `;` tab `\|`), quoted cells, a header row anywhere in the first 30 rows (summary lines above it are skipped) or no header at all; guesses the date (a posted date first, as OFX), description, one amount or separate money out / money in columns, balance, type, memo, a Pending status (left out) and a card number column (only its last 4, to pick the account); the date order (11/30, 30/11, 2026-11-30, month names) and whether money out is shown positive (most card exports). Rows become the same `BankImportDraft` as OFX, with IDs made from date + amount + description (`csv:…`, numbered for identical charges), so a repeated or overlapping CSV adds only what is new, and a CSV over an OFX account is caught by the possible-duplicate check. A CSV names no account: the new Columns step (`BankImportColumns.kt`) shows the guessed columns with a 5-row preview and asks for the account (one already in the vault, `CommerceDao.importTargets`, or a new one: type, bank, last 4) and, when the file has no balance column, the bank's balance (optional). The confirmed layout is remembered per header (`CsvLayoutStore`, DataStore `bank_csv_layouts`: column numbers, date order and sign only, nothing from the file). `BankTransactionRules` now holds the type rules and made-up IDs both readers share (OFX IDs unchanged). `CsvBankFileReaderTest` (15) + 3 vault tests in `BankFileImportTest`; demo files `test/resources/csv`. Follow-up after the first real Chase card file: vault v9 adds `banking_transaction.bank_category` and `bank_type` (the bank's own words; AutoMigration 8→9, `VaultMigrationTest.migrate8To9…`); with a purchase date and a posted date the date is the purchase date and `posted_date` keeps the other (OFX: DTUSER / DTPOSTED), while made-up IDs still use the posted date so earlier imports match; a re-import fills in a saved transaction's missing posted date, category and type (`CommerceDao.fillTransactionDetails`, `Result.detailsAdded`); the Columns step picks posted date, category, type and memo; the last 4 comes from a "Chase1214_…" file name; the Banking screen shows "date · posted … · category · type"; remembered layouts are keyed by version (v2) so older ones are guessed afresh once. Possible duplicates left unticked now merge into the vault's copy (`PossibleDuplicate.existingId`, `import(sameAs=)`): it takes the file's posted date, category and type and, when both IDs were made up from a CSV, the file's ID (`adoptMadeUpId`; a bank's FITID is never replaced). A row whose `csv:` ID was made from a file row takes that row's description and payee (`refreshMadeUpDescription`), which repaired a first import saved with the Amount column as Description; the Columns step refuses a Description column of numbers. Checked on the Pixel 2026-12-04 with a real Chase card CSV (59 transactions): description, both dates, category, type and amount shown. 464 unit tests |
| Gemini Nano column mapping (2.1b2) | For a CSV header with no remembered layout, `tier3_negotiator/fileimport/CsvLayoutAdvisor` asks Gemini Nano which column is which. Nano gets only the column names and 5 sample rows and answers with column **names** (a column number or the column's copied sample values are also mapped back, since Nano sometimes answers that way); it never converts a row, so it can't change an amount or a date. A reply naming both an amount column and money out / money in columns gives both readings. Every reading is checked against every row (`CsvBankFile.check`: rows read ≥ 80%, text descriptions, no column used twice, and with a balance column the balance change must equal each amount, which also corrects a wrong money-out sign); the date order is always worked out from the values. Nano's layout is used only if it reads at least as many rows as the rules' guess; if Nano isn't ready, takes over 12 s, or gives no usable answer after one retry, the rules' guess is used and the Columns step says why. Temperature 0, max 256 output tokens (Nano's limit), nothing logged or sent. `CsvBankFileReader.open(requireGuess = false)` lets a file whose headers the rules don't know ("Booked On", "Saldo") open, and a text-only row right above the first dated row is taken as its header. The Columns step shows where the layout came from (remembered / on-device AI / rules); the date-order chips wrap. Once confirmed the layout is remembered as before, so Nano is asked once per header layout. `CsvLayoutAdvisorTest` (15, fake model, including Nano's real replies) and `CsvLayoutAdvisorDeviceTest` (real Nano, `adb logcat -s CsvLayoutAdvisor`); demo `test/resources/csv/demo-unusual-headers.csv`. On the Pixel 2026-12-05: Nano mapped Booked On / Counterparty / Purpose / Outflow / Inflow / Saldo in about 1.8 s, all 6 rows imported, and a second import used the remembered layout. 479 unit tests |
| QuickBooks Online file import (2.1c, 9414c10; removed in v10) | Built against made-up QuickBooks report exports (Transaction Detail by Account / General Ledger, Transaction List by Date, Account List, Vendor / Customer Contact List) saved into the qbo_* tables. Removed in v10 (below) once the user decided QuickBooks only feeds bank accounts; the user's real QuickBooks files were Banking-page exports anyway. Kept: `tier4_vendor/xlsx/XlsxReader`, so banks' Excel downloads still import (`XlsxReaderTest`, test-only `XlsxTestWriter`) |
| Undo a file import (2.1c1, 469a2f7) | Account screen → "Remove a file's transactions": the user picks the same file again; `tier1_ui/feature/bankimport/BankFileIds` works out the IDs the import gave (OFX FITIDs for the account with that last 4, or a CSV's made-up IDs with the remembered or guessed layout); a preview (how many, how much, what happens to the balance) and a yes come first. `BankFileImporter.removalPreview` / `removeFileTransactions` delete those rows from that one account, never its balance-adjustment row; with an adjustment row it takes the removed sum so the balance stays as it is (if the wrong file set the balance from its own figure, importing the right account's newest file resets it). `BankFileImportTest` (+4) |
| QuickBooks feeds bank accounts; personal and business (2.1c2, vault v10, dff60ad) | Decided 2026-12-07: QuickBooks Online is used only to feed bank accounts, so its bank-page export imports into `banking_transaction` like any bank file and the QuickBooks tables go. Vault v10 (`AutoMigration 9→10`, `DropQuickBooksSpec`) drops qbo_company / account / customer / vendor / transaction / transaction_line and `insurance_premium.qbo_transaction_id`, and adds `bank_account.account_use` (PERSONAL / BUSINESS, default PERSONAL) + `business_name` and `banking_transaction.purpose` (null = follows its account; CHECK triggers for both). `CsvBankFileReader` knows QuickBooks' bank export: Bank description, Spent / Received, From/To (payee), Purpose (Business / Personal per row), Match/Categorize (category; a category naming one of the user's accounts, e.g. "Nam CHECKING (8660)", makes the row a TRANSFER); layouts keyed v3; a re-import fills a missing purpose. A business account is marked on the import review ("Business account" + optional name) or on its account screen; the accounts list and transaction lines say "business". Banking agent: new `purpose` slot (business / personal / all) read by the rules only (`Slot.forModel = false`; `HybridRouter` adds it to Nano's route, so the routing prompt is unchanged); spending is personal unless asked and says how much business spending it left out; accounts, charges and subscriptions show everything with business marked; config_version 4. The QuickBooks report reader / importer / screens and their tests are removed. Tests: `VaultMigrationTest.migrate9To10…`, `CsvBankFileReaderTest` (QuickBooks export, made-up `demo-quickbooks-bank.csv`), `BankFileImportTest` (+2), `BankingAgentTest` (+4). 494 unit tests |
| The user says what is spending (2.1c3, vault v11) | Decided 2026-12-08: the app does not guess personal / business / not-spending from categories; the user decides. Card autopay wording ("CHASE CREDIT CRD AUTOPAY", "CRD EPAY") is a card payment (5ba8524). Account screen → tap a transaction: Personal spending, Business spending or Not spending (transfer, loan or card payment), optionally for every transaction from that payee (payee = merchant name, else description). Banking → "Review payees": the last 90 days' money out grouped by payee, largest first, with filters, to set before asking. Vault v11 (`AutoMigration 10→11`): `banking_transaction.counts_as_spending` (null = the vault's rules) and `payee_rule` (user_id, payee, purpose, counts_as_spending); a payee choice is saved as a rule and new imports follow it over the file's Purpose column. One shared rule, `BankTransactionRules.isSpending`, serves the Banking agent and the screens. |
| Data sources (decided 2026-12-07) | The vault's own format is the standard: bank transactions are the one record of money in and out, and every source fills them through its own reader. QuickBooks Online is the main source and only feeds bank accounts (no bookkeeping tables): QuickBooks Free (one connected bank account) for single-account users, a paid QuickBooks plan or a direct bank-data service (Teller first for its free developer tier, Plaid as the alternative) for users with several accounts; bank files (CSV, OFX, Excel) stay as the fallback. Business money is a label on accounts and transactions, not separate books. Phase 3 starts with 3.17 QuickBooks sync into `banking_transaction` (first confirm Intuit's API works for QuickBooks Free companies), then 3.18 Teller (first confirm pricing, terms and how reliable its Chase connection is) |
| Credit scores and credit report import (2.1e) | Done 2026-12-09. Banking → Credit scores: type a score (300–850, bureau, model such as FICO 8 or VantageScore 3.0, date), kept in `credit_score_history` under the user's own "self" profile, with the change since the last one. Banking → Credit reports: import a bureau's printable PDF, read on the phone (PdfBox-Android, `PdfText`, `CreditReportReader`), reviewed before saving into `credit_report_snapshot`, `credit_report_account` (masked numbers only) and `credit_inquiry`; the report's scores (every FICO version) join the score history. The same bureau and date replaces the earlier import. Checked on the Pixel with a real Experian report (25 accounts, 1 inquiry, 7 scores); Equifax and TransUnion layouts untested. Tests use a made-up report. |
| One payee per reference-numbered payment (2.1c4) | Done 2026-12-09 (69631e1). `BankTransactionRules.payeeOf` drops long reference numbers (6+ digits) and collapses spaces, so "Online Payment 31579910608 To HL" and the next month's are one payee, "Online Payment To HL"; Review payees, marking all from a payee, payee rules and the Banking agent group by it. The card's side of an autopay ("AUTOMATIC PAYMENT - THANK") and store card payments ("STORECRD_PMT") count as card payments. |
| Safer undo of overlapping files (2.1c5, vault v12) | Done 2026-12-09 (1bfded3). When two imported files share a transaction (the possible duplicate left unticked), the kept row remembers the other file's ID in `banking_transaction.other_file_id`. Undo removes only rows no other imported file has; shared rows stay and become the other file's. Imports made before v12 carry no such link. |
| Card payments check (2.1c6) | Done 2026-12-09 (6230ac1). Banking → Card payments pairs each card payment from a bank account with the card's side (same amount, at most 7 days apart) and lists those to cards not imported. With a card's statement closing day (`bank_account.statement_closing_day`, v12), each statement's purchases less returns are set against the payments after it: matches, differs, or can't be checked when the card's transactions start after the cycle began (a match to the cent counts as complete). On the user's files: the $5,637.90 autopay pairs with the card; November's statement needs an older card download. |
| Not yet | Tracked as "Banking completion": on-phone check of 2.1c1 and v10; 2.1f–2.1h credit read tools, investment holdings import, Banking exit check on the Pixel. 2.1d (QuickBooks read tools) is dropped: QuickBooks data is bank transactions, which the Banking tools already read. Asking by business name ("spending for Tran Consulting") isn't understood yet; "business spending" is. Spending categories are on hold (2.3b, after 2.3). Disputes need approval and a bank connection (Phase 3); live QuickBooks and Teller connections are Phase 3 (3.17, 3.18) |

## 9. Risks

| Risk | Mitigation |
|---|---|
| Config mistakes only surface at runtime | Validator runs in a unit test over the real seed files; CI fails on any error |
| Generic engine is slower than hand-written code | Catalog is an in-memory snapshot; routing does no disk I/O |
| Workflow grammar grows into a scripting language | Fixed step types and condition grammar; anything else is a Kotlin tool |
| A DB rule weakens security | Overlay is tighten-only, enforced in code and by a property test |
| Conversation history holds sensitive text | Encrypted vault, excluded from backup, retention limit, user can clear |
