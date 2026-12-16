# Keep JNI facade and all native methods bound by libremotehub_ffi.so
-keep class org.remotehub.android.core.NativeBridge { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# Keep Shizuku UserService, AIDL Binder stubs, and Shizuku SDK provider
-keep class org.remotehub.android.shizuku.** { *; }
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
