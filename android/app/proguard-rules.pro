# Release shrinking (R8). Only what's reached from native code or by name needs keeping.

# JNA, and the Rust core's generated bindings, which JNA reaches by reflection
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.** { *; }
-dontwarn java.awt.**

# ONNX Runtime (Checksum Reader): its native code looks these up by name
-keep class ai.onnxruntime.** { *; }
