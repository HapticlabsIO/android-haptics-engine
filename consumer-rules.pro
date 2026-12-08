# Classes of SDK 37 that the engine only uses where the OS has them, which apps compiling against
# older SDKs don't have
-dontwarn android.os.VibrationEffect$Builder
-dontwarn android.os.VibrationEffect$Preset

# Native methods are looked up by name from libhapticsengine.so
-keepclasseswithmembernames class io.hapticlabs.engine.** {
    native <methods>;
}
