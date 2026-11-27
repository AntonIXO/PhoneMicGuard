package io.github.dopoil.phonemicguard.hook

import android.os.Build
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thread-safe diagnostics & ring-buffer logger hosted inside system_server.
 */
object HookDiagnostics {
    private const val TAG = "PhoneMicGuard"
    private const val MAX_LOGS = 60

    @Volatile
    private var framework: XposedInterface? = null

    private val hookPoints = CopyOnWriteArrayList<String>()
    private val logBuffer = ArrayDeque<String>(MAX_LOGS)
    private val wiredBlockedCount = AtomicInteger(0)
    private val btBlockedCount = AtomicInteger(0)
    private val btScoPreventedCount = AtomicInteger(0)
    private val downgradedCount = AtomicInteger(0)
    private val btAllowedCount = AtomicInteger(0)

    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    fun attachFramework(xposed: XposedInterface) {
        framework = xposed
    }

    fun recordHookPoint(description: String) {
        if (!hookPoints.contains(description)) {
            hookPoints.add(description)
        }
        logInfo("Hook ready: $description", forceFrameworkLog = true)
    }

    fun incrementBlocked() {
        wiredBlockedCount.incrementAndGet()
    }

    fun incrementBtBlocked() {
        btBlockedCount.incrementAndGet()
    }

    fun incrementBtScoPrevented() {
        btScoPreventedCount.incrementAndGet()
    }

    fun incrementDowngraded() {
        downgradedCount.incrementAndGet()
    }

    fun incrementBtAllowed() {
        btAllowedCount.incrementAndGet()
    }

    fun logInfo(message: String, forceFrameworkLog: Boolean = false) {
        val line = "${timeFmt.get()?.format(Date())} $message"
        synchronized(logBuffer) {
            if (logBuffer.size >= MAX_LOGS) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(line)
        }
        if (forceFrameworkLog) {
            runCatching { framework?.log(Log.INFO, TAG, message) }
        }
    }

    fun logError(context: String, throwable: Throwable) {
        val msg = "ERR[$context]: ${throwable.javaClass.simpleName}: ${throwable.message}"
        logInfo(msg, forceFrameworkLog = false)
        runCatching { framework?.log(Log.ERROR, TAG, msg, throwable) }
    }

    fun toStatusBundle(trackedInputs: List<String>): Bundle {
        val logsCopy = synchronized(logBuffer) { ArrayList(logBuffer) }
        val fw = framework
        val fwSummary = if (fw != null) {
            runCatching {
                "${fw.frameworkName} ${fw.frameworkVersion} (API ${fw.apiVersion})"
            }.getOrDefault("libxposed")
        } else {
            "libxposed"
        }

        val btCodec = BluetoothAudioHook.queryLatestCodecSnapshot()

        return Bundle().apply {
            putBoolean("active", true)
            putInt("sdk_int", Build.VERSION.SDK_INT)
            putInt("api_version", runCatching { fw?.apiVersion ?: 0 }.getOrDefault(0))
            putString("framework_summary", fwSummary)
            putString(
                "device_info",
                "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})"
            )
            putInt("blocked_count", wiredBlockedCount.get())
            putInt("bt_blocked_count", btBlockedCount.get())
            putInt("bt_sco_prevented_count", btScoPreventedCount.get())
            putInt("downgraded_count", downgradedCount.get())
            putInt("bt_allowed_count", btAllowedCount.get())
            putBundle("bt_codec_bundle", btCodec.toBundle())
            putStringArrayList("hook_points", ArrayList(hookPoints))
            putStringArrayList("usb_output_cards", ArrayList(UsbAudioCardRegistry.snapshotCards()))
            putStringArrayList("tracked_inputs", ArrayList(trackedInputs))
            putStringArrayList("logs", logsCopy)
        }
    }
}
