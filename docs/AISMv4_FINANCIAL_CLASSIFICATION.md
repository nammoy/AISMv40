# AISMv4 Personalized Financial Transaction Learning and Classification

Status: design agreed 2026-12-10, building in steps C.1–C.7 before 2.1f. Replaces tracker task 2.3b
(spending categories, on hold) and absorbs the payee rules (2.1c3/2.1c4), "Not spending" choices and
the card payment check (2.1c6) built in Banking completion.

## Decisions (2026-12-10)

- **Nano suggests, the user confirms.** Rules the user made apply on their own. A transaction no rule
  covers gets a suggestion from Gemini Nano, shown in Review as *Suggested*. Reports count it but
  show the unconfirmed amount separately until the user confirms or corrects it. Confirming or
  correcting creates a rule, so the same payee is not asked again. (This keeps the 2026-12-08
  decision that the user decides, and lets Nano do the first pass.)
- **Built now, before 2.1f**, in small steps that each ship working.
- **A reusable Tier 3 learning framework**, not a banking-only feature. Banking is its first domain;
  Retail, Insurance and Healthcare can plug in later with their own labels and signals, so each
  user's assistant improves from their corrections without retraining Gemini Nano.

## Requirements → design

| # | Requirement | Where it lives |
|---|---|---|
| 1 | Import checking and credit card transactions | Exists: OFX/QFX/QBO and CSV/Excel import (2.1, 2.1b), duplicate check, undo (2.1c1, 2.1c5). The engine runs after each import. |
| 2 | Store transactions, merchants, rules, recurring patterns, feedback in the encrypted vault | Tier 2 vault v13: `txn_category`, `merchant`, `learned_rule`, `classification_feedback`, `recurring_pattern`; category columns on `banking_transaction`. SQLCipher, on the phone only. |
| 3 | Generic Financial Classification Agent in Tier 3 | `tier3_negotiator/learning/`: domain-neutral engine (rules → domain signals → Nano → unclassified) and feedback learner; `BankingClassificationDomain` is its first domain. |
| 4 | Gemini Nano Prompt API for what rules can't classify | Existing `LlmRuntime`/`NanoRuntime` (ML Kit GenAI Prompt API). Nano picks one label from a closed list per transaction (JSON, validated); it never does arithmetic, never sees account numbers. |
| 5 | Personal Expense, Business Expense, Income, Transfer, Other + user subcategories | `txn_category`: five fixed top-level kinds, user-defined subcategories under each. |
| 6 | Learn from corrections: account- or merchant-specific rules | `learned_rule` with scope *this account + payee*, *payee on any account*; most specific wins; each correction is logged in `classification_feedback`. |
| 7 | Monthly, quarterly, annual recurring, fixed or variable | Kotlin detector over each payee's dated amounts: cadence from intervals, fixed when amounts agree within $1 or 1%, else variable with its range; next expected date. |
| 8 | No double counting of checking ↔ card transfers | Both legs of a card payment or own-account transfer are *Transfer* (paired as in the card payment check); Transfer is never income or expense. |
| 9 | Compose screens | Review & correct, Categories, Recurring, Monthly report (C.5, C.6). |
| 10 | Arithmetic in SQL and Kotlin | Totals by SQL `SUM … GROUP BY`; recurring math in Kotlin; Nano only returns labels. |
| 11 | Offline and private | Rules, signals, recurring and reports need no network; Nano is on-device; nothing leaves the phone; when Nano isn't ready, transactions stay unclassified. |
| 12 | Incremental, nothing broken | `purpose` and `counts_as_spending` stay and are kept in step with the category, so the Banking agent and screens keep working; they are retired only once everything reads the category. |
| 13 | Unit tests | Each step: classification order, rule learning, recurring detection, duplicate prevention, feedback, migration. |

## Categories

Five fixed kinds (`CategoryKind`): `PERSONAL_EXPENSE`, `BUSINESS_EXPENSE`, `INCOME`, `TRANSFER`,
`OTHER`. One built-in category per kind; the user adds subcategories (e.g. *Personal Expense ›
Groceries*, *Business Expense › Software*). Spending = the two expense kinds; income = `INCOME`;
`TRANSFER` and `OTHER` count as neither.

Existing data maps on migration: purpose BUSINESS → Business Expense; `counts_as_spending = false`
→ Transfer; payee rules → `learned_rule` (payee scope, user-made).

## Classification order (first that answers wins)

1. **The user's own choice on that transaction** (source USER, confirmed).
2. **Learned rules**: account + payee, then payee on any account (source RULE, confirmed).
3. **Domain signals** (source SIGNAL, confirmed): card payment wording or a paired card payment,
   transfer wording or a paired own-account transfer → Transfer; interest/dividend → Income; the
   balance-before-import row → Other.
4. **Business account** (source RULE, confirmed): money spent from an account or card the user
   switched to *Business account* is a Business Expense. Payee-wide rules ("any account") don't apply
   on a business account, and *this payee* chosen there becomes a rule for that account only.
   Switching it on lifts earlier personal/business choices on that account; switching it off leaves
   its purchases open for Nano and review again (2026-12-11).
5. **Gemini Nano** (source MODEL, *not* confirmed): one label from the user's category list.
6. Otherwise **Unclassified** (no category).

A rule never overrides a choice the user made on a single transaction; a new rule re-classifies
earlier transactions it covers unless they carry a USER choice.

## Learning

A correction or confirmation in Review asks the scope: *only this transaction*, *this payee on
this account*, or *this payee on every account* (default: every account). The engine saves the rule,
logs `classification_feedback` (what was predicted, by which source, what the user chose), and
re-applies the rule. Rule hit counts and the feedback log let Review show how often Nano was right.

## Steps

- **C.1** Vault v13 tables and migration of existing choices; categories seeded.
- **C.2** Tier 3 learning engine + Banking domain (rules, signals, Nano), runs after import; feedback learner.
- **C.3** Recurring detection. *Built 2026-12-11.* `RecurringDetector` (Tier 3 learning) looks at each
  payee's dated amounts per account, money in and money out kept apart. Every gap must fit one
  cadence: monthly 26–35 days, quarterly 84–98, annual 350–380. Two payments must agree within 10%;
  with three or more, the largest may be up to twice the smallest. Fixed when every amount is within
  $1 or 1% of the median, otherwise variable with its min/max. The next expected date is the last date
  plus one cadence; a pattern stays active until that date plus 10/20/30 days of grace. The
  classification agent rebuilds `recurring_pattern` after each import, classify run, and undo of an import.
- **C.4** Transfer pairing across own accounts (checking ↔ card, checking ↔ savings).
- **C.5** Screens: Review & correct (with scope), Categories (subcategories).
- **C.6** Screens: Recurring, Monthly report (personal/business expense, income, transfers, unconfirmed).
- **C.7** Banking agent reads categories (spending by category, monthly report intent); retire
  `purpose`/`counts_as_spending` reads.
