# AISMv4 Architecture

AISMv4 (AI-ShieldMe) is a personal AI agent that runs entirely on an Android phone. It keeps the
user's healthcare, banking, retail and insurance records in an encrypted on-device vault and uses
Gemini Nano for reasoning. **It does not rely on any external server:** sign-in, the vault, the
policy engine and the AI all run on the device, and no personal data leaves it unless the user's
consent rules allow it and the user approves.

This page is the overview and the current status. The full design (components, interfaces, the
end-to-end flow, risks and every phase in detail) is in
[`docs/AISMv3_ARCHITECTURE.md`](docs/AISMv3_ARCHITECTURE.md).

| | |
|---|---|
| Owner | Nam Tran, all rights reserved (see [`LICENSE`](LICENSE)) |
| Repository | `github.com/nammoy/AISMv40` (private), branch `main`, local `C:\AISMv40` |
| Based on | AISMv3 after Phase 1 and the FHIR import (`nammoy/AISMv30`, commit `497c598`). AISMv3 is kept frozen; new work happens here |
| Android ID | `com.app.aisheildme.namtran.v4`: installs beside AISMv3 with its own separate vault |
| Package | `com.app.aisheildme.namtran` |
| Platform | Android, Kotlin, Jetpack Compose, Hilt, Room + SQLCipher, min API 26 |
| On-device model | Gemini Nano through the ML Kit GenAI Prompt API |

---

## The four tiers

```
┌────────────────────────────────────────────────────────────────┐
│ Tier 1 · UI                                       tier1_ui      │
│ Compose screens, ViewModels, chat, approval sheet              │
└──────────────▲──────────────────────────────┬──────────────────┘
               │ TaskUpdate flow               │ NegotiatorFacade
┌──────────────┴──────────────────────────────▼──────────────────┐
│ Tier 3 · AI Negotiator                     tier3_negotiator     │
│ Orchestrator · router · industry agents · workflows            │
│ Policy engine + gate · Gemini Nano runtime · task memory       │
└─────┬─────────────────────────────────────────────┬────────────┘
      │ VaultGateway / TaskVault                     │ VendorGateway
┌─────▼──────────────────────────┐   ┌──────────────▼────────────┐
│ Tier 2 · Secure Data Vault     │◄──│ Tier 4 · Vendor Interaction│
│ tier2_vault                    │   │ tier4_vendor               │
│ Encrypted Room DB (3NF),       │   │ verification, connectors,  │
│ local accounts, consent, audit │   │ OCR, request outbox        │
└────────────────────────────────┘   └────────────────────────────┘
```

| Tier | Package | Role | Status |
|---|---|---|---|
| 1 · UI | `tier1_ui` | Compose screens and ViewModels, the "Ask AI-ShieldMe" agent chat | Done |
| 2 · Secure Data Vault | `tier2_vault` | Encrypted Room/SQLCipher DB (v7), repositories, `VaultGateway`, `TaskVault`, data categories, local accounts | Done |
| 3 · AI Negotiator | `tier3_negotiator` | Orchestrator, policy engine and gate, router, agents, workflows, Gemini Nano runtime | Phase 1 done (read-only Healthcare assistant); Phase 2 next |
| 4 · Vendor Interaction | `tier4_vendor` | Verification, connectors, OCR, outbound requests | Interface only |

**Rules every tier follows**

- On-device first: reasoning runs on Gemini Nano; nothing goes to a cloud LLM or a backend.
- The vault is the single source of truth; agents never keep their own copy of personal data.
- Policy before action: a deterministic policy engine decides `APPROVE`, `DENY`, `ASK_USER`,
  `MASK` or `MINIMIZE`. The model suggests; it can never override a rule.
- Full audit: every decision is written to `ai_request_log`.
- The user approves anything outward-facing (send, book, pay, file, dispute).
- If Gemini Nano is unavailable, rules and forms keep the app working.

---

## Phase status

| Phase | Scope | Status |
|---|---|---|
| 0 | Foundation: package rename, encrypted vault, `VaultGateway`, data categories, Tier 3/4 interfaces | ✅ Done |
| 1 | Tier 3 core: a read-only Healthcare assistant | ✅ Done (exit check passed on a Pixel 10 Pro XL, 2026-11-30) |
| 2 | All four agents, workflow engine, approval sheet, on-device OCR | ⏳ Not started |
| 3 | Tier 4 foundation: connector SPI, verification, outbox, first FHIR connector | ⏳ Not started |
| 4 | Outbound negotiation workflows across all four industries | ⏳ Not started |

### Phase 1 by week

| Week | Step | Status |
|---|---|---|
| 1 | Orchestrator core + policy gate core | ✅ Done (commit `12a66dc`) |
| 2 | Router: `IntentSchema`, `RuleRouter`, ~100-phrase accuracy test set | ✅ Done (commit `fd13e75`) |
| 3 | LLM runtime: `NanoRuntime`, `JsonGuard`, `NanoRouter`, fallback when Nano is unavailable | ✅ Done (commit `e7eb611`) |
| 4 | Healthcare agent: appointments, medications, allergies, doctors | ✅ Done (commit `29354e6`) |
| 5 | Agent chat screen and on-device exit check | ✅ Done |

**Phase 1 exit:** routing accuracy ≥ 90% on a fixed phrase set, every answer has an audit row, and
nothing leaves the device.

---

## Completed so far

**Phase 0: Foundation**
- Packages renamed to `tier1_ui` / `tier2_vault`.
- Vault encrypted at rest with SQLCipher; the key is wrapped by an Android Keystore key. A
  crash-safe one-time conversion upgrades an existing unencrypted database, and app data is kept
  out of backup and device transfer. Verified on a Pixel 10 Pro XL.
- `VaultGateway` (consent in force, audit log) and 26 data categories with fixed codes.
- `NegotiatorFacade` and `VendorGateway` contracts.

**Moving fully on-device, stage 1**
- Local accounts (DB v6): password and PIN stored only as salted hashes on the device, with
  PIN-based password recovery.
- Firebase removed.

**Phase 1, week 1: orchestrator core and gate core**
- `negotiator_task` table (DB v7) so tasks survive the app closing.
- `TaskEngine` state machine (RUNNING, WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED), per-task
  locking, and restart recovery.
- `Orchestrator` implementing `NegotiatorFacade`.
- `PolicyEngine` (deterministic; outbound sharing turned off in Phase 1) and `PolicyGate`, which
  logs every decision. Every answer passes the gate before it is shown.
- 163 unit tests pass; debug and release builds succeed.

**Phase 1, week 2: rule router**
- `IntentSchema`: 19 intents across the four industries, with two slots (`time_range`,
  `doctor_name`) and a read-only flag for each intent.
- `RuleRouter`: deterministic routing with a confidence score and slot extraction; Hilt binds it in
  place of the week 1 stub.
- A fixed set of 104 labeled phrases covering every intent, and an accuracy test that holds the
  router to the Phase 1 bar of 90% or better.
- 183 unit tests pass (2026-11-30).

**Agent Lab (debug builds only)**
- Profile → Agent Lab: type or pick a sentence and see the route (industry, intent, confidence,
  slots, schema check), the orchestrator's updates, and the newest `ai_request_log` rows.
- Only added to the navigation when `BuildConfig.DEBUG` is true. Verified on a Pixel 10 Pro XL
  after a clean install, together with on-device sign-up and sign-in.

**Phase 1, week 3: Gemini Nano router**
- `HybridRouter` is now the app's router: the rules answer first, and Gemini Nano is asked only
  when the rules are below 70% confident. If Nano is not ready, too slow or gives an invalid reply,
  the rules' answer stands, so routing works with or without the model.
- `NanoRuntime` (timeout, no download in the middle of a question), `PromptTemplates` (the user's
  text is fenced as data; no vault data), `JsonGuard` (every reply checked against the intent
  schema; the industry always comes from the intent), `NanoRouter` (one retry).
- Measured on a Pixel 10 Pro XL: fixed phrase set 104/104; 11 hard phrases the rules can't handle
  went from 3/11 (rules alone) to 10/11; about 0.75 s per question Nano decides.
- Gemini Nano only answers while the app is on screen (AICore blocks background use). Any later
  background work must use the rules or wait for the app to be opened.
- Agent Lab shows who decided each route and the model's status, with a Download button.

**Phase 1, week 4: Healthcare agent**
- Answers from the vault, read-only: next appointment (optionally with a named doctor), appointments in a
  time range, current medications, allergies, and the user's doctors with contact details. Each answer
  says where it came from. Answers use fixed templates, not the model, so they are exact and work
  without Gemini Nano. Booking is explained as not available yet and reads nothing.
- Policy before reading: the agent declares the data it needs, the orchestrator asks the policy gate and
  logs the decision first, and the agent can read only the allowed categories (`ConsentedHealthReads`).
  Still exactly one audit row per answer.
- Agent Lab can add and remove fictional sample health data (marked "(sample)"; real records untouched).
- 241 unit tests pass; verified on a Pixel 10 Pro XL with sample data.

**Phase 1, week 5: chat screen and exit check**
- "Ask AI-ShieldMe" on the Home screen opens the agent chat after the vault is unlocked. Each answer
  shows where it came from; suggestion chips help first-time use.
- Exit check on a Pixel 10 Pro XL (`Phase1ExitDeviceTest`, real router, orchestrator, gate and agent,
  in-memory vault with sample data): 115/115 questions answered, exactly one audit row each, and
  0 bytes sent or received by the app while answering. Fixed-set routing accuracy 104/104.
- 245 unit tests pass. **Phase 1 is complete.**

**After Phase 1: importing health records (FHIR file)**
- Healthcare → Import health records (after the vault unlocks): choose a FHIR R4 JSON file downloaded from
  a patient portal (Bundle, single resource, JSON array or NDJSON). The file is read on the phone only.
- Imports doctors (with specialty, clinic and phone from PractitionerRole), appointments and past visits,
  medications, allergies and conditions. The review screen shows whose records they are and lets the user
  untick anything; record types not supported yet are listed, not imported.
- Saved in one transaction. Each item is linked to its original record (`fhir_resource` + `SOURCE_OF`
  link), so importing the same file twice adds nothing; existing doctors, allergies and conditions are not
  duplicated. The Healthcare agent and the chat answer from imported records.
- Code: `tier4_vendor/fhir/FhirFileReader`, `tier2_vault/healthimport/` (`HealthImportDraft`,
  `HealthRecordImporter`), `tier1_ui/feature/healthimport/`. A fictional demo export is in
  `app/src/test/resources/fhir/demo-patient-bundle.json`. 259 unit tests pass.
- C-CDA (.xml) summaries and portal .zip downloads are supported too (1.22, below).

**AISMv4, 1.22: importing C-CDA health summaries**
- The import also reads C-CDA / CCD summaries (.xml), the file many MyChart "download my record" options give, and
  .zip downloads (several summaries in one ZIP are merged; stylesheets and index files are ignored).
- Reads the care team, allergies (reaction, severity), medications (dose, timing, status, prescriber, RxNorm),
  problems, past visits, planned appointments and vital signs (blood pressure as one reading). Lab results and
  immunizations are listed as not imported yet.
- No schema change: each item links to its own C-CDA entry (so re-importing adds nothing), the whole document
  is kept once as a `ClinicalDocument` source record, vital signs go into `vital_sign` and drug codes into
  `medication`. DTDs and external entities are refused; ZIP sizes are limited.
- Code: `tier4_vendor/ccda/CcdaFileReader`, `tier4_vendor/HealthRecordFiles`. Demo summary:
  `app/src/test/resources/ccda/demo-health-summary.xml`. 277 unit tests pass; verified on a Pixel 10 Pro XL.

---

## Open work

**Removing the last server code** (the app must not depend on any external server)
- Stage 2: check-in prefill and patient review computed on the device.
- Stage 3: documents, records, notifications, pages, invoices and availability stored locally; then
  remove Retrofit/OkHttp, `tier2_vault/data/remote/`, `NetworkModule` and the `INTERNET`
  permission.
- Remove the remaining backend and Firebase notes from `README.md`, `MIGRATION.md` and
  `SQLITE_CONVERSION.md`.

**To verify on a device**
- DB upgrade v6 → v7 with existing data.
- Unencrypted → encrypted vault upgrade on a phone that already has data.

**Open decision**
- Whether Tier 4 may ever use the network (for example, an insurer eligibility check after the
  user taps Approve). If not, the `INTERNET` permission can be removed permanently after stage 3.
