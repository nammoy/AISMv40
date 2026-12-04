# AISMv3: Four-Tier Architecture and Development Phases

AISMv3 is the target design for AI-ShieldMe: a **personal AI agent that lives on the phone**. It
keeps the user's records in an on-device vault and deals with healthcare, banking, retail and
insurance vendors for the user. It runs on **Gemini Nano**. Personal data stays on the device
unless the user's consent rules allow sharing it, and every decision is logged.

This repository (AISMv3, formerly the AISMv21 rewrite) delivers AISMv3. Tiers 1 and 2 are complete. Tier 3
is being built in Phase 1, and Tier 4 follows in later phases (section 6). Current status:
[`ARCHITECTURE.md`](../ARCHITECTURE.md).

| | |
|---|---|
| Repository | `https://github.com/nammoy/AISMv40` (private), local `C:\AISMv40`, code package `com.app.aisheildme.namtran`, Android ID `com.app.aisheildme.namtran.v4`. Continues AISMv3 (`nammoy/AISMv30`, frozen at `497c598`) |
| Platform | Android, Kotlin, Jetpack Compose, Hilt, Room on SQLite, min API 26 |
| On-device model | Gemini Nano through ML Kit GenAI Prompt API (`com.google.mlkit:genai-prompt`) |
| Industries | Healthcare, Banking, Retail, Insurance |

---

## 1. Design principles

1. **On-device first.** All reasoning (intent detection, planning, summarizing, drafting) runs on
   Gemini Nano. Personal data is never sent to a cloud LLM.
2. **The vault is the single source of truth.** Agents read and write personal data only through
   Tier 2 and never hold their own copy.
3. **Policy before action.** Before any data leaves the device, the policy engine decides one of
   `APPROVE`, `DENY`, `ASK_USER`, `MASK` or `MINIMIZE` (the existing `AiDecision` enum). The LLM
   suggests and the policy engine decides. The model can never override a rule.
4. **Human in the loop for anything outward-facing.** The user confirms sending, paying, booking,
   cancelling, filing and disputing. Read-only questions answered from the vault need no
   confirmation.
5. **Full audit.** Every AI request and decision goes to `ai_request_log`. Every vendor exchange is
   stored as a request or transaction record.
6. **Strict tier boundaries.** Each tier talks only to the tier below it through an interface. UI
   never calls a vendor, and vendors never call the LLM.
7. **Graceful degradation.** If Gemini Nano is missing or still downloading (`OnDeviceAiStatus`),
   the app still works: rule-based routing and manual forms replace the AI path.

---

## 2. The four tiers

```
┌──────────────────────────────────────────────────────────────────────┐
│ Tier 1 · UI                         tier1_ui                         │
│ Compose screens, ViewModels, agent chat / task screens, approvals    │
└───────────────▲───────────────────────────────┬──────────────────────┘
                │ StateFlow (results, prompts)   │ NegotiatorFacade
┌───────────────┴───────────────────────────────▼──────────────────────┐
│ Tier 3 · AI Negotiator              tier3_negotiator                 │
│ Orchestrator → Intent router → Industry agents → Workflows           │
│ Policy engine · Gemini Nano runtime · Short-term task memory         │
└──────┬──────────────────────────────────────────────┬────────────────┘
       │ VaultGateway (consent-checked)               │ VendorGateway
┌──────▼───────────────────────────┐   ┌──────────────▼────────────────┐
│ Tier 2 · Secure Data Vault       │◄──│ Tier 4 · Vendor Interaction   │
│ tier2_vault                      │   │ tier4_vendor                  │
│ Room/SQLite 3NF (57 tables),     │   │ Verification, connectors,     │
│ repositories, consent, audit,    │   │ OCR ingestion,                │
│ vault lock, encryption           │   │ requests / transactions       │
└──────────────────────────────────┘   └───────────────┬───────────────┘
                                                       │ HTTPS / FHIR / OAuth
                                               External vendors
```

The layout is not a strict stack. Tier 3 coordinates both Tier 2 and Tier 4. Tier 4 writes
verified vendor data into Tier 2 through the vault's repositories, and it never calls Tier 3.

### Tier 1: UI (complete)

| Item | Detail |
|---|---|
| Today | `feature/*` (home, dashboard, vault, documents, folders, checkin, healthcare, banking, retail, insurance, profile and others), `navigation/`, `core/designsystem` |
| Role | Compose screens and ViewModels. Shows vault data and the 2×2 industry grid, and runs check-in with the on-device AI summary |
| Added for AISMv3 | Agent conversation screen, task list (running, waiting for you, done), **approval sheet** (shows exactly what will be shared, with whom, and the policy decision), and per-vendor connection screens |

### Tier 2: Secure Data Vault (complete)

| Item | Detail |
|---|---|
| Today | `data/local/db` (Room `AppDatabase` v5, 57 3NF tables, 5 DAOs), `data/repository/*`, `data/local/VaultLock`, `SessionStore` |
| Tables that Tiers 3 and 4 depend on | `consent_rule` (per domain and data category: `allow_share`, `minimum_required_only`, effective dates), `vendor_connection` (organization, `ConnectionType`, `ConsentStatus`), `ai_request_log` (domain, requested data, `AiDecision`, reason), `user_domain_record_link`, `organization` |
| Role | Encrypted storage, repositories, consent and audit storage, vault lock |
| Added for AISMv3 | `VaultGateway`: one consent-aware interface for Tier 3. It returns data already masked or minimized according to the policy decision. |

> **Gap found while writing this document.** The Room database is **not encrypted at rest**: no
> SQLCipher or `SupportFactory` is configured. `VaultLock` is a time-based unlock flag only.
> Tier 2 is described as an "Encrypted Room DB", so encryption is scheduled in Phase 0.

### Tier 3: AI Negotiator (`tier3_negotiator`), to be built

The agent layer. It understands what the user wants, plans the steps, checks policy, uses the
vault and vendors as tools, and reports back.

| Component | Responsibility |
|---|---|
| **Orchestrator** | Entry point (`NegotiatorFacade`). Owns a task's lifecycle: receive, route, plan, act, wait for the user, complete or fail. Persists task state so a task survives process death. |
| **Intent router** | Maps a user message or an event (new document, vendor reply) to `(industry, intent, slots)`. Two stages: a fast keyword/rule classifier, then Gemini Nano with a constrained JSON prompt when the rules are unsure. |
| **Industry agents** | One per industry: `HealthcareAgent`, `BankingAgent`, `RetailAgent`, `InsuranceAgent`. Each declares its intents, the vault data it may read, the Tier 4 actions it may request, and its prompt templates. |
| **Policy engine** | Deterministic Kotlin rather than an LLM. Inputs: `consent_rule`, `vendor_connection.consent_status`, the data categories requested, and the destination organization. Output: an `AiDecision` plus the reason. Every decision is written to `ai_request_log`. |
| **Workflows** | Multi-step playbooks as state machines, for example: book a doctor visit, dispute a bank charge, return an item, file an insurance claim. Steps are tool calls (vault read, vendor request, ask user), and the LLM fills in content. |
| **LLM runtime** | Wraps the existing `OnDeviceAi`: prompt templates, token budgeting, JSON output validation and retry, plus a rule-based fallback when the model is unavailable. |
| **Task memory** | The working context of a running task: slots, intermediate results, conversation turns. Long-term facts stay in the vault. |

**The four industry agents**

| Agent | Example intents | Vault data used | Vendor actions (Tier 4) |
|---|---|---|---|
| Healthcare | Book or reschedule a visit, summarize a visit, medication reminders, share records with a new doctor | `doctor`, `doctor_visit`, `reservation`, `user_medication`, `allergy`, `vital_sign`, `fhir_resource` | FHIR patient read/import, appointment request, records-share package |
| Banking | Explain a charge, flag unusual spending, dispute a transaction, credit-score check | `bank_account`, `banking_transaction`, credit tables, QBO tables | Aggregator sync, dispute submission, statement fetch |
| Retail | Track an order, start a return, compare prices on past purchases, warranty lookup | `purchase_order`, `purchase_line_item`, `retail_return`, `retail_preference` | Order status, return/RMA request, receipt OCR |
| Insurance | Explain coverage, check whether a visit is covered, file or track a claim, renewal reminder | the 11 insurance tables (policies, coverage, claims) | Claim submission, claim status, eligibility check |

**Working with Gemini Nano's limits**

- **Small context window.** Prompts carry only the minimum data the policy allows, as short
  structured snippets rather than whole records. Long histories are summarized first.
- **No native tool calling.** Agents ask for a fixed JSON shape (`{"intent":…, "slots":{…}}`, or
  `{"action":…, "args":{…}}`). Kotlin validates the output against a schema and retries once with
  the validation error. If the retry fails, the task falls back to a form.
- **The model is not always available.** Only some devices support it, and it may need to
  download. Check `OnDeviceAi.status()` before starting an AI task, and show progress through the
  existing `downloadProgress`.
- **Latency.** Run on `Dispatchers.Default`, keep one model call per step, and stream partial
  output to the UI where it helps.
- **Determinism where it matters.** Use low temperature for routing and extraction, and higher
  only for drafting text the user will read.

### Tier 4: Vendor Interaction (`tier4_vendor`), to be built

Everything that touches the outside world. It doesn't reason: it executes requests that Tier 3
has approved and verifies what comes back.

| Component | Responsibility |
|---|---|
| **Verification** | Vendor identity and trust: validate the organization against an allow-list or registry, check TLS and pinning, check OAuth issuer and scopes, and check the integrity of responses (signatures where available, schema validation). Results are stored on `organization` / `vendor_connection`. |
| **Connectors** | One `VendorConnector` interface with one implementation per `ConnectionType`: `FHIR`, `BANKING`, `QBO`, `CREDIT_KARMA`, `RETAIL`, `INSURANCE`, `API`, `MANUAL`, `OCR`. Each declares its capabilities, for example `fetchRecords`, `submitClaim` and `requestAppointment`. |
| **OCR ingestion** | Builds on the existing `DocumentScanner` (ML Kit document scanner and text recognition). Pipeline: scan, OCR, Gemini Nano field extraction into a typed draft, user review, then saved to the vault. Covers receipts, insurance cards, EOBs, lab reports and statements. |
| **Requests / transactions** | Every outbound action is a `VendorRequest` with status `DRAFT → APPROVED → SENT → ACKNOWLEDGED → COMPLETED / FAILED`, stored with an outbox so it survives offline use and restarts (WorkManager). Responses become `VendorTransaction` records linked through `user_domain_record_link`. Requests are idempotent and retries back off. |
| **Credential store** | OAuth tokens and API keys in Android Keystore-backed storage, never in Room as plain text. |

**Network (decided 2026-12-02, R.11).** Tier 4 is the only tier that may use the network. Beyond vendor
connectors this includes **web search** and a **cloud AI model** over REST, through a stateless relay
that holds the API keys. Both are off by default, every send is approved by the user, no vault data is
sent, and replies are treated as untrusted data. Plan: docs/AISMv4_HYBRID_AI_WEB.md.

---

## 3. End-to-end flow

Example: *"Is my physical therapy visit next week covered?"*

1. **Tier 1.** The chat screen calls `NegotiatorFacade.submit(text)`.
2. **Tier 3 router.** The rules don't match confidently, so Gemini Nano returns
   `{industry: INSURANCE, intent: CHECK_COVERAGE, slots: {service: "physical therapy", date: "next week"}}`.
3. **Tier 3 InsuranceAgent.** Plans the steps: find the upcoming reservation, find the active
   policy, check eligibility with the insurer.
4. **Tier 3 → Tier 2.** `VaultGateway` reads the reservation and policy (a local read, no sharing,
   so `APPROVE`).
5. **Policy engine.** Sending the member ID and procedure to the insurer is checked against
   `consent_rule` for `INSURANCE`. Because `minimum_required_only = 1`, the decision is
   `MINIMIZE`: the member ID and CPT category are shared, the diagnosis is not. The decision is
   logged to `ai_request_log`.
6. **Tier 1 approval sheet.** Shows exactly what will be sent and to whom. The user taps Approve.
7. **Tier 4.** Verifies the insurer connection. The `INSURANCE` connector sends the eligibility
   request through the outbox, validates the response, and stores it as a transaction.
8. **Tier 3.** Gemini Nano writes a plain-language answer from the structured response.
9. **Tier 1.** Shows the answer with its provenance ("Processed on-device · source: <insurer>,
   <date>").

---

## 4. Interfaces between tiers

```kotlin
// Tier 1 → Tier 3
interface NegotiatorFacade {
    fun submit(input: UserInput): Flow<TaskUpdate>        // progress, questions, results
    suspend fun respond(taskId: String, answer: UserAnswer)  // approvals, slot answers
    fun tasks(): Flow<List<TaskSummary>>
}

// Tier 3 → Tier 2
interface VaultGateway {
    suspend fun <T> read(query: VaultQuery<T>, purpose: Purpose): PolicyResult<T>
    suspend fun write(change: VaultChange, source: Provenance)
    suspend fun log(decision: AiRequestLogEntity)
}

// Tier 3 → Tier 4
interface VendorGateway {
    suspend fun capabilities(connectionId: Long): Set<VendorCapability>
    suspend fun enqueue(request: VendorRequest): RequestId   // only APPROVED requests
    fun observe(id: RequestId): Flow<VendorRequestStatus>
}
```

---

## 5. Package layout

```
com.app.aisheildme.namtran
├── tier1_ui/                 (today: feature/, navigation/, core/designsystem)
├── tier2_vault/              (today: data/, domain/, di/)
├── tier3_negotiator/
│   ├── orchestrator/         NegotiatorFacade, TaskEngine, TaskStore
│   ├── router/               RuleRouter, NanoRouter, IntentSchema
│   ├── agents/
│   │   ├── healthcare/  banking/  retail/  insurance/
│   │   └── IndustryAgent.kt
│   ├── policy/               PolicyEngine, DataCategory, Purpose
│   ├── workflow/             Workflow DSL, state machine, built-in playbooks
│   ├── llm/                  NanoRuntime (wraps OnDeviceAi), PromptTemplates, JsonGuard
│   └── memory/               TaskContext
└── tier4_vendor/
    ├── verification/         VendorVerifier, TrustStore
    ├── connectors/           VendorConnector + fhir/ banking/ qbo/ retail/ insurance/ manual/
    ├── ocr/                  ScanPipeline, ExtractionPrompts (uses DocumentScanner)
    ├── requests/             VendorRequest, Outbox, SyncWorker, VendorTransaction
    └── credentials/          KeystoreCredentialStore
```

Tiers 1 and 2 will be renamed to `tier1_ui` and `tier2_vault` in Phase 0 (approved). The move
touches about 155 Kotlin files: feature 57, data 53, core 30, domain 9, navigation 4, di 2.

---

## 6. Suggested development phases

Each phase ends with something working on a real device and with tests. Later phases build on
earlier ones without rework.

### Phase 0: Foundation (prerequisite, short)

- Rename packages to `tier1_ui` / `tier2_vault` (mechanical move, no behavior change).
- **Encrypt the vault at rest**: SQLCipher with a key in Android Keystore, plus a migration that
  converts the existing `checkin_history.db` in place.
- Add `VaultGateway`, and the empty `NegotiatorFacade` / `VendorGateway` interfaces.
- Write down the data-category taxonomy that `consent_rule.data_category` will use.

**Exit:** all existing tests pass, the database file is unreadable without the key, and the app
behaves exactly as before.

**Status (branch `feature/phase0-foundation`):** code complete. 102 unit tests pass, and debug
and release (R8) builds succeed.

| Item | Where |
|---|---|
| Package rename | `tier1_ui/` (feature, navigation, designsystem), `tier2_vault/` (data, domain, di). `core/common` and `core/util` stay shared. |
| Encryption | `tier2_vault/data/local/db/crypto/`: `KeystoreVaultKeyProvider` (random 256-bit passphrase wrapped by a Keystore AES-GCM key, stored in `noBackupFilesDir`), `EncryptedVaultOpenHelperFactory` (SQLCipher 4.6.1, with a one-time `sqlcipher_export` of the plaintext database, verified before it is swapped in), and `VaultFileMigration` (crash-safe swap and recovery). `data_extraction_rules.xml` keeps app data out of backup and device transfer. |
| `VaultGateway` | `tier2_vault/gateway/`: `activeConsent()` (rules in force, by effective dates, newest first), `recordDecision()` and `decisions()` for `ai_request_log`. Consent-filtered record reads come in Phase 1 with the policy engine. |
| Data categories | `tier2_vault/gateway/DataCategory.kt`: 26 categories with fixed codes, a sensitivity level and the domains each applies to. Unknown codes count as no consent. |
| Tier 3 / Tier 4 contracts | `tier3_negotiator/NegotiatorFacade.kt`, `tier4_vendor/VendorGateway.kt` (interfaces only, nothing bound yet) |
| Still to verify | The plaintext → encrypted upgrade on a real device that has existing data. SQLCipher needs its native library, so the JVM tests can't cover it. |

### Phase 1: Tier 3 core, read-only assistant

- Orchestrator and task store, rule router plus Gemini Nano router, `JsonGuard`.
- **Policy engine** on `consent_rule`, with every decision logged to `ai_request_log`.
- Agent chat screen in Tier 1.
- One agent end to end (**Healthcare** recommended, since its vault data is the richest), limited
  to questions answered from the vault: "When is my next appointment?", "What medications am I
  on?"
- Fallback when Nano is unavailable.

**Exit:** routing accuracy ≥ 90% on a fixed test set of user phrases, every answer has an audit
row, and nothing leaves the device.

**Weekly plan**

| Week | Step | Work |
|---|---|---|
| 1 | 1.0 Orchestrator core + gate core | Task model and `TaskContext`; `TaskStore` (encrypted `negotiator_task` table, DB v7); `TaskEngine` state machine; `Orchestrator` implementing `NegotiatorFacade` with a stub router; restart recovery. `Purpose`, `PolicyRequest`, deterministic `PolicyEngine` (local read → APPROVE, no consent → DENY, `minimum_required_only` → MINIMIZE, any destination → DENY in Phase 1); `PolicyGate` that logs every decision to `ai_request_log`; Hilt bindings; tests. |
| 2 | 1.1 Router | `IntentSchema`, `RuleRouter` with confidence, a fixed test set of ~100 phrases and an accuracy test. |
| 3 | 1.2 LLM runtime | `NanoRuntime` (wraps `OnDeviceAi`), `PromptTemplates`, `JsonGuard` (schema check, one retry), `NanoRouter` used only when rules are unsure, fallback when Nano is unavailable. |
| 4 | 1.3 Healthcare agent | `IndustryAgent`, `HealthcareAgent`, consent-filtered `VaultGateway` reads; next appointment, medications, allergies, doctors; provenance on every answer. |
| 5 | 1.4 Chat screen and exit | Agent chat screen in Tier 1; on-device run against the exit criteria. |

**Week 1 status (branch `feature/on-device`):** done. 163 unit tests pass (61 new), and debug and
release (R8) builds succeed.

| Item | Where |
|---|---|
| Task storage | `negotiator_task` table, DB v7 (auto-migration 6 → 7, `status` CHECK trigger): `tier2_vault/data/local/db/vault/NegotiatorEntities.kt`; `TaskVault` beside `VaultGateway` in `tier2_vault/gateway/` |
| Orchestrator core | `tier3_negotiator/orchestrator/`: `TaskStore`, `TaskEngine` (state machine, per-task lock, restart recovery), `Orchestrator` (implements `NegotiatorFacade`), `TaskHandler` / `StepResult` / `HandlerRegistry` with `UnsupportedRequestHandler`; `memory/TaskContext` |
| Gate core | `tier3_negotiator/policy/`: `Purpose`, `PolicyRequest`, `Destination`, `PolicyDecision`, `PolicyEngine` (outbound turned off in Phase 1), `PolicyGate` (every decision written to `ai_request_log`) |
| Router placeholder | `tier3_negotiator/router/`: `Route`, `Industry`, `IntentRouter`, `StubRouter` (replaced in week 2) |
| Wiring | `tier3_negotiator/di/NegotiatorModule.kt` |
| Contract change | `TaskUpdate.Cancelled` and `TaskUpdate.isFinal` added |
| Guarantee | Every answer passes through `PolicyGate` before it is shown, so it always has an audit row; an answer the gate denies is never shown. |

**Week 2 status:** done (commit `fd13e75`). 183 unit tests pass, including the accuracy test.

| Item | Where |
|---|---|
| Intent schema | `tier3_negotiator/router/IntentSchema.kt`: 19 intents (6 healthcare, 5 banking, 4 retail, 4 insurance), slots `time_range` and `doctor_name`, a `readOnly` flag per intent, and `isValid()` for checking any router's output |
| Rule router | `tier3_negotiator/router/RuleRouter.kt`: keyword and pattern rules with a confidence score and slot extraction; bound in `NegotiatorModule` in place of `StubRouter` |
| Accuracy test | `RouterPhraseSet` (104 labeled phrases, every intent covered) and `RouterAccuracyTest` (fails below 90%) |
| Device test bench | Debug-only Agent Lab (Profile → Agent Lab, `tier1_ui/feature/agentlab/`): shows each route, the orchestrator's updates and the newest audit rows. Verified on a Pixel 10 Pro XL. |

**Week 3 status:** done (commit `e7eb611`). All Tier 3 unit tests pass; the on-device test passes on a Pixel 10 Pro XL.

| Item | Where |
|---|---|
| Model wrapper | `tier3_negotiator/llm/LlmRuntime.kt`: `LlmRuntime` and `NanoRuntime` (wraps `OnDeviceAi`; per-call temperature and timeout; never starts a download) |
| Prompt | `llm/PromptTemplates.kt`: intent names and meanings, slot rules, 5 worked examples (kept different from the test phrases), user text fenced in message tags as data |
| Output check | `llm/JsonGuard.kt`: finds the JSON object, takes the industry from the intent, tolerates an industry copied into the intent, validates slot values, rejects intents the schema doesn't list |
| Routers | `router/NanoRouter.kt` (temperature 0.1, one retry with the error), `router/HybridRouter.kt` (bound as `IntentRouter`; rules below 0.7 go to Nano; rules' answer on any Nano failure; 32-entry cache). `Route.source` records RULES / NANO / RULES_FALLBACK |
| Tests | JVM: `JsonGuardTest`, `PromptTemplatesTest`, `NanoRouterTest`, `HybridRouterTest` (fake model), `RouterHardPhrasesTest`. Device: `RouterDeviceAccuracyTest` (keeps the app on screen). Phrase sets in `src/sharedTest` |
| Device result | Fixed set 104/104. Hard set 10/11 with Nano versus 3/11 rules alone (miss: 'Order a pizza' -> TRACK_ORDER, harmless). About 0.75 s per Nano decision |
| Constraint found | AICore refuses calls from apps that are not on screen (ErrorCode 30). Routing then falls back to the rules |

**Week 4 status:** done (commit `29354e6`). 241 unit tests pass; verified on a Pixel 10 Pro XL.

| Item | Where |
|---|---|
| Policy before reading | `orchestrator/TaskHandler.kt`: `TaskHandler.needs(route)` returns `DataNeeds`; the `Orchestrator` runs `PolicyGate` first and passes the decision in `TaskScope.consent`. An answer built only from allowed data reuses that decision, so each answer has one audit row |
| Health reads | `tier2_vault/gateway/HealthVault.kt` over new read-only `ClinicalDao` queries (appointments with doctor and clinic, medications with prescriber, allergies, doctors). No schema change |
| Consent filter | `agents/healthcare/ConsentedHealthReads.kt`: a category outside `consent.allowed` is never read; doctor details are blanked without `health.providers` |
| Agent | `agents/IndustryAgent.kt`, `agents/healthcare/HealthcareAgent.kt` (6 intents; template answers with provenance), `agents/TimeRanges.kt` (time_range slots to local dates; weeks start Monday) |
| Sample data | `tier2_vault/dev/HealthSampleData.kt`: fictional doctors, appointments, medications and allergies relative to today, used from the debug Agent Lab; Remove deletes only rows marked as samples |
| Tests | `HealthcareAgentTest` (answers, consent masking, denied categories never read, one audit row end to end, sample data), `TimeRangesTest` |

**Week 5 status:** done. **Phase 1 exit criteria met** on a Pixel 10 Pro XL (2026-11-30).

| Item | Where |
|---|---|
| Chat screen | `tier1_ui/feature/agent/`: `AgentChatScreen`, `AgentChatViewModel` (talks only to `NegotiatorFacade`; shows provenance; answers a task's question with the next message). Opened from the Home card after the vault unlocks |
| Exit check | `androidTest/.../tier3_negotiator/Phase1ExitDeviceTest.kt`: 115 phrases through the real stack with an in-memory sample vault |
| Routing accuracy (>= 90%) | 104/104 on the fixed set; 10/11 on the hard set (`RouterDeviceAccuracyTest`) |
| Every answer audited | 115 questions, 115 `ai_request_log` rows, exactly one each |
| Nothing leaves the device | 0 bytes sent and 0 received by the app while answering (`TrafficStats`) |

**After Phase 1: health record import from a FHIR file** (commit `4db03b4`). This brings part of the Phase 3 FHIR work forward as an offline, user-driven import: no connection to the provider, no network.

| Item | Where |
|---|---|
| Reader | `tier4_vendor/fhir/FhirFileReader.kt`: FHIR R4 JSON (Bundle, resource, array, NDJSON); Practitioner + PractitionerRole, Appointment, Encounter, MedicationRequest/Statement (+ Medication), AllergyIntolerance, Condition; Patient only for the name check; entered-in-error skipped; other types counted |
| Review model | `tier2_vault/healthimport/HealthImportDraft.kt`: format-neutral, so a C-CDA reader can feed the same review and save steps |
| Save | `tier2_vault/healthimport/HealthRecordImporter.kt`: kept items only, one transaction, `fhir_resource` + `SOURCE_OF` link per item, repeat imports skipped, doctors reused by NPI or name, allergies and conditions not duplicated |
| Screen | `tier1_ui/feature/healthimport/`: choose file, check patient, untick items, save, then ask the chat |
| Tests | `FhirFileReaderTest`, `HealthRecordImporterTest` (incl. the Healthcare agent answering from imported records), demo file `test/resources/fhir/demo-patient-bundle.json` |

**AISMv4, 1.22: C-CDA summary import** (commit `4625c8b`). Same review and save steps as FHIR; no schema change.

| Item | Where |
|---|---|
| Reader | `tier4_vendor/ccda/CcdaFileReader.kt`: sections by LOINC (48765-2 allergies, 10160-0 medications, 11450-4 problems, 46240-8 encounters, 18776-5 plan of treatment, 8716-3 vital signs); care team from the header; narrative references resolved; negated entries left out; DTD/XXE refused |
| File front door | `tier4_vendor/HealthRecordFiles.kt`: ZIP (size-limited; several summaries merged by entry id), C-CDA XML or FHIR JSON |
| Storage | Existing tables. Per-item provenance `CDA:<kind>` records keyed by the entry's CDA id (hash if none), the whole document once as `ClinicalDocument`; `vital_sign`; `medication.drug_code` |
| Tests | `CcdaFileReaderTest`, `HealthRecordFilesTest`, `HealthRecordImporterCcdaTest` with `test/resources/ccda/demo-health-summary.xml` |

### Phase 2: All four agents and local workflows

- **First: database-driven agent framework** (steps 2.0a – 2.0f). Agents, intents, tools, prompts,
  workflows and business rules become registry tables, so new agents are added as configuration.
  Design: [AISMv4_PHASE2_AGENT_FRAMEWORK.md](AISMv4_PHASE2_AGENT_FRAMEWORK.md).
  **Done 2026-12-03** (2.0a – 2.0f): config database and catalog, router from the catalog, compiled
  tools run by a generic agent, the workflow runner (also 2.5 / 2.6), vault v8 (chat history,
  execution log, per-agent consent) and stricter-only policy rules. A test-only Demo agent defined
  purely in configuration answers end to end. Per-step status is in the design doc.
- Banking, Retail and Insurance agents (read-only Q&A plus local actions).
  **Banking (2.1) done 2026-12-03:** seed file + 4 vault reads (balances, spending, recurring
  charges, recent charges); disputes answer "not yet". Status in the design doc.
- Workflow engine with ask-user steps and the **approval sheet**.
- Local workflows: medication reminder set-up, spending summary, return-window alerts, coverage
  explainer from the stored policy.
- OCR ingestion v1 (part of Tier 4, but local only): scan a receipt, insurance card or lab report,
  extract the fields with Nano, have the user confirm, and save to the vault.

**Exit:** each industry has at least 3 working intents and 1 multi-step workflow, and OCR
extraction is reviewed by the user before anything is saved.

### Phase 3: Tier 4 foundation, first live connector

- `VendorConnector` SPI, verification, Keystore credential store, request outbox with WorkManager.
- `vendor_connection` consent flow in the UI (connect, grant, revoke).
- First live connector: **FHIR** (patient-access APIs, read-only import into `fhir_resource` and
  the clinical tables). It's a standard API with sandbox servers available.
- Policy decisions now gate outbound data (`MASK` / `MINIMIZE` applied to payloads).
- Hybrid AI and web search (3.12 – 3.16): outbound filter, web search and cloud AI connectors,
  relay server, a configuration-only GENERAL agent. See `docs/AISMv4_HYBRID_AI_WEB.md`.
- Privacy and legal review (R.6) before any of this ships, now including HIPAA safeguards, the FTC
  Health Breach Notification Rule and state health privacy laws.

**Exit:** connect a FHIR sandbox, import records, revoke consent, and confirm that no further
calls are made. Every request and response is stored and verified.

### Phase 4: Negotiation, outbound actions across industries

- Connectors for banking (an aggregator), insurance (eligibility and claims), retail (order and
  return APIs where available, with OCR/manual fallback), and QBO.
- Outbound workflows: book an appointment, dispute a charge, start a return, file and track a
  claim, each with the full flow (draft → policy → approval → send → verify → store → report).
- Vendor replies arrive as events that resume waiting tasks.
- Hardening: evaluation suites per agent, a prompt-injection test set for vendor and OCR text
  (that text is treated as data, never as instructions), performance on low-end supported
  devices, and a privacy review.

**Exit:** at least one outbound workflow per industry works against a sandbox or test vendor,
with user approval on every send and a complete audit trail.

### Phase summary

| Phase | Tier 3 | Tier 4 | Tier 1 / 2 changes |
|---|---|---|---|
| 0 | Interfaces only | Interfaces only | Rename packages, encrypt the DB, `VaultGateway` |
| 1 | Orchestrator, router, policy, Healthcare Q&A | none | Chat screen |
| 2 | All 4 agents, workflow engine | OCR ingestion (local) | Approval sheet, scan review |
| 3 | Policy gates outbound data | SPI, verification, outbox, FHIR | Connections and consent screens |
| 4 | Negotiation workflows, event resume | Banking, insurance, retail and QBO connectors | Task tracking |

---

## 7. Risks and mitigations

| Risk | Mitigation |
|---|---|
| Gemini Nano is not available on many devices | Rule router and form fallbacks from Phase 1. AI is an enhancement, not a requirement. |
| Small model makes routing or extraction mistakes | Constrained JSON plus schema validation, rules first, user confirmation of extracted fields |
| Prompt injection through vendor responses or OCR text | Text from outside is passed to the model as quoted data. Tool calls come only from the user's turn. The policy engine is independent of the model. |
| Vendor APIs need partnerships | Start with open standards (FHIR) and sandboxes, keep `MANUAL` / `OCR` connectors as fallbacks |
| Regulatory exposure (HIPAA, GLBA, PCI, state insurance rules) | Data stays on the device, consent is minimal and specific, audit is complete, and the user approves every disclosure. Legal review before Phase 4 goes live. |
| Database encryption migration fails on existing installs | Migration tests with the v5 database, a backup before converting, verification on real devices |
