# AISMv4 Hybrid AI and Web Search

Status: plan, decided 2026-12-02. Builds in Phase 3, after the Tier 4 foundation (3.1 – 3.6) and the
approval sheet (2.7). Tracker tasks 3.12 – 3.16, R.11 (decided), R.6 (moved), R.13 (new).

## 1. Goal

Today every answer comes from the vault, on the phone, and nothing leaves the device. That keeps
data private, but the assistant can't answer questions about the outside world ("what are the side
effects of atorvastatin?", "is the clinic open on Saturday?", "what's a good savings rate now?") or
questions too hard for Gemini Nano.

Hybrid AI adds two ways out, both through Tier 4 and both under the user's control:

| Source | Used for | Leaves the phone |
|---|---|---|
| **Vault + on-device AI** (today) | Anything about the user's own records | Nothing |
| **Web search** (REST API) | Public, current facts | The search words only, after the user approves |
| **Cloud AI model** (REST API) | Questions Gemini Nano can't handle well (long reasoning, general knowledge) | The question only, after the user approves; never vault data |

The vault stays the default. The phone tries to answer on-device first; the other two are offered,
never used silently.

## 2. Decisions

1. **The network is allowed, through Tier 4 only** (closes R.11). Tier 1–3 never open a connection.
   The INTERNET permission stays after the old server is removed (R.10 keeps it for Tier 4).
2. **Off by default.** Two separate switches in Profile: "Search the web" and "Ask a cloud AI".
   With both off the app behaves exactly as today (0 bytes on the network).
3. **No vault data leaves for search or cloud AI** in this version. What is sent is the user's own
   question, cleaned by the outbound filter (section 4). A later version may allow chosen fields
   with per-send approval; that needs the legal review (R.6) first.
4. **The user approves every send** and sees the exact text and where it goes (approval sheet, 2.7).
   A later "don't ask again for web searches without health words" option is possible after the
   filter has proven itself.
5. **Replies are untrusted data.** Web pages and cloud replies are never followed as instructions,
   never saved to the vault automatically, and always shown with their source.
6. **A small relay server holds the API keys** (section 6). Keys shipped inside an app can be
   extracted, so production calls go phone → relay → provider. The relay stores nothing.

## 3. How a question flows

```
User question
  │
  ▼
Router (rules → Gemini Nano)                       unchanged
  │
  ├─ vault intent (e.g. NEXT_APPOINTMENT) ─────────► answered on-device, as today
  │
  └─ UNKNOWN or GENERAL.* intent
        │
        ▼
     GENERAL agent (configuration only, like the 2.0f demo agent)
        │  switch off? ─► today's "can't help yet" reply, plus a hint to turn it on
        ▼
     Outbound filter (Tier 3 policy, code) ─► blocked or flagged? ─► user edits or cancels
        ▼
     Approval sheet: "Send 'side effects of atorvastatin' to <search provider>?"  [Send] [Edit] [Cancel]
        ▼
     PolicyGate: one ai_request_log row (purpose WEB_SEARCH or CLOUD_AI)
        ▼
     Tier 4: VendorRequest → relay → provider; response stored as VendorTransaction
        ▼
     On-device: Gemini Nano summarizes the results (web) or the reply is shown as is (cloud)
        ▼
     Answer with provenance: "Source: web (mayoclinic.org, nih.gov)" or "Source: <cloud model>"
```

The workflow is plain configuration on the 2.0d runner: `ASK_USER` (offer) → `APPROVAL` →
`TOOL web.search` → `LLM summarize` (on-device) → `ANSWER`. Nothing in the router, orchestrator or
policy core changes.

## 4. Privacy and compliance rules (in code, never in configuration)

**Outbound filter** (`OutboundFilter`, Tier 3 policy): runs on every outgoing text.
- Blocks: anything read from the vault, and identifiers: names of the user and their contacts and
  doctors, dates of birth, phone numbers, emails, street addresses, member/account/policy/SSN-like
  numbers.
- Flags for the user to review: health words (conditions, medications, procedures) combined with
  anything that could identify the user. "side effects of atorvastatin" passes; "my atorvastatin
  from Dr. Okafor at Lakeview" is flagged and the identifying part removed.
- Unit-tested with a fixed set of good and bad queries; the filter can only remove or block, never add.

**HIPAA and health privacy.** The app is a personal health app, not a provider or health plan, so
HIPAA usually does not apply to it directly; the FTC Health Breach Notification Rule and state
health privacy laws (e.g. Washington My Health My Data, California CMIA / CPRA) do. If a provider
or insurer ever offers the app to its patients, the app becomes a business associate and must meet
HIPAA in full. The design follows HIPAA's safeguards either way:

| Safeguard | How |
|---|---|
| Encryption at rest | SQLCipher vault, Keystore-wrapped key (done) |
| Access control | Vault unlock before any agent runs (done) |
| Audit | One `ai_request_log` row per answer (done); every outbound request and response stored (3.4, 3.5) |
| Minimum necessary | Per-category consent (done); outbound filter; no vault data out |
| Transmission security | TLS with pinning, allow-listed hosts only (3.2) |
| Vendor terms | Search and cloud providers chosen for: no training on our data, zero or short retention, US region option, and a BAA available if the app is ever offered by a provider |
| Breach response | Written breach-notification process (FTC rule) before the first network release (R.6) |
| User rights | Export and delete all my data (R.13) |

The legal review (R.6) moves to **before Phase 3**, the first time any data can leave the phone.
A healthcare privacy lawyer makes the final call.

## 5. Components

| Component | Tier | What |
|---|---|---|
| `Purpose.WEB_SEARCH`, `Purpose.CLOUD_AI` | 3 (policy) | New purposes; consent switches map to them |
| `OutboundFilter` | 3 (policy) | Section 4 |
| GENERAL agent | config | `assets/agent_config/agents/general.json`: intents `WEB_SEARCH`, `ASK_CLOUD`, workflows, prompts; UNKNOWN routes offer it |
| `web.search` tool | 3 → 4 | `tool_registry`: kind `VENDOR_REQUEST`, side effect `OUTBOUND`, requires approval |
| `cloud.answer` tool | 3 → 4 | kind `LLM`, side effect `OUTBOUND`, requires approval |
| `WebSearchConnector` | 4 | `VendorConnector` (ConnectionType `API`); query in, title/snippet/url list out; schema-validated |
| `CloudModelConnector` | 4 | `VendorConnector` (ConnectionType `API`); prompt in, text out; size and rate limits |
| Relay | server | Section 6 |
| Settings | 1 | Two switches, an explanation of what is sent, a link to the sent-requests log |
| Sent-requests log | 1 | Every outbound request: when, where, exactly what was sent |

The 2.0c framework already enforces the key rule: a tool with an outbound side effect is refused
unless it requires approval, and `GenericAgent` refuses side-effect tools until the approval
flow exists.

## 6. The relay server

A small stateless web service (e.g. a serverless function) between the app and the providers.

- Holds the provider API keys; the app holds only a short-lived per-install token.
- Forwards the approved request and returns the reply; **stores and logs no content** (only counts
  for rate limiting and billing).
- Rate-limits per install, so a leaked token can't run up costs.
- Pinned certificate; the app talks to no other host for these features.
- No user accounts and no health data at rest, so it holds nothing worth breaching.

During development the connectors can call the providers directly with a developer key from
`local.properties` (debug builds only).

## 7. Build steps (Phase 3)

| Step | Work | Exit |
|---|---|---|
| **3.12** Outbound filter + purposes | `OutboundFilter`, `Purpose.WEB_SEARCH` / `CLOUD_AI`, consent switches | Filter test set passes; switches off = 0 bytes on the network |
| **3.13** Web search connector | `WebSearchConnector`, `web.search` tool, provider chosen, on-device summary with sources | A web question answered after approval; only the approved words sent (checked in the sent-requests log and with a network capture) |
| **3.14** Cloud AI connector | `CloudModelConnector`, `cloud.answer` tool, provider chosen | Same as 3.13, for a question Nano can't answer |
| **3.15** Relay server | Stateless relay, per-install tokens, rate limits, pinning | Keys not in the APK; relay stores no content (reviewed) |
| **3.16** GENERAL agent + screens | `general.json`, offer on UNKNOWN, settings, sent-requests log | Configuration only; injection test set for web text passes (shared with 4.12) |

Phase 3's exit adds: with both switches off nothing leaves the phone; with them on, every send was
approved and is in the sent-requests log exactly as sent.

## 8. Open questions

- Which search API and which cloud model (compare cost, retention, training terms, BAA, region).
- Whether the relay is run by you or by a hosting provider's serverless platform.
- Whether some non-health web searches may skip approval later.
- Whether cloud AI may ever see vault data (needs R.6 and per-send approval).
