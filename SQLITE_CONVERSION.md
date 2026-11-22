# AI-ShieldMe — Room → 3NF SQLite Conversion

Detailed description of the conversion of the AI-ShieldMe Android app's Room database to the
**AI-ShieldMe 3NF SQLite schema** (`ai_shieldme_3nf_schema-Complete`), plus the new
**Insurance** industry.

| | |
|---|---|
| Repository | `https://github.com/nammoy/AISMv2`, branch `main` |
| Local copy | `D:\AISMv21-withSQLite` (this folder) |
| Commits | `3648a70` conversion + Insurance · `75f9b01` 2×2 industry grid · `bd75eb2` merge into `main` |
| App ID | `com.app.aisheildme.namtran` (was `com.app.aisheildme.bytrix`, the "Bytrix" app on the phone, when this conversion was done) |
| Source of the design | `D:\A-InstructionConvertToSQLite\ai_shieldme_3nf_schema-Complete.txt` and `ConvertToSQLite.docx` |

---

## 1. Summary

- **Room stays the Kotlin interface; SQLite is the engine.** Every table in the 3NF schema is now a
  Room `@Entity`, grouped into module DAOs.
- **Exact match with the schema.** The Room schema was checked against the SQL file column by column:
  **57 tables, 405 columns, 85 foreign keys (same `ON DELETE` rules), 48 UNIQUE constraints, 19 named
  indexes — no differences.**
- **CHECK constraints are enforced in the database** through 94 triggers, because Room cannot declare
  `CHECK`.
- **Non-destructive upgrade.** The database goes from version 1 to version 5 in four add-only steps.
  The existing check-in summaries and the database file name are preserved; there is no
  "wipe and recreate" fallback.
- **Insurance is the 4th industry** (Retail, Banking, Healthcare, Insurance), stored locally in the
  11 insurance tables.
- **36 new tests** (migration, referential integrity, queries) — all 92 tests in the project pass.
- **Verified on a Pixel 10 Pro XL** with a real account: database at version 5, a policy saved through
  the UI and found correctly joined across the insurance tables, 0 foreign-key violations.

---

## 2. Before and after

| | Before | After |
|---|---|---|
| Room database | `AppDatabase` v1, 1 table, schema export off | `AppDatabase` v5, 58 tables, schema export on |
| Tables | `checkin_ai_summaries` | `checkin_ai_summaries` + all 57 3NF tables |
| DAOs | `CheckInHistoryDao` | + `CoreDao`, `ClinicalDao`, `CommerceDao`, `FinanceDao`, `InsuranceDao` |
| Migrations | none | 4 `@AutoMigration`s (1→2→3→4→5) |
| Industries | Retail, Banking, Healthcare | + **Insurance** |
| Database tests | none | 36 (Robolectric, run on the PC) |

The database file is still **`checkin_history.db`**, so existing installs upgrade in place.

---

## 3. The schema in Room

### 3.1 Tables by module (57)

| Module | Tables | Entity file | DAO |
|---|---|---|---|
| 0. Core / main user | `individual_user`, `user_contact_method`, `user_address`, `organization`, `vendor_connection`, `consent_rule` | `CoreEntities.kt` | `CoreDao` |
| Domain link & audit | `user_domain_record_link`, `ai_request_log` | `CoreEntities.kt` | `CoreDao` |
| 2. Reservation | `reservation`, `reservation_participant` | `ClinicalEntities.kt` | `ClinicalDao` |
| 3. Doctor | `doctor`, `user_doctor_relationship`, `doctor_visit` | `ClinicalEntities.kt` | `ClinicalDao` |
| 4. Personal health | `health_condition`, `medication`, `user_medication`, `allergy`, `vital_sign` | `ClinicalEntities.kt` | `ClinicalDao` |
| 7. FHIR | `fhir_resource_type`, `fhir_resource`, `fhir_resource_link` | `ClinicalEntities.kt` | `ClinicalDao` |
| 1. Purchase | `purchase_order`, `product_catalog`, `purchase_line_item` | `CommerceEntities.kt` | `CommerceDao` |
| 5. Retail | `retail_profile`, `retail_preference`, `retail_return` | `CommerceEntities.kt` | `CommerceDao` |
| 6. Banking | `bank_account`, `banking_transaction` | `CommerceEntities.kt` | `CommerceDao` |
| 8. QuickBooks Online | `qbo_company`, `qbo_account`, `qbo_customer`, `qbo_vendor`, `qbo_transaction`, `qbo_transaction_line` | `CommerceEntities.kt` | `FinanceDao` |
| 9. Credit Karma | `credit_karma_profile`, `credit_bureau`, `credit_score_model`, `credit_score_history`, `credit_report_snapshot`, `credit_account_type`, `credit_report_account`, `credit_inquiry`, `credit_factor`, `credit_score_factor_result`, `credit_recommendation` | `CommerceEntities.kt` | `FinanceDao` |
| 10. Insurance | `insurance_provider`, `insurance_policy_type`, `insurance_plan`, `insurance_policy`, `insurance_member`, `insurance_coverage_category`, `insurance_policy_coverage`, `insurance_premium`, `insurance_claim`, `insurance_claim_line`, `insurance_document` | `InsuranceEntities.kt` | `InsuranceDao` |

> The schema file's header says 56 tables; it actually defines **57**.

Entity names follow the table names (`individual_user` → `IndividualUserEntity`). Entity property
names are **identical to the SQL column names** (`user_id`, `coverage_start_date`, …) so every entity
can be audited line by line against the SQL file.

### 3.2 SQLite → Room mapping rules

| SQLite | Room / Kotlin |
|---|---|
| `INTEGER PRIMARY KEY AUTOINCREMENT` | `@PrimaryKey(autoGenerate = true) val id: Long = 0` |
| `TEXT` / `REAL` / `INTEGER` | `String` / `Double` / `Long` |
| `NOT NULL` | non-null Kotlin type; nullable columns are `?` |
| `0/1` flag columns | `Boolean` (stored as INTEGER 0/1) |
| `DEFAULT x` | `@ColumnInfo(defaultValue = "x")`, including `CURRENT_TIMESTAMP` |
| `FOREIGN KEY … ON DELETE CASCADE` | `@ForeignKey(onDelete = CASCADE)`; all others `NO_ACTION`, as in the SQL |
| `UNIQUE(a, b, …)` | `@Index(value = [...], unique = true)` |
| `CREATE INDEX idx_…` | `@Index(name = "idx_…")` with the same name |
| `CHECK (col IN (...))` | Kotlin `enum` (stored as TEXT) **+** database trigger (§4.1) |
| Dates / timestamps | `TEXT`. Timestamps use SQLite's `CURRENT_TIMESTAMP` format `YYYY-MM-DD HH:MM:SS` (UTC) via `VaultTime`; plain dates use `YYYY-MM-DD` |

Extra indexes were added on foreign-key columns that are not already the first column of an index
(Room warns about these, and they speed up joins and cascades). They do not change behaviour.

### 3.3 Enums (`VaultEnums.kt`)

Every `CHECK (… IN (...))` list in the schema has a matching Kotlin enum whose constant names equal
the SQL values exactly — e.g. `ContactType { EMAIL, PHONE, MOBILE, FAX, OTHER }`,
`PolicyStatus { PENDING, ACTIVE, LAPSED, CANCELLED, EXPIRED, TERMINATED, UNKNOWN }`,
`ClaimType`, `NetworkType`, `MetalLevel`, `VitalType`, `BankTransactionType`, `QboTransactionType`,
`CreditBureauName`, and so on (36 enums). `ai_request_log.request_domain` has its own enum
(`AiRequestDomain`) because it allows `GENERAL` in addition to the 10 domains.

---

## 4. What Room cannot express, and how it is handled (`VaultSchemaExtras.kt`)

### 4.1 CHECK constraints → triggers

Room has no way to declare `CHECK`. On a fresh install Room creates the tables itself, and SQLite
cannot add a CHECK to an existing table — so inline CHECKs would exist on upgraded installs but not
on fresh ones. Instead, each rule becomes a pair of triggers that behave identically on both paths:

```sql
CREATE TRIGGER chk_insurance_claim_claim_type_ins BEFORE INSERT ON insurance_claim
WHEN NEW.claim_type IS NOT NULL AND NEW.claim_type NOT IN ('MEDICAL','DENTAL',…,'OTHER')
BEGIN SELECT RAISE(ABORT, 'CHECK constraint failed: insurance_claim.claim_type'); END;
-- plus the same rule as BEFORE UPDATE OF claim_type
```

- 46 column rules × (insert + update) = 92 triggers, plus 2 for the row rule below = **94 triggers**.
- `NULL` passes, exactly like SQL `CHECK` semantics.
- The allowed-value lists are generated from the Kotlin enums, so the app and the database share one
  source of truth.

### 4.2 Extra row rule

`insurance_document` lets both `insurance_policy_id` and `insurance_claim_id` be NULL in the schema,
which would allow an orphan document. A trigger requires at least one of them.

### 4.3 Seed / reference data

All `INSERT OR IGNORE` blocks from the schema are applied: 14 FHIR resource types, 4 credit bureaus,
2 credit score models, 7 credit account types, 6 credit factors, 11 insurance policy types,
14 insurance coverage categories.

**Bug fixed in the seed data:** `('FICO', NULL, 300, 850)` — SQLite treats NULLs as distinct in
`UNIQUE(model_name, model_version)`, so `INSERT OR IGNORE` would add a *new* FICO row every time the
seed ran. It is now inserted only `WHERE NOT EXISTS`. Your data is unchanged (still `NULL` version);
a test confirms there is exactly one FICO row after repeated runs.

### 4.4 When the extras run

`VaultSchemaExtras.apply(db)` is idempotent (`CREATE TRIGGER IF NOT EXISTS`, `INSERT OR IGNORE`) and
only touches tables that already exist. It runs:

- on a **fresh install**, from `AppDatabase.CreateCallback.onCreate`;
- after **every upgrade step**, from `AppDatabase.VaultExtrasSpec.onPostMigrate`.

### 4.5 Polymorphic links

`fhir_resource_link(local_table_name, local_record_id)` and
`user_domain_record_link(table_name, record_id)` point to "any table" by name, so SQLite cannot
enforce them with a foreign key. Integrity for these is the responsibility of the DAO code.

### 4.6 Foreign keys

Room turns on `PRAGMA foreign_keys = ON` automatically because foreign keys are declared; a test
asserts it.

---

## 5. Migration (upgrade) plan

| Version | Adds | Seeds |
|---|---|---|
| 1 | `checkin_ai_summaries` (original) | — |
| 2 | Core: `individual_user`, `user_contact_method`, `user_address`, `organization`, `vendor_connection`, `consent_rule`, `user_domain_record_link`, `ai_request_log` | — |
| 3 | Reservation, Doctor, Personal health, FHIR | FHIR resource types |
| 4 | Purchase, Retail, Banking, QuickBooks Online, Credit Karma | Credit reference data |
| 5 | Insurance (11 tables) | Policy types, coverage categories |

- Each step is a Room **`@AutoMigration`** that only **adds** tables; existing rows are never touched.
- **Insurance is last** because its tables reference `banking_transaction`, `qbo_transaction`,
  `doctor` and `fhir_resource`, which must already exist.
- **No `fallbackToDestructiveMigration()`**: a missing migration fails loudly instead of wiping data.
- Exported schema JSON for every version is in `app/schemas/…AppDatabase/1.json … 5.json`. These files
  **must stay in git** — upgrade tests and future auto-migrations depend on them.

---

## 6. Users in the vault (`VaultUserRepository.kt`)

- The signed-in server account is mapped to one `individual_user` row; the server user id is stored
  in `external_user_uuid`.
- Name, date of birth and gender come from the profile; email (primary) and mobile number go into
  `user_contact_method` (idempotent thanks to the UNIQUE constraint).
- Several accounts on one device each get their own rows. **Nothing is deleted on logout.**
- Deleting an `individual_user` cascades to everything the user owns (policies, claims, visits,
  transactions, …); shared reference data such as `organization`, `doctor` and `medication` stays.

---

## 7. Insurance — the 4th industry

### 7.1 Where the data lives
The server has no insurance endpoint, so Insurance is **local-first**: the 11 `insurance_*` tables are
the source of truth. The only server input is the profile's existing insurance info (provider, policy
number, group number), used to pre-fill the first "Add Policy" form.

### 7.2 Screens (`feature/insurance/`)

| Screen | What it does |
|---|---|
| **Home** | 4th industry card with a shield icon. Cards are a 2×2 grid so labels never wrap. |
| **Insurance** | List of policies (insurer · type · plan · policy #, status). Active policies first. Empty state explains data stays on the device. |
| **Add Policy** | Type of insurance (11 types), company and phone, plan name/code, network (HMO/PPO/EPO/POS/HDHP for health-type policies), policy/member ID, group number, coverage start/end (YYYY-MM-DD). |
| **Policy detail** | Policy summary; **Coverage** (deductible, copay, limit per category); **Premiums** (tap to mark paid); **Claims** (number, status, service date, billed/paid); delete policy with confirmation (cascades to everything under it). |

### 7.3 Rules (`InsuranceRepository.kt`)
- Required: insurance company, plan name, policy number, coverage start date. Dates must be valid
  `YYYY-MM-DD`; end date cannot be before start date.
- Policy status is set from the dates: start in the future → **Pending**; end in the past →
  **Expired**; otherwise **Active**.
- Provider and plan are looked up by their natural keys before inserting, so entering the same insurer
  and plan twice re-uses the rows. Creating a policy also adds the user as a `SELF` member — all in one
  transaction.
- Duplicate policy numbers, premium periods or claim numbers are rejected by the UNIQUE constraints and
  shown as a friendly message.

---

## 8. Tests

All run on the PC with Robolectric (no emulator needed): `gradlew :app:testDebugUnitTest`.

| Test class | Covers |
|---|---|
| `VaultMigrationTest` (4) | v1 database is valid; 1→5 keeps the check-in summary; each step validates against the Room schema; a migrated database is **identical** to a fresh install (tables, indexes, triggers, seed counts) |
| `CoreVaultTest` (7) | foreign keys on; CHECK triggers on insert and update; schema defaults; cascade from user; organization uniqueness; contacts idempotent; external-id lookup |
| `ClinicalVaultTest` (8) | FHIR seeds; FK rejection; `NO ACTION` blocks deleting a referenced doctor; cascades; allergy uniqueness; triggers incl. NULL allowed; vitals query; FHIR link cascade |
| `CommerceFinanceVaultTest` (6) | credit seeds exactly once (FICO fix); purchase lines cascade but returned lines block deletion; order-number uniqueness; banking balance and date-range queries; QBO cascade and line uniqueness; credit score history with seeded references |
| `InsuranceVaultTest` (9) | seeds; provider/plan re-use and SELF member; duplicate policy rolled back; summary join + claim count + ordering; policy delete cascade; user delete cascade; document must belong to policy or claim; premium ↔ bank transaction FK; triggers |
| `InsuranceRepositoryRulesTest` (2) | status from dates; date validation messages |

Result: **92 tests, 0 failures** (36 new + 56 existing).

---

## 9. Verification performed

1. **Schema audit** — scripted comparison of `app/schemas/…/5.json` with the SQL file: tables,
   columns (name, type, NOT NULL, default), foreign keys (incl. ON DELETE), UNIQUE constraints and
   named indexes. No differences.
2. **Builds** — debug and release (R8-minified) both build. Schema JSON is packaged in the debug APK
   only (needed by the tests), never in release.
3. **Pixel 10 Pro XL (Android 17)** — signed in with a real account: database at version 5,
   58 tables, 94 triggers, seed data correct, one `individual_user`, a policy created through the UI
   (`m100 · Gold PPO Test · Test Health Co · LIFE · ACTIVE`) correctly joined across
   policy → plan → provider → policy type, `PRAGMA foreign_key_check` = 0 violations.

---

## 10. Building and running

- **JDK**: `java` is not on the PATH. Use Android Studio's bundled JDK 25:
  `$env:JAVA_HOME = "C:\Program Files\Android\Android Studio1\jbr"` (Gradle wrapper 9.2.1).
- **`local.properties`** must contain `sdk.dir` and **`AISHIELD_APP_TOKEN`** — without the token every
  server call is rejected ("Authorization header is not defined"). This folder already has a copy;
  the file is git-ignored and never pushed.
- Build: `.\gradlew.bat :app:assembleDebug` · Tests: `.\gradlew.bat :app:testDebugUnitTest`

---

## 11. Known limitations and possible next steps

| Item | Status |
|---|---|
| **Encryption** | The 3NF database is plain SQLite. The NewAISMv12 ("namTran") project has a SQLCipher-encrypted vault with a Keystore-wrapped key; merging the two is a separate piece of work. |
| **Healthcare / Retail / Banking** | Still read from the server (by decision). Their 3NF tables exist and are tested but stay empty until a sync is added. |
| **Fields with no place in the schema** | Emergency contacts, driver's license, blood group, retail order extras (voucher, coins, delivery fee, payment method, logo), bank *statements* — left on the server. |
| **Profile fields that don't fit NOT NULL columns** | Single-string address vs `line1`/`city`; single-string doctor name vs first/last name. |
| **AI Negotiator** | `consent_rule` and `ai_request_log` exist but nothing writes to them yet. |
| **Money as REAL** | Kept as in the schema; consider integer cents if exact arithmetic is needed. |
| **Date entry** | Typed as YYYY-MM-DD; a date picker would be friendlier. |

---

## 12. File index

```
app/build.gradle.kts                      Room Gradle plugin, schemaDirectory, test deps, debug-only schema assets
gradle/libs.versions.toml                 room-testing, robolectric, androidx-test-core
app/schemas/…AppDatabase/1..5.json        exported schema per version (keep in git)

app/src/main/kotlin/com/app/aisheildme/namtran/
  data/local/db/AppDatabase.kt            @Database v5, entity list, auto-migrations, callbacks
  data/local/db/CheckInHistory.kt         original check-in summary entity + DAO (unchanged table)
  data/local/db/vault/
    CoreEntities.kt                       core user tables, domain link, AI request log
    ClinicalEntities.kt                   reservation, doctor, personal health, FHIR
    CommerceEntities.kt                   purchase, retail, banking, QuickBooks, Credit Karma
    InsuranceEntities.kt                  11 insurance tables
    VaultEnums.kt                         enums mirroring every CHECK list
    VaultSchemaExtras.kt                  CHECK triggers, row rule, seed data
    VaultDaos.kt                          CoreDao, ClinicalDao, CommerceDao, FinanceDao, InsuranceDao
    VaultTime.kt                          timestamp format helper
  data/repository/VaultUserRepository.kt  signed-in account ↔ individual_user
  data/repository/InsuranceRepository.kt  insurance rules, validation, pre-fill
  feature/insurance/InsuranceScreens.kt   list, add policy, policy detail
  feature/insurance/InsuranceViewModels.kt
  feature/home/HomeScreen.kt, HomeViewModel.kt   Insurance card, 2×2 grid
  navigation/Destinations.kt, AppNavHost.kt      Insurance routes
  di/DataModule.kt                        database builder (no destructive fallback), DAO providers

app/src/test/kotlin/com/app/aisheildme/namtran/
  data/local/db/VaultMigrationTest.kt, CoreVaultTest.kt, ClinicalVaultTest.kt,
  CommerceFinanceVaultTest.kt, InsuranceVaultTest.kt, VaultTestDb.kt
  data/InsuranceRepositoryRulesTest.kt
```
