package io.github.dopoil.phonemicguard.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.github.dopoil.phonemicguard.R
import io.github.dopoil.phonemicguard.config.ModuleConfig
import io.github.dopoil.phonemicguard.config.UiPrefsStore
import io.github.dopoil.phonemicguard.databinding.ActivityAudioMonitorBinding
import io.github.dopoil.phonemicguard.databinding.ItemAudioDeviceBinding
import io.github.dopoil.phonemicguard.hook.AudioDeviceConstants
import io.github.dopoil.phonemicguard.hook.BluetoothCodecSnapshot
import java.util.Locale

class AudioMonitorActivity : AppCompatActivity(), MicTester.Listener {

    private lateinit var binding: ActivityAudioMonitorBinding
    private lateinit var audioManager: AudioManager
    private val micTester = MicTester()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingMicAction: (() -> Unit)? = null
    private var latestBtSnapshot: BluetoothCodecSnapshot? = null
    private var config = ModuleConfig()

    private val requestMicPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingMicAction?.invoke()
        } else {
            Toast.makeText(this, "需要麦克风权限才能运行收音实测（不影响核心功能）", Toast.LENGTH_LONG).show()
        }
        pendingMicAction = null
    }

    private val statusReplyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != ModuleConfig.ACTION_STATUS_REPLY) return
            val bundle = intent.getBundleExtra(ModuleConfig.EXTRA_STATUS_BUNDLE) ?: return
            latestBtSnapshot = BluetoothCodecSnapshot.fromBundle(bundle.getBundle("bt_codec_bundle"))
            renderBluetoothCodecCard()
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            refreshDevices()
            mainHandler.postDelayed({ ModuleStatus.querySystemServerStatus(this@AudioMonitorActivity) }, 350L)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            refreshDevices()
            mainHandler.postDelayed({ ModuleStatus.querySystemServerStatus(this@AudioMonitorActivity) }, 250L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAudioMonitorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        UiEdgeToEdge.apply(this, binding.scrollView)

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        config = UiPrefsStore.load(this)

        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.btnToggleMicTest.setOnClickListener {
            if (micTester.isMonitoring) {
                micTester.stopMonitor()
            } else {
                ensureMicPermissionThen { micTester.startMonitor(this) }
            }
        }

        binding.btnRecordPlayback.setOnClickListener {
            ensureMicPermissionThen { micTester.recordAndPlayback3s(this) }
        }

        binding.btnRefreshDevices.setOnClickListener {
            config = UiPrefsStore.load(this)
            refreshDevices()
            ModuleStatus.querySystemServerStatus(this)
            Toast.makeText(this, "设备与蓝牙规格已刷新", Toast.LENGTH_SHORT).show()
        }

        registerStatusReceiver()
        refreshDevices()
        ModuleStatus.querySystemServerStatus(this)
    }

    override fun onStart() {
        super.onStart()
        config = UiPrefsStore.load(this)
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        refreshDevices()
        ModuleStatus.querySystemServerStatus(this)
    }

    override fun onStop() {
        super.onStop()
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        micTester.stopMonitor()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(statusReplyReceiver) }
        micTester.stopMonitor()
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

    private fun ensureMicPermissionThen(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingMicAction = action
            requestMicPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun refreshDevices() {
        renderBluetoothCodecCard()
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        populateDeviceList(binding.containerInputDevices, inputs, isInput = true)
        populateDeviceList(binding.containerOutputDevices, outputs, isInput = false)
    }

    private fun renderBluetoothCodecCard() {
        val status = BluetoothCodecResolver.resolve(this, latestBtSnapshot)
        if (!status.connected) {
            binding.tvBtCodecDeviceName.text = "蓝牙音频规格（未连接）"
            binding.tvBtCodecSub.text = "连接蓝牙耳机后可实时查看编码、采样率与位深"
            binding.tvBtLinkModePill.text = "未连接"
            binding.tvBtLinkModePill.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.md_surface_subtle)
            )
            binding.tvBtLinkModePill.setTextColor(ContextCompat.getColor(this, R.color.md_text_secondary))
            binding.tvBtMetricCodec.text = "--"
            binding.tvBtMetricBitrate.text = "编码格式"
            binding.tvBtMetricRate.text = "--"
            binding.tvBtMetricBits.text = "--"
            binding.tvBtMetricChannel.text = "位深"
            return
        }

        binding.tvBtCodecDeviceName.text = status.deviceName
        binding.tvBtCodecSub.text = if (config.enabled && config.blockBluetoothMic) {
            if (config.blockBluetoothScoKeepA2dp) {
                "蓝牙麦已屏蔽 · 游戏防降音质模式运行中"
            } else {
                "蓝牙麦已屏蔽 · 手机内置麦负责收音"
            }
        } else {
            "蓝牙麦未屏蔽（默认保留蓝牙麦克风）"
        }

        binding.tvBtLinkModePill.text = status.linkModeLabel
        val (pillBg, pillFg) = if (status.isScoActive) {
            R.color.status_warn_bg to R.color.status_warn_fg
        } else {
            R.color.status_bt_bg to R.color.status_bt_fg
        }
        binding.tvBtLinkModePill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, pillBg))
        binding.tvBtLinkModePill.setTextColor(ContextCompat.getColor(this, pillFg))

        binding.tvBtMetricCodec.text = status.codecLabel
        binding.tvBtMetricBitrate.text = if (status.bitrateLabel.isNotEmpty()) {
            "编码 · ${status.bitrateLabel}"
        } else {
            "编码格式"
        }
        binding.tvBtMetricRate.text = status.sampleRateLabel
        binding.tvBtMetricBits.text = status.bitDepthLabel
        binding.tvBtMetricChannel.text = if (status.channelLabel.isNotEmpty()) {
            "位深 · ${status.channelLabel}"
        } else {
            "位深"
        }
    }

    private fun populateDeviceList(
        container: LinearLayout,
        devices: Array<AudioDeviceInfo>,
        isInput: Boolean
    ) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)

        if (devices.isEmpty()) {
            val row = ItemAudioDeviceBinding.inflate(inflater, container, false)
            row.tvDeviceName.text = if (isInput) "未检测到输入设备" else "未检测到输出设备"
            row.tvDeviceMeta.visibility = View.GONE
            row.tvDeviceTag.visibility = View.GONE
            container.addView(row.root)
            return
        }

        devices.forEachIndexed { index, dev ->
            val row = ItemAudioDeviceBinding.inflate(inflater, container, false)
            val info = classifyDeviceUi(dev, isInput)

            row.ivDeviceIcon.setImageResource(info.iconRes)
            row.deviceIconBg.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, info.bgRes))
            row.ivDeviceIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, info.fgRes))

            row.tvDeviceName.text = info.friendlyName
            if (info.meta.isNotEmpty()) {
                row.tvDeviceMeta.text = info.meta
                row.tvDeviceMeta.visibility = View.VISIBLE
            } else {
                row.tvDeviceMeta.visibility = View.GONE
            }

            row.tvDeviceTag.text = info.tagText
            row.tvDeviceTag.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, info.bgRes))
            row.tvDeviceTag.setTextColor(ContextCompat.getColor(this, info.fgRes))

            container.addView(row.root)

            if (index < devices.lastIndex) {
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    ).apply {
                        marginStart = (64 * resources.displayMetrics.density).toInt()
                        marginEnd = (16 * resources.displayMetrics.density).toInt()
                    }
                    setBackgroundColor(ContextCompat.getColor(context, R.color.md_outline_subtle))
                }
                container.addView(divider)
            }
        }
    }

    private data class DeviceUiSpec(
        val friendlyName: String,
        val meta: String,
        val tagText: String,
        val iconRes: Int,
        val bgRes: Int,
        val fgRes: Int
    )

    private fun classifyDeviceUi(dev: AudioDeviceInfo, isInput: Boolean): DeviceUiSpec {
        val product = dev.productName?.toString()?.trim().orEmpty()
        val addr = dev.address?.trim().orEmpty()
        val meta = buildList {
            if (product.isNotEmpty() && !product.equals(Build.MODEL, ignoreCase = true)) {
                add(product)
            }
            if (addr.isNotEmpty()) add(addr)
        }.joinToString(" · ")

        return when {
            dev.type == AudioDeviceInfo.TYPE_BUILTIN_MIC -> DeviceUiSpec(
                friendlyName = "手机内置麦克风",
                meta = meta.ifEmpty { "主麦克风 / 副麦克风" },
                tagText = "内置麦",
                iconRes = R.drawable.ic_mic,
                bgRes = R.color.status_ok_bg,
                fgRes = R.color.status_ok_fg
            )

            AudioDeviceConstants.isBluetoothPublicType(dev.type) -> {
                val btName = when (dev.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙通话耳机"
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙媒体耳机"
                    26 -> "蓝牙 LE Audio 耳机"
                    27 -> "蓝牙 LE Audio 扬声器"
                    else -> "蓝牙音频设备"
                }
                val btBlockActive = isInput && config.enabled && config.blockBluetoothMic
                DeviceUiSpec(
                    friendlyName = btName,
                    meta = meta,
                    tagText = when {
                        !isInput -> "蓝牙放音"
                        btBlockActive -> "蓝牙麦在线"
                        else -> "蓝牙保留"
                    },
                    iconRes = R.drawable.ic_bluetooth,
                    bgRes = if (btBlockActive) R.color.status_warn_bg else R.color.status_bt_bg,
                    fgRes = if (btBlockActive) R.color.status_warn_fg else R.color.status_bt_fg
                )
            }

            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> DeviceUiSpec(
                friendlyName = if (isInput) "3.5mm 耳机麦克风" else "3.5mm 有线耳机",
                meta = meta,
                tagText = if (isInput) "有线麦在线" else "有线放音",
                iconRes = R.drawable.ic_headphones,
                bgRes = if (isInput) R.color.status_warn_bg else R.color.status_ok_bg,
                fgRes = if (isInput) R.color.status_warn_fg else R.color.status_ok_fg
            )

            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> DeviceUiSpec(
                friendlyName = "3.5mm 无麦耳机",
                meta = meta,
                tagText = "有线放音",
                iconRes = R.drawable.ic_headphones,
                bgRes = R.color.status_ok_bg,
                fgRes = R.color.status_ok_fg
            )

            dev.type == AudioDeviceInfo.TYPE_USB_HEADSET -> DeviceUiSpec(
                friendlyName = if (isInput) "Type-C 数字耳机麦" else "Type-C 数字耳机",
                meta = meta,
                tagText = if (isInput) "USB麦在线" else "Type-C放音",
                iconRes = R.drawable.ic_usb,
                bgRes = if (isInput) R.color.status_warn_bg else R.color.status_ok_bg,
                fgRes = if (isInput) R.color.status_warn_fg else R.color.status_ok_fg
            )

            dev.type == AudioDeviceInfo.TYPE_USB_DEVICE || dev.type == AudioDeviceInfo.TYPE_USB_ACCESSORY -> DeviceUiSpec(
                friendlyName = if (isInput) "USB 外置麦克风 / 声卡" else "Type-C / USB 音频输出",
                meta = meta,
                tagText = if (isInput) "USB输入" else "USB放音",
                iconRes = R.drawable.ic_usb,
                bgRes = if (isInput) R.color.status_paused_bg else R.color.status_ok_bg,
                fgRes = if (isInput) R.color.status_paused_fg else R.color.status_ok_fg
            )

            dev.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> DeviceUiSpec(
                friendlyName = "手机扬声器",
                meta = meta,
                tagText = "内置放音",
                iconRes = R.drawable.ic_graphic_eq,
                bgRes = R.color.status_paused_bg,
                fgRes = R.color.status_paused_fg
            )

            dev.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> DeviceUiSpec(
                friendlyName = "手机听筒",
                meta = meta,
                tagText = "内置听筒",
                iconRes = R.drawable.ic_graphic_eq,
                bgRes = R.color.status_paused_bg,
                fgRes = R.color.status_paused_fg
            )

            dev.type == AudioDeviceInfo.TYPE_TELEPHONY -> DeviceUiSpec(
                friendlyName = "通话基带通道",
                meta = meta,
                tagText = "系统通道",
                iconRes = R.drawable.ic_mic,
                bgRes = R.color.status_paused_bg,
                fgRes = R.color.status_paused_fg
            )

            dev.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> DeviceUiSpec(
                friendlyName = "系统内录通道",
                meta = meta,
                tagText = "系统通道",
                iconRes = R.drawable.ic_graphic_eq,
                bgRes = R.color.status_paused_bg,
                fgRes = R.color.status_paused_fg
            )

            else -> DeviceUiSpec(
                friendlyName = "其他音频设备 (type=${dev.type})",
                meta = meta,
                tagText = if (isInput) "输入" else "输出",
                iconRes = R.drawable.ic_mic,
                bgRes = R.color.status_paused_bg,
                fgRes = R.color.status_paused_fg
            )
        }
    }

    override fun onLevelUpdate(progress: Int, dbFs: Double, routedDevice: AudioDeviceInfo?) {
        binding.progressMicLevel.setProgressCompat(progress, true)
        binding.tvMicDbLarge.text = String.format(Locale.US, "%.1f dBFS", dbFs)

        if (routedDevice != null) {
            val (pillText, bgRes, fgRes) = when {
                routedDevice.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ->
                    Triple("手机内置麦克风", R.color.status_ok_bg, R.color.status_ok_fg)
                AudioDeviceConstants.isBluetoothPublicType(routedDevice.type) ->
                    Triple("蓝牙耳机麦克风", R.color.status_bt_bg, R.color.status_bt_fg)
                else ->
                    Triple("外接有线/USB 麦", R.color.status_warn_bg, R.color.status_warn_fg)
            }
            binding.tvRoutedPill.text = pillText
            binding.tvRoutedPill.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))
            binding.tvRoutedPill.setTextColor(ContextCompat.getColor(this, fgRes))
            binding.tvRoutedDetail.text = "实际路由硬件：${AudioDeviceFormatter.describeDevice(routedDevice)}"
        }
    }

    override fun onMonitorStateChanged(running: Boolean) {
        binding.btnToggleMicTest.text = getString(
            if (running) R.string.btn_stop_mic_test else R.string.btn_start_mic_test
        )
        binding.btnRecordPlayback.isEnabled = !running
        if (!running) {
            binding.progressMicLevel.setProgressCompat(0, true)
            binding.tvMicDbLarge.text = "--.- dBFS"
            binding.tvRoutedPill.text = getString(R.string.mic_routed_idle)
            binding.tvRoutedPill.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.md_surface_subtle)
            )
            binding.tvRoutedPill.setTextColor(ContextCompat.getColor(this, R.color.md_text_secondary))
            binding.tvRoutedDetail.text = "实际路由硬件：开始监测或录音后自动识别"
        }
    }

    override fun onRecordPlaybackState(statusText: String, busy: Boolean) {
        binding.btnRecordPlayback.text = statusText
        binding.btnRecordPlayback.isEnabled = !busy
        binding.btnToggleMicTest.isEnabled = !busy
    }

    override fun onError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
