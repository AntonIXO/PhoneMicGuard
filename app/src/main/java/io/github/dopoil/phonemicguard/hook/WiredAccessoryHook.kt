package io.github.dopoil.phonemicguard.hook

import io.github.dopoil.phonemicguard.config.HookConfigStore
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Modifier

/**
 * Semantic enhancement hooks for 3.5mm / Type-C analog wired headsets using modern libxposed API:
 * - Downgrades BIT_HEADSET -> BIT_HEADSET_NO_MIC inside WiredAccessoryManager so state machine,
 *   status icon, and ACTION_HEADSET_PLUG (microphone=0) stay consistent without affecting media keys.
 * - Also fixes ACTION_HEADSET_PLUG microphone=0 inside AudioDeviceInventory.sendDeviceConnectionIntent
 *   when downgrade is disabled (compatibility mode).
 */
object WiredAccessoryHook {

    fun install(module: XposedInterface, classLoader: ClassLoader) {
        installWiredAccessoryManager(module, classLoader)
        installInventoryIntentFix(module, classLoader)
    }

    private fun installWiredAccessoryManager(module: XposedInterface, classLoader: ClassLoader) {
        val wamClass = ReflectUtil.findClassOrNull(
            "com.android.server.WiredAccessoryManager",
            classLoader
        ) ?: return

        val targetNames = setOf("updateLocked", "updateStateLocked")
        for (method in wamClass.declaredMethods) {
            if (method.name !in targetNames) continue
            if (Modifier.isAbstract(method.modifiers)) continue

            val params = method.parameterTypes
            if (params.size < 2 || params[0] != String::class.java || params[1] != Int::class.javaPrimitiveType) {
                continue
            }

            runCatching {
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val modifiedArgs = runCatching {
                            val config = HookConfigStore.current()
                            if (!config.enabled || !config.block35mmMic || !config.downgrade35mmHeadsetToHeadphone) {
                                return@runCatching null
                            }
                            val args = chain.args.toTypedArray()
                            val state = args[1] as? Int ?: return@runCatching null
                            if ((state and AudioDeviceConstants.BIT_HEADSET) != 0) {
                                args[1] = (state and AudioDeviceConstants.BIT_HEADSET.inv()) or
                                    AudioDeviceConstants.BIT_HEADSET_NO_MIC
                                HookDiagnostics.incrementDowngraded()
                                HookDiagnostics.logInfo(
                                    "WiredAccessory.${method.name}: BIT_HEADSET -> BIT_HEADSET_NO_MIC (name=${args[0]})",
                                    forceFrameworkLog = true
                                )
                                args
                            } else {
                                null
                            }
                        }.onFailure { t ->
                            HookDiagnostics.logError("WiredAccessoryManager.${method.name}", t)
                        }.getOrNull()

                        if (modifiedArgs != null) {
                            chain.proceed(modifiedArgs)
                        } else {
                            chain.proceed()
                        }
                    }
                val sig = params.joinToString(",") { it.simpleName }
                HookDiagnostics.recordHookPoint("WiredAccessoryManager.${method.name}($sig)")
            }.onFailure { t ->
                HookDiagnostics.logError("hook WiredAccessoryManager.${method.name}", t)
            }
        }
    }

    private fun installInventoryIntentFix(module: XposedInterface, classLoader: ClassLoader) {
        val inventoryClass = ReflectUtil.findClassOrNull(
            "com.android.server.audio.AudioDeviceInventory",
            classLoader
        ) ?: return

        for (method in inventoryClass.declaredMethods) {
            if (method.name != "sendDeviceConnectionIntent") continue
            if (Modifier.isAbstract(method.modifiers)) continue
            val params = method.parameterTypes
            if (params.size < 2 || params[0] != Int::class.javaPrimitiveType || params[1] != Int::class.javaPrimitiveType) {
                continue
            }

            runCatching {
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val modifiedArgs = runCatching {
                            val config = HookConfigStore.current()
                            if (!config.enabled || !config.block35mmMic) return@runCatching null
                            val args = chain.args.toTypedArray()
                            val device = args[0] as? Int ?: return@runCatching null
                            val state = args[1] as? Int ?: return@runCatching null
                            if (device == AudioDeviceConstants.DEVICE_OUT_WIRED_HEADSET &&
                                state == AudioDeviceConstants.DEVICE_STATE_AVAILABLE
                            ) {
                                args[0] = AudioDeviceConstants.DEVICE_OUT_WIRED_HEADPHONE
                                if (config.verboseLog) {
                                    HookDiagnostics.logInfo(
                                        "AudioDeviceInventory.sendDeviceConnectionIntent: microphone=0 fix applied",
                                        forceFrameworkLog = true
                                    )
                                }
                                args
                            } else {
                                null
                            }
                        }.onFailure { t ->
                            HookDiagnostics.logError("AudioDeviceInventory.sendDeviceConnectionIntent", t)
                        }.getOrNull()

                        if (modifiedArgs != null) {
                            chain.proceed(modifiedArgs)
                        } else {
                            chain.proceed()
                        }
                    }
                val sig = params.joinToString(",") { it.simpleName }
                HookDiagnostics.recordHookPoint("AudioDeviceInventory.sendDeviceConnectionIntent($sig)")
            }.onFailure { t ->
                HookDiagnostics.logError("hook AudioDeviceInventory.sendDeviceConnectionIntent", t)
            }
        }
    }
}
