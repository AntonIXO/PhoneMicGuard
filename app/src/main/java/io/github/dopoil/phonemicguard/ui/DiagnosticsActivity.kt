package io.github.dopoil.phonemicguard.ui

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.github.dopoil.phonemicguard.BuildConfig
import io.github.dopoil.phonemicguard.ForceMicApp
import io.github.dopoil.phonemicguard.R
import io.github.dopoil.phonemicguard.config.ModuleConfig
import io.github.dopoil.phonemicguard.config.UiPrefsStore
import io.github.dopoil.phonemicguard.databinding.ActivityDiagnosticsBinding
import io.github.dopoil.phonemicguard.hook.BluetoothCodecSnapshot

class DiagnosticsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDiagnosticsBinding
    private lateinit var audioManager: AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var systemServerActive = false
    private var latestReportText = ""

    private val statusReplyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != ModuleConfig.ACTION_STATUS_REPLY) return
            val bundle = intent.getBundleExtra(ModuleConfig.EXTRA_STATUS_BUNDLE) ?: return
            renderActiveReport(bundle)
        }
    }

    private val pingTimeoutRunnable = Runnable {
        if (!systemServerActive) {
            renderInactiveReport()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDiagnosticsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        UiEdgeToEdge.apply(this, binding.scrollView)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnPingSystem.setOnClickListener { pingSystemServer() }
        binding.btnCopyDiagnostics.setOnClickListener { copyReport() }

        registerStatusReceiver()
        pingSystemServer()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(pingTimeoutRunnable)
        runCatching { unregisterReceiver(statusReplyReceiver) }
    }

    private fun registerStatusReceiver() {
        val filter = IntentFilter(ModuleConfig.ACTION_STATUS_REPLY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReplyReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(statusReplyReceiver, filter)
        }
    }

    private fun pingSystemServer() {
        systemServerActive = false
        binding.tvDiagStatusTitle.text = "正在探测系统框架…"
        binding.tvDiagDeviceInfo.text = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        ModuleStatus.querySystemServerStatus(this)
        mainHandler.removeCallbacks(pingTimeoutRunnable)
        mainHandler.postDelayed(pingTimeoutRunnable, 1200L)
    }

    private fun renderActiveReport(bundle: Bundle) {
        mainHandler.removeCallbacks(pingTimeoutRunnable)
        systemServerActive = bundle.getBoolean("active", false)

        val wiredBlocked = bundle.getInt("blocked_count", 0)
        val btBlocked = bundle.getInt("bt_blocked_count", 0)
        val btScoPrevented = bundle.getInt("bt_sco_prevented_count", 0)
        val downgraded = bundle.getInt("downgraded_count", 0)
        val btAllowed = bundle.getInt("bt_allowed_count", 0)
        val hookPoints = bundle.getStringArrayList("hook_points").orEmpty()
        val usbCards = bundle.getStringArrayList("usb_output_cards").orEmpty()
        val trackedInputs = bundle.getStringArrayList("tracked_inputs").orEmpty()
        val logs = bundle.getStringArrayList("logs").orEmpty()
        val deviceInfo = bundle.getString("device_info").orEmpty()
        val fwSummary = bundle.getString("framework_summary").orEmpty()
            .ifBlank { ForceMicApp.frameworkLabel() ?: "libxposed API 101/102" }
        val remotePrefsStatus = if (UiPrefsStore.isRemotePrefsReady()) "已连接 (RemotePreferences)" else "广播热同步通道"
        val scopeList = runCatching { ForceMicApp.xposedService?.scope?.joinToString(", ") }.getOrNull()
        val btSnapshot = BluetoothCodecSnapshot.fromBundle(bundle.getBundle("bt_codec_bundle"))
        val btUi = BluetoothCodecResolver.resolve(this, btSnapshot)

        val bg = ContextCompat.getColor(this, R.color.status_ok_bg)
        val fg = ContextCompat.getColor(this, R.color.status_ok_fg)
        binding.cardDiagStatus.setCardBackgroundColor(bg)
        binding.tvDiagStatusTitle.setTextColor(fg)
        binding.tvDiagDeviceInfo.setTextColor(fg)
        binding.tvDiagStatusTitle.text = "系统框架已连接 · $fwSummary"
        binding.tvDiagDeviceInfo.text = deviceInfo

        binding.tvStatBlocked.text = wiredBlocked.toString()
        binding.tvStatBtBlocked.text = btBlocked.toString()
        binding.tvStatDowngraded.text = (downgraded + btScoPrevented).toString()

        val btCodecDesc = if (btUi.connected) {
            "${btUi.deviceName} [${btUi.linkModeLabel}] (${btUi.compactCodecLine.ifEmpty { btUi.codecLabel }})"
        } else {
            "未连接"
        }

        val mountInfo = buildString {
            appendLine("运行框架：$fwSummary")
            appendLine("配置同步：$remotePrefsStatus")
            if (!scopeList.isNullOrBlank()) {
                appendLine("已授权作用域：$scopeList")
            }
            appendLine("蓝牙统计：拦截=$btBlocked | 防降质(保A2DP)=$btScoPrevented | 放行=$btAllowed")
            appendLine("蓝牙规格：$btCodecDesc")
            appendLine()
            appendLine("已生效 Hook 节点 (${hookPoints.size})：")
            if (hookPoints.isEmpty()) {
                appendLine("  (无)")
            } else {
                hookPoints.forEach { appendLine("  • $it") }
            }
            appendLine()
            appendLine("活跃 USB 放音声卡：${if (usbCards.isEmpty()) "无" else usbCards.joinToString(", ")}")
            append("已追踪输入设备：${if (trackedInputs.isEmpty()) "无" else trackedInputs.joinToString("; ")}")
        }
        binding.tvHookPoints.text = mountInfo

        val logText = if (logs.isEmpty()) {
            "暂无拦截记录。请插入或连接耳机后再点击“重新探测”。"
        } else {
            logs.joinToString("\n")
        }
        binding.tvEventLogs.text = logText

        latestReportText = buildFullClipboardReport(
            status = "ACTIVE (system_server)",
            deviceInfo = deviceInfo,
            stats = "wiredBlocked=$wiredBlocked, btBlocked=$btBlocked, btScoPrevented=$btScoPrevented, downgraded=$downgraded, btAllowed=$btAllowed",
            mountInfo = mountInfo,
            logs = logText
        )
    }

    private fun renderInactiveReport() {
        val selfHooked = ModuleStatus.isSelfModuleHooked()
        val bg = ContextCompat.getColor(this, R.color.status_warn_bg)
        val fg = ContextCompat.getColor(this, R.color.status_warn_fg)
        binding.cardDiagStatus.setCardBackgroundColor(bg)
        binding.tvDiagStatusTitle.setTextColor(fg)
        binding.tvDiagDeviceInfo.setTextColor(fg)

        val deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT})"
        binding.tvDiagStatusTitle.text = if (selfHooked) {
            "系统框架未响应（仅本应用自检已激活）"
        } else {
            "未检测到系统框架 Hook"
        }
        binding.tvDiagDeviceInfo.text = deviceInfo

        binding.tvStatBlocked.text = "--"
        binding.tvStatBtBlocked.text = "--"
        binding.tvStatDowngraded.text = "--"

        val hintText = buildString {
            appendLine("未能收到 system_server 响应，请排查：")
            appendLine("  1. 完全 Root：在 LSPosed 仅勾选「系统框架 (system)」并重启手机。")
            appendLine("  2. 临时 Root：勾选「系统框架 (system)」后请执行「软重启」避免掉 Root。")
            append("  3. 免 Root / LSPatch：本页面仅统计系统框架日志，单应用降级模式不经由 system_server。")
        }
        binding.tvHookPoints.text = hintText
        binding.tvEventLogs.text = "(当前无系统框架日志)"

        latestReportText = buildFullClipboardReport(
            status = if (selfHooked) "SELF_ONLY" else "INACTIVE",
            deviceInfo = deviceInfo,
            stats = "N/A",
            mountInfo = hintText,
            logs = "(none)"
        )
    }

    private fun buildFullClipboardReport(
        status: String,
        deviceInfo: String,
        stats: String,
        mountInfo: String,
        logs: String
    ): String {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .joinToString("\n") { "  - ${AudioDeviceFormatter.describeDevice(it)}" }
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .joinToString("\n") { "  - ${AudioDeviceFormatter.describeDevice(it)}" }
        return buildString {
            appendLine("=== PhoneMicGuard v${BuildConfig.VERSION_NAME} 诊断报告 ===")
            appendLine("状态: $status")
            appendLine("设备: $deviceInfo")
            appendLine("统计: $stats")
            appendLine("--- 挂载与追踪 ---")
            appendLine(mountInfo)
            appendLine("--- 当前系统输入设备 ---")
            appendLine(inputs.ifEmpty { "  (无)" })
            appendLine("--- 当前系统输出设备 ---")
            appendLine(outputs.ifEmpty { "  (无)" })
            appendLine("--- 拦截事件日志 ---")
            appendLine(logs)
        }
    }

    private fun copyReport() {
        if (latestReportText.isBlank()) {
            Toast.makeText(this, "请等待探测完成后再复制", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PhoneMicGuard Diagnostics", latestReportText))
        Toast.makeText(this, "完整诊断报告已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }
}
