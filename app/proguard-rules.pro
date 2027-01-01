# Keep JNI bindings used via reflection-free native method names.
-keepclasseswithmembernames class com.r7connect.app.raw.RawEngine {
    native <methods>;
}
