package io.github.dopoil.phonemicguard.hook

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import io.github.dopoil.phonemicguard.config.HookConfigStore
import io.github.dopoil.phonemicguard.config.ModuleConfig
import io.github.libxposed.api.XposedInterface

/**
 * Optional App-side fallback mode using modern libxposed API for single-app scopes
 * when system_server injection is unavailable. Strictly preserves Bluetooth microphones.
 */
object AppFallbackHook {

    private val internalAudioQueryGuard = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    fun install(module: XposedInterface, packageName: String, classLoader: ClassLoader) {
        val config = HookConfigStore.current()
        if (!config.appFallbackEnabled) return

        hookAudioRecord(module, classLoader)
        hookMediaRecorder(module, classLoader)
        hookAudioManagerDevices(module, classLoader)

        if (config.verboseLog) {
            runCatching {
                module.log(Log.INFO, "ForcePhoneMic", "[AppFallback] Installed in $packageName")
            }
        }
    }

    private fun hookAudioRecord(module: XposedInterface, classLoader: ClassLoader) {
        val clazz = ReflectUtil.findClassOrNull("android.media.AudioRecord", classLoader) ?: return

        for (method in clazz.declaredMethods) {
            if (method.name != "startRecording") continue
            runCatching {
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        runCatching {
                            val record = chain.thisObject as? AudioRecord ?: return@runCatching
                            val cfg = HookConfigStore.current()
                            if (!cfg.enabled || !cfg.appFallbackEnabled) return@runCatching

                            val existingPref = record.preferredDevice
                            if (existingPref != null &&
                                !cfg.blockBluetoothMic &&
                                AudioDeviceConstants.isBluetoothPublicType(existingPref.type)
                            ) {
                                return@runCatching
                            }

                            val am = getAudioManager() ?: return@runCatching
                            if (!shouldForceBuiltInMic(am, cfg)) return@runCatching

                            val builtInMic = findBuiltInMic(am) ?: return@runCatching
                            record.setPreferredDevice(builtInMic)
                        }
                        chain.proceed()
                    }
            }
        }

        runCatching {
            val method = clazz.getDeclaredMethod("setPreferredDevice", AudioDeviceInfo::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val replacement = runCatching {
                        val cfg = HookConfigStore.current()
                        if (!cfg.enabled || !cfg.appFallbackEnabled) return@runCatching null
                        val requested = chain.args.firstOrNull() as? AudioDeviceInfo ?: return@runCatching null
                        if (!cfg.blockBluetoothMic && AudioDeviceConstants.isBluetoothPublicType(requested.type)) {
                            return@runCatching null
                        }

                        val am = getAudioManager() ?: return@runCatching null
                        if (isBlockedInputDeviceInfo(requested, am, cfg) && (cfg.blockBluetoothMic || !isBluetoothMicActive(am))) {
                            findBuiltInMic(am)
                        } else {
                            null
                        }
                    }.getOrNull()

                    if (replacement != null) {
                        chain.proceed(arrayOf(replacement))
                    } else {
                        chain.proceed()
                    }
                }
        }
    }

    private fun hookMediaRecorder(module: XposedInterface, classLoader: ClassLoader) {
        val clazz = ReflectUtil.findClassOrNull("android.media.MediaRecorder", classLoader) ?: return

        for (methodName in listOf("prepare", "start")) {
            runCatching {
                val method = clazz.getDeclaredMethod(methodName)
                module.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        runCatching {
                            val recorder = chain.thisObject as? MediaRecorder ?: return@runCatching
                            val cfg = HookConfigStore.current()
                            if (!cfg.enabled || !cfg.appFallbackEnabled) return@runCatching

                            val existingPref = recorder.preferredDevice
                            if (existingPref != null &&
                                !cfg.blockBluetoothMic &&
                                AudioDeviceConstants.isBluetoothPublicType(existingPref.type)
                            ) {
                                return@runCatching
                            }

                            val am = getAudioManager() ?: return@runCatching
                            if (!shouldForceBuiltInMic(am, cfg)) return@runCatching

                            val builtInMic = findBuiltInMic(am) ?: return@runCatching
                            recorder.setPreferredDevice(builtInMic)
                        }
                        chain.proceed()
                    }
            }
        }

        runCatching {
            val method = clazz.getDeclaredMethod("setPreferredDevice", AudioDeviceInfo::class.java)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val replacement = runCatching {
                        val cfg = HookConfigStore.current()
                        if (!cfg.enabled || !cfg.appFallbackEnabled) return@runCatching null
                        val requested = chain.args.firstOrNull() as? AudioDeviceInfo ?: return@runCatching null
                        if (!cfg.blockBluetoothMic && AudioDeviceConstants.isBluetoothPublicType(requested.type)) {
                            return@runCatching null
                        }

                        val am = getAudioManager() ?: return@runCatching null
                        if (isBlockedInputDeviceInfo(requested, am, cfg) && (cfg.blockBluetoothMic || !isBluetoothMicActive(am))) {
                            findBuiltInMic(am)
                        } else {
                            null
                        }
                    }.getOrNull()

                    if (replacement != null) {
                        chain.proceed(arrayOf(replacement))
                    } else {
                        chain.proceed()
                    }
                }
        }
    }

    private fun hookAudioManagerDevices(module: XposedInterface, classLoader: ClassLoader) {
        val clazz = ReflectUtil.findClassOrNull("android.media.AudioManager", classLoader) ?: return

        runCatching {
            val method = clazz.getDeclaredMethod("getDevices", Int::class.javaPrimitiveType)
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    if (internalAudioQueryGuard.get() == true) return@intercept result

                    runCatching {
                        val cfg = HookConfigStore.current()
                        if (!cfg.enabled || !cfg.appFallbackEnabled || !cfg.appFallbackFilterDeviceList) {
                            return@runCatching result
                        }
                        val flags = chain.args.firstOrNull() as? Int ?: return@runCatching result
                        if ((flags and AudioManager.GET_DEVICES_INPUTS) == 0) return@runCatching result

                        val rawArray = result as? Array<*> ?: return@runCatching result
                        val devices = rawArray.filterIsInstance<AudioDeviceInfo>()
                        if (devices.isEmpty()) return@runCatching result
                        val am = (chain.thisObject as? AudioManager) ?: getAudioManager() ?: return@runCatching result

                        val filtered = devices.filterNot { dev ->
                            dev.isSource && isBlockedInputDeviceInfo(dev, am, cfg)
                        }
                        if (filtered.size != devices.size) filtered.toTypedArray() else result
                    }.getOrDefault(result)
                }
        }
    }

    private fun getAudioManager(): AudioManager? {
        val app = ReflectUtil.currentApplication() ?: return null
        return app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private fun getRawDevices(am: AudioManager, flags: Int): Array<AudioDeviceInfo> {
        internalAudioQueryGuard.set(true)
        return try {
            am.getDevices(flags)
        } finally {
            internalAudioQueryGuard.set(false)
        }
    }

    @Suppress("DEPRECATION")
    private fun isBluetoothMicActive(am: AudioManager): Boolean {
        if (runCatching { am.isBluetoothScoOn }.getOrDefault(false)) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDev = runCatching { am.communicationDevice }.getOrNull()
            if (commDev != null && AudioDeviceConstants.isBluetoothPublicType(commDev.type)) {
                return true
            }
        }
        return false
    }

    private fun shouldForceBuiltInMic(am: AudioManager, config: ModuleConfig): Boolean {
        if (!config.blockBluetoothMic && isBluetoothMicActive(am)) return false

        val outputs = getRawDevices(am, AudioManager.GET_DEVICES_OUTPUTS)
        val inputs = getRawDevices(am, AudioManager.GET_DEVICES_INPUTS)

        val hasWired35mm = config.block35mmMic && (
            outputs.any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
            } || inputs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            )

        val hasUsbOutput = outputs.any { AudioDeviceConstants.isUsbOutputPublicType(it.type) }
        val hasUsbHeadset = config.blockUsbHeadsetMic && (
            hasUsbOutput || inputs.any { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
            )

        val hasPureUsbMic = config.blockPureUsbMic && inputs.any {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }

        val hasBluetooth = config.blockBluetoothMic && (
            inputs.any { AudioDeviceConstants.isBluetoothPublicType(it.type) } ||
                outputs.any { AudioDeviceConstants.isBluetoothPublicType(it.type) }
            )

        return hasWired35mm || hasUsbHeadset || hasPureUsbMic || hasBluetooth
    }

    private fun isBlockedInputDeviceInfo(
        dev: AudioDeviceInfo,
        am: AudioManager,
        config: ModuleConfig
    ): Boolean {
        if (AudioDeviceConstants.isBluetoothPublicType(dev.type)) {
            return config.blockBluetoothMic
        }
        return when (dev.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> config.block35mmMic
            AudioDeviceInfo.TYPE_USB_HEADSET -> config.blockUsbHeadsetMic
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> {
                if (config.blockPureUsbMic) {
                    true
                } else if (config.blockUsbHeadsetMic) {
                    val outputs = getRawDevices(am, AudioManager.GET_DEVICES_OUTPUTS)
                    outputs.any { AudioDeviceConstants.isUsbOutputPublicType(it.type) }
                } else {
                    false
                }
            }
            else -> false
        }
    }

    private fun findBuiltInMic(am: AudioManager): AudioDeviceInfo? {
        val inputs = getRawDevices(am, AudioManager.GET_DEVICES_INPUTS)
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }
}
