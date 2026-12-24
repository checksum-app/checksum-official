# Building

Checksum is a Rust core with a Kotlin (Jetpack Compose) Android app on top. The Gradle build
compiles the Rust library for Android and generates its Kotlin bindings, so one Gradle command
builds everything.

## What you need

| Tool | Version |
|---|---|
| Rust | stable, with the targets `aarch64-linux-android` and `x86_64-linux-android` |
| [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk) | latest |
| JDK | 25 (Android Studio's bundled JetBrains Runtime works) |
| Android SDK | compile SDK 37.1, with NDK 28.2.13676358 |
| Python 3 | only for the simulator and the generators in `tools/` |

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked
sdkmanager "ndk;28.2.13676358"
```

On Windows, the GNU Rust toolchain (`stable-x86_64-pc-windows-gnu`) works without the MSVC Build
Tools; `cargo test` then needs a GCC for the bundled SQLite, such as MSYS2's `ucrt64` on `PATH`.

## Building the app

```sh
cd android
./gradlew assembleDebug
```

The APK is in `android/app/build/outputs/apk/debug/`. Or open `android/` in Android Studio and
press Run: the Rust library is rebuilt as part of the Gradle build whenever it changed.

Debug builds include `arm64-v8a` (phones) and `x86_64` (the emulator). Release builds are
`arm64-v8a` only; `./gradlew assembleRelease -PemulatorToo` adds `x86_64` to try one on the
emulator. Old 32-bit phones (`armeabi-v7a`) aren't built for.

## Running the tests

```sh
cargo test                              # Rust: the core, the app layer, multi-phone and fuzz tests
cd android && ./gradlew testDebugUnitTest   # Kotlin: the app and every plugin
```

Both must pass before a change is merged; CI runs them on every push and pull request.

Some tests take options through environment variables:

- `FUZZ_RUNS` and `FUZZ_SEED` make the Rust fuzz tests run longer or start elsewhere, for
  example `FUZZ_RUNS=640 FUZZ_SEED=7919 cargo test --release --test fuzz_core`.

## The simulator

The protocol is defined by `sim/ledger_sim.py`. It needs `cbor2` and `cryptography`:

```sh
python -m venv sim/.venv
sim/.venv/bin/pip install cbor2 cryptography     # sim/.venv/Scripts/pip on Windows
cd sim
python ledger_sim.py              # scenarios and random runs
python ledger_sim.py --vectors    # rewrites vectors.json
python traces.py                  # rewrites traces.json
python explore.py                 # the bounded model checker
./differential.sh                 # large random runs, replayed through the Rust core
```

**If you change the protocol**, change the simulator first, with tests, then regenerate both
`vectors.json` and `traces.json` and port the change to `core/` until `cargo test` passes.

## Generated files

| File | Made by | When |
|---|---|---|
| `sim/vectors.json`, `sim/traces.json` | the simulator (above) | after a protocol change |
| `android/app/src/main/res/raw/sfx_*.wav` | `python tools/sfx/synth.py` | after changing a sound |
| `android/third_party/rust-crates.txt` | `python tools/licences.py` | after changing Rust dependencies |

## Releases

Releases are built by GitHub Actions, never by hand, so every published APK is built from the
tagged source.

1. Set `versionName` (and raise `versionCode`) in `android/app/build.gradle.kts`.
2. Move the changes under `## Unreleased` in `CHANGELOG.md` into a section named for the
   version, such as `## 0.1.0`. That section becomes the release notes.
3. Tag and push:
   ```sh
   git tag v0.1.0
   git push origin v0.1.0
   ```
4. Once it's published, set `KNOWN` in `site/js/release.js` to the new version and publish the
   website. The site offers that version whenever GitHub can't tell it which one is newest.

The [release workflow](../.github/workflows/release.yml) checks the tag matches `versionName`,
runs the tests, builds the APK, signs it with the release key, refuses to publish if the signing
certificate isn't the expected one, and publishes `checksum-<version>.apk` with its SHA-256.

**The release key** is held in the repository's secrets:

| Secret | Value |
|---|---|
| `CHECKSUM_KEYSTORE_BASE64` | the release keystore (PKCS12), base64-encoded |
| `CHECKSUM_KEYSTORE_PASSWORD` | the keystore's password |
| `CHECKSUM_KEY_PASSWORD` | the key's password (the same as the keystore's for PKCS12) |

Locally, `./gradlew assembleRelease` signs with the key named in `android/keystore.properties`
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`), or with the same variables as the
workflow (`CHECKSUM_KEYSTORE`, `CHECKSUM_KEYSTORE_PASSWORD`, `CHECKSUM_KEY_ALIAS`,
`CHECKSUM_KEY_PASSWORD`). Without either, it falls back to the debug key. Never commit the
keystore or `keystore.properties`; both are in `.gitignore`.

If the release key is ever lost, phones can't install updates over the existing app, so keep a
backup of it somewhere safe and offline.
