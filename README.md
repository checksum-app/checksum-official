# Checksum

Shared money, no servers. Checksum is an Android app for splitting expenses with friends,
flatmates and trips, in which every phone keeps the group's full ledger and phones sync
directly with each other. There are no accounts, no company server and no tracking.

<p align="center">
  <a href="../../releases/latest/download/checksum-promo.mp4"><img src="docs/promo.jpg" width="720" alt="Checksum: a 90-second tour"></a>
  <br>
  <a href="../../releases/latest/download/checksum-promo.mp4">Watch the 90-second tour</a> (MP4)
</p>

- **Groups and expenses**: split equally, by shares, by exact amounts, or item by item with tax.
- **Settle up**: a short list of payments that clears everyone's balance.
- **Sync phone to phone** over the same Wi-Fi or a hotspot, encrypted end to end.
- **Receipt scanner** that reads bills on the phone itself: nothing is uploaded to be read.
- **Plugins** you can switch on and off: the receipt scanner, settling up through your own UPI
  app, syncing over the internet through a file in your own cloud storage, and bringing a group
  over from Splitwise.
- **Tamper-resistant ledger**: every entry is signed, and the app flags or sets aside anything it
  can't reconcile instead of losing money or guessing.

## Download

Get the latest APK from the [Releases](../../releases) page, check its SHA-256 against the one
listed there, and install it (Android 8.0 or newer). Checksum has no server of its own and collects
nothing; updates come from the same page.

Every release is signed with the same key. To check an APK is genuine, run
`apksigner verify --print-certs checksum-<version>.apk` and compare the certificate's SHA-256 digest:

```
663fb31a81a6cb9459cfe488325ac6ce32676e052f2893f07353c6b4e6e12424
```

## How it works

Each group is a signed, append-only log of entries (expenses, payments, corrections, members).
Phones exchange the entries the other is missing when they meet, and every phone computes the
same balances from the same entries, whatever order they arrived in. The protocol is specified
by a Python reference simulator (`sim/ledger_sim.py`), checked exhaustively by a bounded model
checker, and the Rust core is tested byte for byte against it.

| Folder | What's in it |
|---|---|
| `core/` | `ledger-core`: the protocol in Rust (entries, validation, balances). Pure, no I/O. |
| `app/` | `dac-app`: storage (SQLite), sync sessions, money helpers; bindings for Android (UniFFI). |
| `bindgen/` | The UniFFI binding generator. |
| `android/` | The Android app (Kotlin, Jetpack Compose) and its plugins. |
| `sim/` | The reference simulator, test vectors and traces: the spec. |
| `tools/` | Small generators: the app's sounds, and the licence list of the Rust crates the app ships (`licences.py`). |
| `docs/` | Pictures for this README. |

## Building

You need Rust (stable) with the Android targets `aarch64-linux-android` and
`x86_64-linux-android`, [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk), and the Android SDK
with NDK 28.2.13676358.

```sh
cargo test                      # the Rust core and app layer
cd android
./gradlew testDebugUnitTest     # Kotlin unit tests (parser, layout, plugins)
./gradlew assembleDebug         # builds the Rust library and the app
```

Or open `android/` in Android Studio and press Run: the Rust library is rebuilt as part of the
Gradle build. [CONTRIBUTING.md](CONTRIBUTING.md) has a map of where things are; the design and the
codebase's conventions are in `CLAUDE.md`.

### Releases

Pushing a tag such as `v0.1.0` (matching `versionName`) runs
[`.github/workflows/release.yml`](.github/workflows/release.yml): it runs the tests, builds the APK,
signs it with the release key held in the repository's secrets, refuses to publish if the
certificate isn't the one above, and publishes the APK with its SHA-256 and that version's
section of [CHANGELOG.md](CHANGELOG.md). Locally, `./gradlew assembleRelease` signs with the key
named in `android/keystore.properties` (never committed), or with the debug key when there is none.

## Contributing

Bug reports, ideas and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). Please
report security problems privately, as described in [SECURITY.md](SECURITY.md).

## Licence

Checksum is free software under the [GNU General Public License v3.0](LICENSE) or later. It
includes third-party fonts, images, models and libraries under their own licences: see
[android/THIRD_PARTY_NOTICES.md](android/THIRD_PARTY_NOTICES.md). The app shows them under Settings,
Licences and credits (the receipt scanner's own, in its plugin).
