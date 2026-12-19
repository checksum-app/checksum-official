# Contributing to Checksum

Thanks for helping. A few things keep the project safe to change.

## Before you start

- For anything larger than a small fix, open an issue first so we can agree on the approach.
- Security problems go through [SECURITY.md](SECURITY.md), not public issues.

## Ground rules

- **The simulator is the spec.** `sim/ledger_sim.py` defines what the protocol does. A change to
  the protocol (a new entry type or rule) goes into the simulator first, with its tests, then into
  the Rust core.
- **Every rule has a test** that would fail if the rule were subtly wrong.
- **Money is integers** (paise or the currency's minor unit) end to end. No floating point.
- **Local only.** The app talks to no server of ours and needs no API keys. Features that would
  send user data anywhere are out of scope.
- **No real personal data in the repo.** Test receipts must use made-up names, phone numbers,
  tax IDs and account numbers. Don't commit photos of real bills.

## Where things are

[docs/how-it-works.md](docs/how-it-works.md) explains the ledger and sync, [docs/building.md](docs/building.md)
the setup and release process, and [docs/plugins.md](docs/plugins.md) the plugin contract.

A change usually starts at one end of this chain and follows it through:

| Layer | Start here |
|---|---|
| The protocol (spec) | `sim/ledger_sim.py`: entry types, who may write what, how balances fold. |
| The protocol (Rust) | `core/src/lib.rs` (entries, encoding, signing) and `core/src/replica.rs` (validation, storage order, balances). |
| What the app can ask for | `app/src/ledger.rs`: every call the Android app makes into Rust, through UniFFI. Storage is `store.rs`, a sync session is `sync.rs`, money parsing and formatting is `money.rs`. |
| The Android app | `android/app/src/main/java/app/dac/`: `DacApp.kt` runs ledger calls off the main thread; `sync/` moves entries between phones (Wi-Fi, Bluetooth, cloud file). |
| Screens | `ui/GroupsScreen.kt` (home and Settings; its pieces are in `Home.kt`), `GroupScreen.kt` (one group), `ExpenseScreen.kt`, `PaymentScreen.kt`, `ItemScreen.kt` (one entry and its history), `MemberScreen.kt` (one person's ledger), `SyncScreen.kt`, `Onboarding.kt`. |
| Shared look | `ui/Theme.kt` (colours), `Kit.kt` (buttons, rows, haptics, money text), `Flair.kt` (icons, dialogs, toasts, the saved screen), `Holo.kt` (the balance cards' foil). |
| Plugins | `android/plugin-api/` is the contract; each plugin is its own module under `android/plugins/` (`receipts`, `upi`, `cloud`, `splitwise`). |

Tests sit next to what they test: `core/tests/`, `app/tests/`, and each Android module's `src/test/`.

## Making a change

1. Fork the repository and create a branch.
2. Make your change, with tests.
3. Run the checks:
   ```sh
   cargo test
   cd android && ./gradlew testDebugUnitTest
   ```
4. Open a pull request describing what changed and why, and how you tested it. Screenshots help
   for UI changes.

## Code style

- Rust: `cargo fmt` and no new `cargo clippy` warnings.
- Kotlin: follow the surrounding code. Comments say why, not what.

By contributing you agree that your contribution is licensed under the project's licence
(GPL-3.0-or-later).
