# AISMv4 Vault Isolation: Tier 2 as its own app

Status: design agreed 2026-12-11. **Build after 2.1h (Banking exit check), before 2.2 Retail.**
Data is not migrated: the new vault starts empty and the user re-registers and re-imports.
The Tier 2 *code* is moved, not rewritten.

## Goal

Stop intruders and malware, including a compromised part of AI-ShieldMe itself, from reading the vault.
Today the vault is already SQLCipher-encrypted with a Keystore-wrapped key, backup is off, unlock needs
fingerprint or face, and only the launcher activity is exported. The remaining gap is that the vault
runs under the **same Android UID** as the code that talks to the network (Tier 3 cloud/web, Tier 4
connectors). Anything that compromises that code can open the vault directly.

## Threat model

| Protects against | Does not protect against |
|---|---|
| Other apps and malware on the phone (separate UID, no exported data, signature-checked service) | A rooted phone or a compromised Android OS/kernel |
| A compromised main app (network code, parsers, a bad library): it can only send typed, validated requests, never SQL, and cannot do sensitive actions without a fresh fingerprint, face or PIN | Someone who already knows the device PIN and has the unlocked phone |
| Backup, device-to-device transfer, `adb backup`, `run-as` on release builds | Screenshots or screen readers of data the user chooses to display |
| A malicious file (CSV, PDF, health file) exploiting a parser in the app that has internet: files are parsed inside the vault, which has no internet | |

## Shape

```
:app   (com.app.aisheildme.namtran.v4)    Tier 1 UI, Tier 3 Negotiator, Tier 4 vendor. INTERNET.
   |  AIDL / Binder, signature permission, cert check per call
   v
:vault (com.app.aisheildme.namtran.vault) Tier 2 only. Own UID. NO INTERNET permission.
        Room + SQLCipher, key wrapped by Android Keystore, file parsers, sensitive-action prompts.
:vault-api  (library)  AIDL interface + Parcelable request/response types. No Room, no SQL.
```

Both APKs are signed with the same key. Tier 1 and Tier 3 share one UID, so the vault sees a single
caller, "the Negotiator app". It is checked per request by *what it asks for*, not by which tier asked.

## Requirements and how each is met

| # | Requirement | Design |
|---|---|---|
| 1 | Tier 2 compiled as an independent Android app | New Gradle application module `:vault`; Tier 2 packages move there. |
| 2 | Own application ID and Android UID | `com.app.aisheildme.namtran.vault`; no `sharedUserId`. |
| 3 | No internet permissions | `:vault` manifest declares no `INTERNET`/`ACCESS_NETWORK_STATE`; a `tools:node="remove"` guard stops a library from merging them in; a build check fails if the merged manifest contains them. |
| 4 | Room/SQLite only inside Tier 2 | Room, DAOs, entities and `vault.db` exist only in `:vault`. `:app` has no Room dependency for vault data (agent_config.db stays in `:app`; it holds no personal data). |
| 5 | SQLCipher | Existing `EncryptedVaultOpenHelperFactory` moves as-is. |
| 6 | Keys protected by Android Keystore | Existing `VaultKeyProvider` moves; key is non-exportable, `setUnlockedDeviceRequired(true)`, StrongBox when available. |
| 7 | AIDL/Binder between Tier 2 and Tier 3 | `IVaultService.aidl` in `:vault-api`; `VaultService` bound service in `:vault`; `VaultClient` in `:app` replaces direct repository/DAO use. Large results are paged; files are passed as `ParcelFileDescriptor`. |
| 8 | Verify the Negotiator's identity and signing certificate on every request | Service guarded by a custom `signature`-level permission. On **every** call: `Binder.getCallingUid()` → `getPackagesForUid` must be exactly `…namtran.v4`, and `PackageManager.hasSigningCertificate(pkg, sha256, CERT_INPUT_SHA256)` must match the pinned release/debug digest. Failure → `SecurityException` + audit row. |
| 9 | No direct SQL from Tier 3 | The AIDL surface is a fixed catalog of typed operations (`listTransactions(filter)`, `spendingByCategory(range)`, `saveAppointment(...)`, ...). No method takes SQL, table names or raw column lists. |
| 10 | Every request validated inside Tier 2 | `VaultRequestValidator` per operation: active unlocked session, user id belongs to session, data area allowed (`DataCategory`), field types/ranges/lengths, page size caps, rate limit per operation. Reject → typed error + audit row. |
| 11 | Extra authentication for highly sensitive operations | The vault shows its own `BiometricPrompt` (BIOMETRIC_STRONG or device credential) using a Keystore key created with `setUserAuthenticationParameters(0, …)` (valid for one use). Covers: export, delete user/vault, undo an import, delete an account, show full account numbers, change unlock settings. |
| 12 | No unauthorized backup, debugging, exported components | Both apps: `allowBackup=false`, `dataExtractionRules` and `fullBackupContent` exclude everything; release `isDebuggable=false`, vault refuses to open if `FLAG_DEBUGGABLE` is set on a release-signed build; `:vault` exports only `VaultService` (permission-protected) and a non-exported auth activity; `:app` exports only the launcher. FileProviders stay `exported=false`. |

## Steps (tracker area "Vault isolation", after 2.1h)

- **V.0** This design, threat model, tracker tasks.
- **V.1** Gradle modules `:vault-api`, `:vault`; signing config shared; manifest checks (no INTERNET, nothing exported but the service).
- **V.2** Move Tier 2 code and its tests into `:vault` (no rewrite); vault opens and migrates its own DB there.
- **V.3** `IVaultService` + `VaultService` with the signature permission and per-call UID + certificate check; `VaultClient` in `:app`.
- **V.4** Typed operation catalog and `VaultRequestValidator`; switch Tier 1 screens and Tier 3 tools from repositories/DAOs to `VaultClient` (≈56 Tier 1 and 19 Tier 3 files).
- **V.5** Sensitive operations behind a fresh biometric/PIN prompt shown by the vault.
- **V.6** File imports (bank CSV/PDF, health files) parsed inside the vault from a `ParcelFileDescriptor`.
- **V.7** Hardening: backup/extraction rules, debuggable checks, exported-component audit, release signing digests pinned.
- **V.8** Tests (validator, caller check with a wrong cert, no-SQL surface, manifest checks) and Pixel check: install both APKs with `adb install -r`, fresh vault, re-register, re-import.

## Notes

- Fresh start: the current in-app vault is deleted after the switch; no handover code.
- Robolectric DAO/engine tests move with the code into `:vault`; Tier 3 tests use a fake `VaultClient`.
- Never use Gradle `connectedAndroidTest` on the user's Pixel (it uninstalls the app and wipes the vault).
