package io.github.dopoil.phonemicguard.hook

import io.github.dopoil.phonemicguard.config.HookConfigStore
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Modifier

/**
 * Upstream helper hook on com.android.server.usb.UsbAlsaDevice using modern libxposed API.
 * Proactively registers ALSA output cards so combo USB-C dongles/earphones are detected
 * even if Input arrives before Output.
 */
object UsbAlsaHook {

    fun install(module: XposedInterface, classLoader: ClassLoader) {
        val usbAlsaDeviceClass = ReflectUtil.findClassOrNull(
            "com.android.server.usb.UsbAlsaDevice",
            classLoader
        ) ?: return

        val targetMethods = setOf("start", "stop", "updateWiredDeviceConnectionState")
        for (method in usbAlsaDeviceClass.declaredMethods) {
            if (method.name !in targetMethods) continue
            if (Modifier.isAbstract(method.modifiers)) continue

            runCatching {
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        runCatching {
                            val instance = chain.thisObject ?: return@runCatching
                            val hasOutput = readHasOutput(instance)
                            val cardKey = readCardKey(instance) ?: return@runCatching

                            val isConnecting = when (method.name) {
                                "start" -> true
                                "stop" -> false
                                "updateWiredDeviceConnectionState" -> {
                                    (chain.args.firstOrNull() as? Boolean) ?: true
                                }
                                else -> return@runCatching
                            }

                            if (isConnecting && hasOutput) {
                                UsbAudioCardRegistry.registerOutputCard(cardKey, "usb_alsa")
                                if (HookConfigStore.current().verboseLog) {
                                    HookDiagnostics.logInfo(
                                        "UsbAlsaDevice.${method.name}: registered output $cardKey",
                                        forceFrameworkLog = true
                                    )
                                }
                            } else if (!isConnecting) {
                                UsbAudioCardRegistry.unregisterOutputCard(cardKey, "usb_alsa")
                                if (HookConfigStore.current().verboseLog) {
                                    HookDiagnostics.logInfo(
                                        "UsbAlsaDevice.${method.name}: removed $cardKey",
                                        forceFrameworkLog = true
                                    )
                                }
                            }
                        }.onFailure { t ->
                            HookDiagnostics.logError("UsbAlsaDevice.${method.name}", t)
                        }
                        chain.proceed()
                    }
                val sig = method.parameterTypes.joinToString(",") { it.simpleName }
                HookDiagnostics.recordHookPoint("UsbAlsaDevice.${method.name}($sig)")
            }.onFailure { t ->
                HookDiagnostics.logError("hook UsbAlsaDevice.${method.name}", t)
            }
        }
    }

    private fun readHasOutput(instance: Any): Boolean {
        (ReflectUtil.callNoArg(instance, "hasOutput") as? Boolean)?.let { return it }
        for (fieldName in listOf("mHasOutput", "mIsOutputHeadset")) {
            ReflectUtil.getBooleanField(instance, fieldName)?.let { return it }
        }
        return false
    }

    private fun readCardKey(instance: Any): String? {
        (ReflectUtil.callNoArg(instance, "getCardNum") as? Int)
            ?.takeIf { it >= 0 }
            ?.let { return "card=$it" }
        for (fieldName in listOf("mCardNum", "mCard")) {
            ReflectUtil.getIntField(instance, fieldName)
                ?.takeIf { it >= 0 }
                ?.let { return "card=$it" }
        }
        val addr = ReflectUtil.getFieldValue(instance, "mDeviceAddress") as? String
        return AudioDeviceConstants.extractAlsaCardKey(addr)
    }
}
