# Checksum

Checksum is a free, open source Android app for splitting expenses with friends, flatmates and
trips. It's an alternative to Splitwise that needs no account and works offline: every phone keeps
the group's full ledger, and the phones sync directly with each other. There's no company server,
no ads and no tracking.

[Website](https://checksum-app.github.io) ·
[Download](https://github.com/checksum-app/checksum-official/releases/latest) ·
[Coming from Splitwise](https://checksum-app.github.io/splitwise-alternative.html) ·
[Splitting without internet](https://checksum-app.github.io/split-expenses-offline.html) ·
[Questions](https://checksum-app.github.io/questions.html)

<p align="center">
  <a href="https://checksum-app.github.io/video.html"><img src="docs/promo.jpg" width="720" alt="Checksum: a 90-second tour"></a>
  <br>
  <a href="https://checksum-app.github.io/video.html">Watch the 90-second tour</a>
</p>

## Features

### Groups and people
- **Groups for anything**: trips, flats, couples, events. Pin the ones you use most, archive the
  finished ones, and delete a group from your phone when you're done with it.
- **Solo groups** for keeping track of money with people who don't use the app at all.
- **People without the app**: add them by name and the group's creator keeps their share for
  them. When they get the app later, they join as themselves and pick up their own history, or
  the creator hands them over to someone who did.
- **Joining** by scanning a QR code in person, or with a code or file sent over any messenger.
- **Removing people**: their past debts stay and can still be settled.
- **Every member's ledger**: tap any name to see whom they owe, who owes them, and the
  expenses behind every figure.

### Expenses
- **Four ways to split**: equally, by shares, by exact amounts, or **item by item**, each item
  with its own people.
- **Tax and charges** as a rate or an amount, worked out on top of the item prices and shared in
  proportion, exact to the paisa.
- **Several people paid**: enter what each one put in.
- **Built-in calculator** on the price pad (+ − × ÷), so "1,240 + 380" is one step.
- **Dates**: an expense added later can say which day it happened. The time it was really added
  is always shown beside it.
- **Notes** on any expense or payment, and **bill photos** kept with the expense and shared with
  the group (sharing can be turned off).
- **Category icons**, worked out from what the expense is called.

### Settling up
- **Your balance at a glance** on home, across every group, with a breakdown by person.
- **Who owes whom**, person to person, or **simplified** to the fewest payments that settle the
  whole group (optional, per group).
- **Record a payment** in a couple of taps, with the amount filled in.
- **Pay in your own UPI app** with the UPI plugin: copy the UPI ID and open the app in one tap, or
  save a QR code with the amount in it. Being paid? Show the QR code on your screen.
- **Statements**: share a PDF of anyone's ledger in a group.

### Keeping it honest
- **Every entry is signed** by the phone that made it. Nobody can change or forge someone
  else's entries, and every phone checks the rules (who may change what) for itself.
- **Nothing is lost**: edits and deletions are new entries, and every version of an expense
  stays in its history.
- **Conflicts are shown, not guessed**: if two people change the same expense differently while
  apart, it is set aside from the balances until someone picks the right version.
- **Possible duplicate payments** are flagged, never silently dropped.
- **Disputes stick**: once someone deletes a charge against them, nobody else can quietly charge
  them for it again.
- **The app only offers what the rules allow**: Edit, Delete and Save appear only where the
  ledger will take the change.

### Syncing
- **Phone to phone on the same Wi-Fi or a hotspot**, found automatically and encrypted end to end.
- **Bluetooth**, when there's no network at all. No pairing needed.
- **Far away**: send an updates file or code over WhatsApp, email or anything else, or show it as
  an animated QR code for the other phone to scan.
- **Over the internet** with the cloud plugin: one encrypted file in your own Google Drive,
  OneDrive or Dropbox keeps the group in sync. Your cloud provider can't read it.
- **Know who's up to date**: each member shows whether their phone and yours agree, and when you
  last synced.

### Receipt scanner (plugin)
- **Photograph a bill** and its items, quantities, tax and total fill in.
- **Read on your phone**: nothing is uploaded to be read, and it works offline.
- **Checks the bill's own arithmetic** and tells you when the items don't add up to the total.
- Copes with long bills, two bills in one photo, and bills that use a comma for the decimal point.

### More
- **Notes board** for each group: pinned messages that sync like expenses do.
- **Stats**: spending over time, a spending map, how money flows between people, and who paid
  against their share.
- **Activity** as a timeline or as a chat, with search and filters by type, who paid, who
  received and amount.
- **Bring a group over from Splitwise** (plugin), from the spreadsheet it exports: every expense
  and payment on the day it happened, with the balances checked against Splitwise's own first.
- **Currencies**: each group has its own; home totals the groups in your default currency.
- **Make it yours**: theme colour, accent, paper, light or dark, a metal or foil balance card that
  catches the light as you tilt the phone, engraving, font, and list and chat sizes. Text stays
  readable whatever you pick.
- **Haptics and sounds** for saves, payments and syncs (both can be turned off).
- **Phones and tablets**, either way up. Works offline, always.
- **Plugins you choose**: the extras above live in a plugin store in Settings and stay off until
  you turn them on.

## Download

Get the latest APK from the [Releases](../../releases) page and install it (Android 8.0 or newer).
Checksum has no server of its own and collects nothing; updates come from the same page.

Every release is signed with the same key. To check an APK is genuine, compare its SHA-256 with
the one on the release page, or run `apksigner verify --print-certs checksum-<version>.apk` and
compare the certificate's SHA-256 digest with this one:

```
663fb31a81a6cb9459cfe488325ac6ce32676e052f2893f07353c6b4e6e12424
```

## Documentation

| Document | What it covers |
|---|---|
| [User guide](docs/user-guide.md) | Using the app: groups, expenses, settling up, syncing, plugins. |
| [How it works](docs/how-it-works.md) | The signed ledger, its rules, and how phones sync. |
| [Privacy](docs/privacy.md) | What stays on your phone, what travels, and the permissions the app asks for. |
| [Building](docs/building.md) | Building from source, running the tests, making a release. |
| [Plugins](docs/plugins.md) | How plugins work and how to write one. |
| [Contributing](CONTRIBUTING.md) | Ground rules and a map of the code. |
| [Security](SECURITY.md) | Reporting a vulnerability privately. |
| [Changelog](CHANGELOG.md) | What changed in each release. |

## How it works, in short

Each group is a signed, append-only log of entries: expenses, payments, corrections, members.
Phones exchange the entries the other is missing when they meet, and every phone computes the
same balances from the same entries, whatever order they arrived in. Money is kept in whole
paise (or the currency's smallest unit), never as floating point. The protocol is specified by a
Python reference simulator ([`sim/ledger_sim.py`](sim/ledger_sim.py)), checked exhaustively by a
bounded model checker, and the Rust core is tested byte for byte against it. More in
[How it works](docs/how-it-works.md).

| Folder | What's in it |
|---|---|
| `core/` | `ledger-core`: the protocol in Rust (entries, validation, balances). Pure, no I/O. |
| `app/` | `dac-app`: storage (SQLite), sync sessions, money helpers; bindings for Android (UniFFI). |
| `bindgen/` | The UniFFI binding generator. |
| `android/` | The Android app (Kotlin, Jetpack Compose) and its plugins. |
| `sim/` | The reference simulator, test vectors and traces: the spec. |
| `tools/` | Small generators: the app's sounds, and the licence list of the Rust crates the app ships. |
| `docs/` | The documentation above. |
| `site/` | The website, [checksum-app.github.io](https://checksum-app.github.io). It's published from the [checksum-app.github.io](https://github.com/checksum-app/checksum-app.github.io) repository, so copy changes there. The video, `assets/checksum.mp4`, is only in that repository. |

## Building

```sh
cargo test                      # the Rust core and app layer
cd android
./gradlew testDebugUnitTest     # Kotlin unit tests
./gradlew assembleDebug         # builds the Rust library and the app
```

You need Rust with the Android targets, `cargo-ndk`, a JDK and the Android SDK with NDK
28.2.13676358. [Building](docs/building.md) has the full setup and the release process.

## Contributing

Bug reports, ideas and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). Please
report security problems privately, as described in [SECURITY.md](SECURITY.md).

## Licence

Checksum is free software under the [GNU General Public License v3.0](LICENSE) or later. It
includes third-party fonts, images, models and libraries under their own licences: see
[android/THIRD_PARTY_NOTICES.md](android/THIRD_PARTY_NOTICES.md). The app shows them under
Settings, Licences and credits (the receipt scanner's own, in its plugin).
