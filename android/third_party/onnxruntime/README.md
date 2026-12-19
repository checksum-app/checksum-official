# ONNX Runtime, built for Checksum

Checksum Reader (the receipt scanner) runs its two models on ONNX Runtime 1.32.0 (MIT,
Copyright (c) Microsoft Corporation), compiled from source rather than taken from Maven Central.
The stock Android package carries every operator ONNX defines and a telemetry client; this build
has only what the two models use, and no telemetry:

| | Stock `onnxruntime-android` 1.32.0 | This build |
|---|---|---|
| Operators | all | the ones in `required_operators_and_types.config` |
| Telemetry | compiled in (the app switched it off) | not compiled in (no endpoint in the binary) |
| Model format | `.onnx`, optimised on the phone | `.ort`, optimised once at build time |

## Rebuilding

1. **Models.** `plugins/receipts/tools/make_reader_models.py` writes `find.ort` and `read.ort`
   into the plugin's assets and prints the operators they need; save that list here as
   `required_operators_and_types.config`.
2. **Source.** `git clone --depth 1 --branch v1.32.0 https://github.com/microsoft/onnxruntime`
3. **Tools.** Android SDK with NDK 28.2.13676358 and platform android-34; JDK 21 (ONNX
   Runtime's Gradle 8.7 doesn't run on newer); Python 3.10+ with `pip install cmake ninja flatbuffers`.
4. **Native libraries**, once per ABI (`arm64-v8a` for phones, `x86_64` for the emulator):

   ```
   python tools/ci_build/build.py --android --parallel --cmake_generator=Ninja \
     --build_java --build_shared_lib --minimal_build --disable_ml_ops \
     --enable_reduced_operator_type_support --no_telemetry --skip_tests \
     --android_api=24 --config=Release --android_abi=<abi> \
     --android_sdk_path <sdk> --android_ndk_path <sdk>/ndk/28.2.13676358 \
     --build_dir <out>/<abi> --include_ops_by_config <this folder>/required_operators_and_types.config \
     --targets onnxruntime onnxruntime4j_jni
   ```

   `Release`, not `MinSizeRel`: the size-optimised build read bills about half as fast.

5. **Package.** `bash make_aar.sh <source> <out> <sdk>/platforms/android-34/android.jar <jdk21>`
   compiles the Java API and writes the AAR into `maven/`. (ONNX Runtime's own packaging script
   uses Android Gradle Plugin 7.4, which fails on current JDKs, and wants vcpkg.)

The app resolves it as `app.dac.thirdparty:onnxruntime-android:1.32.0-checksum` from `maven/`
(see `settings.gradle.kts`). If a model changes and needs an operator that isn't here, loading it
fails: rebuild from step 1.
