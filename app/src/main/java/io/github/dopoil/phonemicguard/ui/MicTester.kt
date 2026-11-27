package io.github.dopoil.phonemicguard.ui

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Interactive microphone verifier:
 * - Deliberately uses standard MediaRecorder.AudioSource.MIC WITHOUT setPreferredDevice()
 *   so users observe the TRUE system-level routing decided by AudioPolicyManager.
 * - Reports exact routed AudioDeviceInfo + live dBFS level + 3-second record & playback.
 */
class MicTester {

    interface Listener {
        fun onLevelUpdate(progress: Int, dbFs: Double, routedDevice: AudioDeviceInfo?)
        fun onMonitorStateChanged(running: Boolean)
        fun onRecordPlaybackState(statusText: String, busy: Boolean)
        fun onError(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val monitoring = AtomicBoolean(false)
    private val recordingClip = AtomicBoolean(false)

    val isMonitoring: Boolean get() = monitoring.get()
    val isRecordingClip: Boolean get() = recordingClip.get()

    @SuppressLint("MissingPermission")
    fun startMonitor(listener: Listener) {
        if (recordingClip.get()) return
        if (!monitoring.compareAndSet(false, true)) return

        mainHandler.post { listener.onMonitorStateChanged(true) }

        thread(name = "MicTester-Monitor", isDaemon = true) {
            var recorder: AudioRecord? = null
            try {
                val sampleRate = 16000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(3200)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord 初始化失败")
                }

                val routingListener = AudioRouting.OnRoutingChangedListener { routing ->
                    val routed = routing.routedDevice
                    mainHandler.post {
                        if (monitoring.get()) {
                            listener.onLevelUpdate(0, -60.0, routed)
                        }
                    }
                }
                recorder.addOnRoutingChangedListener(routingListener, mainHandler)
                recorder.startRecording()

                val buffer = ShortArray(minBuf / 2)
                var lastUpdateMs = 0L

                while (monitoring.get()) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = buffer[i].toDouble()
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / read)
                    val db = if (rms > 1.0) 20.0 * log10(rms / 32768.0) else -60.0
                    val clampedDb = db.coerceIn(-60.0, 0.0)
                    val progress = (((clampedDb + 60.0) / 60.0) * 100.0).toInt().coerceIn(0, 100)

                    val now = System.currentTimeMillis()
                    if (now - lastUpdateMs >= 70L) {
                        lastUpdateMs = now
                        val routed = runCatching { recorder.routedDevice }.getOrNull()
                        mainHandler.post {
                            if (monitoring.get()) {
                                listener.onLevelUpdate(progress, clampedDb, routed)
                            }
                        }
                    }
                }

                runCatching { recorder.removeOnRoutingChangedListener(routingListener) }
            } catch (t: Throwable) {
                mainHandler.post { listener.onError("录音监测失败：${t.message ?: t.javaClass.simpleName}") }
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                monitoring.set(false)
                mainHandler.post { listener.onMonitorStateChanged(false) }
            }
        }
    }

    fun stopMonitor() {
        monitoring.set(false)
    }

    @SuppressLint("MissingPermission")
    fun recordAndPlayback3s(listener: Listener) {
        if (monitoring.get()) {
            stopMonitor()
        }
        if (!recordingClip.compareAndSet(false, true)) return

        mainHandler.post { listener.onRecordPlaybackState("正在录音（3 秒）… 请轻敲手机底部麦克风", true) }

        thread(name = "MicTester-Clip", isDaemon = true) {
            var recorder: AudioRecord? = null
            var track: AudioTrack? = null
            try {
                val sampleRate = 16000
                val minInBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(3200)

                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minInBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord 初始化失败")
                }

                val targetBytes = sampleRate * 2 * 3 // 3 seconds, 16-bit mono
                val pcmOut = ByteArrayOutputStream(targetBytes)
                val chunk = ByteArray(minInBuf)
                var capturedRouted: AudioDeviceInfo? = null

                recorder.startRecording()
                val startMs = System.currentTimeMillis()
                while (pcmOut.size() < targetBytes && (System.currentTimeMillis() - startMs) < 3500L) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        pcmOut.write(chunk, 0, read)
                        if (capturedRouted == null) {
                            capturedRouted = runCatching { recorder.routedDevice }.getOrNull()
                        }
                        val db = computeDb(chunk, read)
                        val prog = (((db + 60.0) / 60.0) * 100.0).toInt().coerceIn(0, 100)
                        val routedSnapshot = capturedRouted
                        mainHandler.post { listener.onLevelUpdate(prog, db, routedSnapshot) }
                    }
                }
                recorder.stop()
                recorder.release()
                recorder = null

                val audioBytes = pcmOut.toByteArray()
                val routedLabel = AudioDeviceFormatter.describeDevice(capturedRouted)
                mainHandler.post {
                    listener.onRecordPlaybackState("正在回放刚刚的录音（来源：$routedLabel）…", true)
                }

                val minOutBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(3200)

                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minOutBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track.play()
                var offset = 0
                while (offset < audioBytes.size) {
                    val toWrite = (audioBytes.size - offset).coerceAtMost(minOutBuf)
                    val written = track.write(audioBytes, offset, toWrite)
                    if (written <= 0) break
                    offset += written
                }
                track.stop()
                track.release()
                track = null

                mainHandler.post {
                    listener.onRecordPlaybackState("录 3 秒并回放", false)
                }
            } catch (t: Throwable) {
                mainHandler.post {
                    listener.onError("录音回放失败：${t.message ?: t.javaClass.simpleName}")
                    listener.onRecordPlaybackState("录 3 秒并回放", false)
                }
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                runCatching { track?.stop() }
                runCatching { track?.release() }
                recordingClip.set(false)
            }
        }
    }

    private fun computeDb(pcm16Le: ByteArray, len: Int): Double {
        val samples = len / 2
        if (samples <= 0) return -60.0
        var sumSq = 0.0
        var i = 0
        while (i + 1 < len) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sumSq += sample * sample
            i += 2
        }
        val rms = sqrt(sumSq / samples)
        return (if (rms > 1.0) 20.0 * log10(rms / 32768.0) else -60.0).coerceIn(-60.0, 0.0)
    }
}

object AudioDeviceFormatter {
    fun describeDevice(dev: AudioDeviceInfo?): String {
        if (dev == null) return "未知设备"
        val typeName = when (dev.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "手机内置麦克风 (BUILTIN_MIC)"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "听筒 (EARPIECE)"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "扬声器 (SPEAKER)"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "3.5mm 有线带麦耳机 (WIRED_HEADSET)"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "3.5mm 无麦耳机 (WIRED_HEADPHONES)"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "Type-C 数字耳机 (USB_HEADSET)"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB 音频设备 (USB_DEVICE)"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB 配件音频 (USB_ACCESSORY)"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙通话耳机 (BT_SCO)"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙媒体耳机 (BT_A2DP)"
            AudioDeviceInfo.TYPE_HEARING_AID -> "蓝牙助听器 (HEARING_AID)"
            26 -> "蓝牙 LE Audio 耳机 (BLE_HEADSET)"
            27 -> "蓝牙 LE Audio 扬声器 (BLE_SPEAKER)"
            30 -> "蓝牙 LE Audio 广播 (BLE_BROADCAST)"
            AudioDeviceInfo.TYPE_TELEPHONY -> "通话基带 (TELEPHONY)"
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "系统内录 (REMOTE_SUBMIX)"
            else -> "其他类型 (type=${dev.type})"
        }
        val product = dev.productName?.toString()?.trim().orEmpty()
        val addr = dev.address?.trim().orEmpty()
        val extra = buildList {
            if (product.isNotEmpty() && !product.equals(android.os.Build.MODEL, ignoreCase = true)) {
                add(product)
            }
            if (addr.isNotEmpty()) {
                add(addr)
            }
        }.joinToString(", ")
        return if (extra.isNotEmpty()) "$typeName [$extra]" else typeName
    }
}
