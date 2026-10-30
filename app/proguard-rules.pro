# Bouncy Castle lightweight API is used reflectively nowhere, but keep provider
# metadata quiet and avoid warnings from the multi-release jar.
-dontwarn org.bouncycastle.**
-keep class org.bouncycastle.jcajce.provider.** { *; }

# kotlinx.serialization: keep serializers for CBOR wire types.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class app.farhop.protocol.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class app.farhop.**$$serializer { *; }
-keepclassmembers class app.farhop.** {
    *** Companion;
}

# Strip debug logging from release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# SQLCipher loads its native library by name and uses JNI callbacks.
-keep class net.zetetic.database.** { *; }
-keep class net.sqlcipher.** { *; }

# No-op stand-in for Google's Firelog transport (src/main/java/com/google/android/datatransport),
# which ML Kit's logger calls by name at start-up. Kept whole, under its own names, so those calls
# always resolve and the APK can be checked for the stub.
-keep class com.google.android.datatransport.** { *; }

# MediaPipe LLM Inference (downloaded on-device model): JNI and protobuf-lite reflection.
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**
