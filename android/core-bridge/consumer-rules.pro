# Keep JNA & Mozilla UniFFI generated bindings for reflection/native dispatch (ADR-003)
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class id.ryzaru.effect.bridge.uniffi.** { *; }
