# Native methods are looked up by name from libhapticsengine.so
-keepclasseswithmembernames class io.hapticlabs.engine.** {
    native <methods>;
}
