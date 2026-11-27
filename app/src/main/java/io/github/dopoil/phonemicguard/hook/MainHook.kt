package io.github.dopoil.phonemicguard.hook

import io.github.dopoil.phonemicguard.config.HookConfigStore
import io.github.dopoil.phonemicguard.config.ModuleConfig
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Modern libxposed API 101 / 102 entry point declared in META-INF/xposed/java_init.list.
 *
 * - System Server (`onSystemServerStarting`): installs isolated protective hooks on
 *   AudioSystem, UsbAlsaDevice, WiredAccessoryManager, AudioDeviceInventory, and
 *   SystemServerBridge for global routing coverage across Java, Native/AAudio/OpenSL ES,
 *   VoIP, and cellular calls.
 * - Optional App-side fallback (`onPackageReady`): activates Bluetooth-safe capture hooks
 *   when a user explicitly scopes a third-party app.
 */
class MainHook : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        HookDiagnostics.attachFramework(this)
        HookConfigStore.attachModule(this)
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        val cl = param.classLoader
        val fwInfo = runCatching { "$frameworkName $frameworkVersion (API $apiVersion)" }
            .getOrDefault("libxposed")
        HookDiagnostics.logInfo("Initializing system_server hooks on $fwInfo…", forceFrameworkLog = true)

        // Automatically hot-reconcile wired inputs whenever RemotePreferences changes
        HookConfigStore.setOnRemoteConfigChanged { updatedConfig ->
            runCatching { AudioSystemHook.reconcileHotToggle(updatedConfig) }
                .onFailure { HookDiagnostics.logError("remotePrefs hotToggle", it) }
        }

        // Each hook point is isolated so an OEM signature change never destabilizes system_server
        runCatching { AudioSystemHook.install(this, cl) }
            .onFailure { HookDiagnostics.logError("init AudioSystemHook", it) }

        runCatching { BluetoothAudioHook.install(this, cl) }
            .onFailure { HookDiagnostics.logError("init BluetoothAudioHook", it) }

        runCatching { UsbAlsaHook.install(this, cl) }
            .onFailure { HookDiagnostics.logError("init UsbAlsaHook", it) }

        runCatching { WiredAccessoryHook.install(this, cl) }
            .onFailure { HookDiagnostics.logError("init WiredAccessoryHook", it) }

        runCatching { SystemServerBridge.install(this, cl) }
            .onFailure { HookDiagnostics.logError("init SystemServerBridge", it) }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.packageName
        val cl = param.classLoader

        when {
            pkg == ModuleConfig.PACKAGE_NAME -> {
                hookSelfActivation(cl)
            }

            pkg == "android" || pkg == "com.android.systemui" || pkg == "com.android.phone" -> {
                return
            }

            else -> {
                runCatching {
                    AppFallbackHook.install(this, pkg, cl)
                }
            }
        }
    }

    private fun hookSelfActivation(classLoader: ClassLoader) {
        runCatching {
            val statusClass = ReflectUtil.findClassOrNull(
                "io.github.dopoil.phonemicguard.ui.ModuleStatus",
                classLoader
            ) ?: return
            val method = statusClass.getDeclaredMethod("isSelfModuleHooked")
            hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { true }
        }
    }
}
