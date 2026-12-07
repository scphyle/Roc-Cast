# libroc_jni looks up roc-java classes, fields and methods by name from native code
# (FindClass / GetFieldID / GetMethodID), so R8 must not rename or remove any of them.
-keep class org.rocstreaming.roctoolkit.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# roc-java is compiled with Lombok, which leaves @lombok.Generated references behind;
# Lombok is compile-only and never shipped.
-dontwarn lombok.**

# Drop verbose and debug logging from release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
