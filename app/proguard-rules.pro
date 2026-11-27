# Modern libxposed API 101 / 102 rules
-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# Keep hook, config, and self-check reflection entry points
-keep class io.github.dopoil.phonemicguard.hook.** { *; }
-keep class io.github.dopoil.phonemicguard.config.** { *; }
-keep class io.github.dopoil.phonemicguard.ui.ModuleStatus {
    public static boolean isSelfModuleHooked();
}
