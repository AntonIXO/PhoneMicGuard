package io.github.dopoil.phonemicguard.hook

import android.bluetooth.BluetoothCodecConfig
import io.github.dopoil.phonemicguard.config.ModuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudioDeviceMatcherTest {

    @Before
    fun setUp() {
        for (card in UsbAudioCardRegistry.snapshotCards()) {
            UsbAudioCardRegistry.unregisterOutputCard(card, "usb_alsa")
            UsbAudioCardRegistry.unregisterOutputCard(card, "audio_sys_out")
        }
    }

    @Test
    fun wired35mmInputIsBlockedWhenEnabled() {
        val dev = AudioDeviceMatcher.parseFromLegacyInt(
            AudioDeviceConstants.DEVICE_IN_WIRED_HEADSET,
            "",
            "h2w"
        )
        val decision = AudioDeviceMatcher.evaluateInputConnection(dev, ModuleConfig(), UsbAudioCardRegistry)
        assertTrue(decision.shouldBlock)
        assertEquals(FilterDecision.BLOCK_35MM, decision)
    }

    @Test
    fun typeCUsbHeadsetInputIsBlockedWhenEnabled() {
        val dev = ParsedAudioDevice(
            internalType = AudioDeviceConstants.DEVICE_IN_USB_HEADSET,
            role = AudioDeviceConstants.ROLE_INPUT,
            publicType = AudioDeviceConstants.TYPE_USB_HEADSET,
            address = "card=1;device=0",
            name = "USB-C Headset"
        )
        val decision = AudioDeviceMatcher.evaluateInputConnection(dev, ModuleConfig(), UsbAudioCardRegistry)
        assertTrue(decision.shouldBlock)
        assertEquals(FilterDecision.BLOCK_USB_HEADSET, decision)
    }

    @Test
    fun typeCComboDongleReportingUsbDeviceIsBlockedWhilePureUsbMicIsPreserved() {
        UsbAudioCardRegistry.registerOutputCard("card=1;device=0", "usb_alsa")

        val comboDongleIn = ParsedAudioDevice(
            internalType = AudioDeviceConstants.DEVICE_IN_USB_DEVICE,
            role = AudioDeviceConstants.ROLE_INPUT,
            publicType = AudioDeviceConstants.TYPE_USB_DEVICE,
            address = "card=1;device=0",
            name = "CX31993 USB Audio"
        )
        val pureMicIn = ParsedAudioDevice(
            internalType = AudioDeviceConstants.DEVICE_IN_USB_DEVICE,
            role = AudioDeviceConstants.ROLE_INPUT,
            publicType = AudioDeviceConstants.TYPE_USB_DEVICE,
            address = "card=2;device=0",
            name = "DJI Mic RX"
        )

        val defaultCfg = ModuleConfig(blockUsbHeadsetMic = true, blockPureUsbMic = false)
        assertEquals(
            FilterDecision.BLOCK_USB_COMBO_DEVICE,
            AudioDeviceMatcher.evaluateInputConnection(comboDongleIn, defaultCfg, UsbAudioCardRegistry)
        )
        assertEquals(
            FilterDecision.ALLOW_PURE_USB_MIC,
            AudioDeviceMatcher.evaluateInputConnection(pureMicIn, defaultCfg, UsbAudioCardRegistry)
        )

        val strictCfg = defaultCfg.copy(blockPureUsbMic = true)
        assertEquals(
            FilterDecision.BLOCK_PURE_USB_MIC,
            AudioDeviceMatcher.evaluateInputConnection(pureMicIn, strictCfg, UsbAudioCardRegistry)
        )
    }

    @Test
    fun bluetoothInputsRespectToggleAndNeverBlockOutputs() {
        val defaultCfg = ModuleConfig(
            enabled = true,
            block35mmMic = true,
            blockUsbHeadsetMic = true,
            blockPureUsbMic = true,
            blockBluetoothMic = false
        )
        val blockBtCfg = defaultCfg.copy(blockBluetoothMic = true)

        val scoIn = ParsedAudioDevice(
            internalType = AudioDeviceConstants.DEVICE_IN_BLUETOOTH_SCO_HEADSET,
            role = AudioDeviceConstants.ROLE_INPUT,
            publicType = AudioDeviceConstants.TYPE_BLUETOOTH_SCO,
            address = "AA:BB:CC:DD:EE:FF",
            name = "AirPods"
        )
        val bleIn = ParsedAudioDevice(
            internalType = AudioDeviceConstants.DEVICE_IN_BLE_HEADSET,
            role = AudioDeviceConstants.ROLE_INPUT,
            publicType = AudioDeviceConstants.TYPE_BLE_HEADSET,
            address = "11:22:33:44:55:66",
            name = "LE Buds"
        )
        val a2dpIn = ParsedAudioDevice(
            internalType = AudioDeviceConstants.DEVICE_IN_BLUETOOTH_A2DP,
            role = AudioDeviceConstants.ROLE_INPUT,
            publicType = AudioDeviceConstants.TYPE_BLUETOOTH_A2DP,
            address = "AA:BB:CC:DD:EE:FF",
            name = "BT A2DP"
        )

        // Default OFF -> all BT inputs allowed
        for (bt in listOf(scoIn, bleIn, a2dpIn)) {
            val d = AudioDeviceMatcher.evaluateInputConnection(bt, defaultCfg, UsbAudioCardRegistry)
            assertFalse(d.shouldBlock)
            assertEquals(FilterDecision.ALLOW_BLUETOOTH, d)
        }

        // Toggle ON -> BT inputs blocked with accurate classification
        assertEquals(
            FilterDecision.BLOCK_BT_SCO,
            AudioDeviceMatcher.evaluateInputConnection(scoIn, blockBtCfg, UsbAudioCardRegistry)
        )
        assertEquals(
            FilterDecision.BLOCK_BT_BLE,
            AudioDeviceMatcher.evaluateInputConnection(bleIn, blockBtCfg, UsbAudioCardRegistry)
        )
        assertEquals(
            FilterDecision.BLOCK_BT_SCO,
            AudioDeviceMatcher.evaluateInputConnection(a2dpIn, blockBtCfg, UsbAudioCardRegistry)
        )

        // BT outputs MUST NEVER be blocked regardless of settings
        val btOutputs = listOf(
            AudioDeviceConstants.DEVICE_OUT_BLUETOOTH_A2DP,
            AudioDeviceConstants.DEVICE_OUT_BLUETOOTH_SCO_HEADSET,
            AudioDeviceConstants.DEVICE_OUT_BLE_HEADSET
        )
        for (outType in btOutputs) {
            val outDev = AudioDeviceMatcher.parseFromLegacyInt(outType, "AA:BB:CC:DD:EE:FF", "Buds")
            val d = AudioDeviceMatcher.evaluateInputConnection(outDev, blockBtCfg, UsbAudioCardRegistry)
            assertFalse("Bluetooth output must never be blocked", d.shouldBlock)
            assertEquals(FilterDecision.ALLOW_OUTPUT, d)
        }
    }

    @Test
    fun wiredAndBluetoothRulesAreOrthogonalWithoutConflicts() {
        val wiredIn = AudioDeviceMatcher.parseFromLegacyInt(AudioDeviceConstants.DEVICE_IN_WIRED_HEADSET, "", "h2w")
        val btIn = AudioDeviceMatcher.parseFromLegacyInt(AudioDeviceConstants.DEVICE_IN_BLUETOOTH_SCO_HEADSET, "AA:BB", "BT")

        val btOnlyCfg = ModuleConfig(
            enabled = true,
            block35mmMic = false,
            blockUsbHeadsetMic = false,
            blockBluetoothMic = true
        )
        assertFalse(AudioDeviceMatcher.evaluateInputConnection(wiredIn, btOnlyCfg, UsbAudioCardRegistry).shouldBlock)
        assertTrue(AudioDeviceMatcher.evaluateInputConnection(btIn, btOnlyCfg, UsbAudioCardRegistry).shouldBlock)

        val wiredOnlyCfg = ModuleConfig(
            enabled = true,
            block35mmMic = true,
            blockUsbHeadsetMic = true,
            blockBluetoothMic = false
        )
        assertTrue(AudioDeviceMatcher.evaluateInputConnection(wiredIn, wiredOnlyCfg, UsbAudioCardRegistry).shouldBlock)
        assertFalse(AudioDeviceMatcher.evaluateInputConnection(btIn, wiredOnlyCfg, UsbAudioCardRegistry).shouldBlock)

        val bothOnCfg = wiredOnlyCfg.copy(blockBluetoothMic = true)
        assertTrue(AudioDeviceMatcher.evaluateInputConnection(wiredIn, bothOnCfg, UsbAudioCardRegistry).shouldBlock)
        assertTrue(AudioDeviceMatcher.evaluateInputConnection(btIn, bothOnCfg, UsbAudioCardRegistry).shouldBlock)
    }

    @Test
    fun wiredAndUsbOutputsAreNeverBlocked() {
        val outputs = listOf(
            AudioDeviceConstants.DEVICE_OUT_WIRED_HEADSET,
            AudioDeviceConstants.DEVICE_OUT_WIRED_HEADPHONE,
            AudioDeviceConstants.DEVICE_OUT_USB_HEADSET,
            AudioDeviceConstants.DEVICE_OUT_USB_DEVICE
        )
        val cfg = ModuleConfig(
            enabled = true,
            block35mmMic = true,
            blockUsbHeadsetMic = true,
            blockPureUsbMic = true,
            blockBluetoothMic = true
        )

        for (outType in outputs) {
            val dev = AudioDeviceMatcher.parseFromLegacyInt(outType, "card=1;device=0", "Headset")
            val decision = AudioDeviceMatcher.evaluateInputConnection(dev, cfg, UsbAudioCardRegistry)
            assertFalse("Output must never be blocked: ${dev.summary()}", decision.shouldBlock)
            assertEquals(FilterDecision.ALLOW_OUTPUT, decision)
        }
    }

    @Test
    fun masterDisableAllowsAllWiredUsbAndBluetoothInputs() {
        val cfg = ModuleConfig(enabled = false, blockBluetoothMic = true, blockBluetoothScoKeepA2dp = true)
        val wiredIn = AudioDeviceMatcher.parseFromLegacyInt(AudioDeviceConstants.DEVICE_IN_WIRED_HEADSET, "", "h2w")
        val usbIn = AudioDeviceMatcher.parseFromLegacyInt(AudioDeviceConstants.DEVICE_IN_USB_HEADSET, "card=1;device=0", "USB")
        val btIn = AudioDeviceMatcher.parseFromLegacyInt(AudioDeviceConstants.DEVICE_IN_BLUETOOTH_SCO_HEADSET, "AA:BB", "BT")

        assertEquals(FilterDecision.ALLOW_DISABLED, AudioDeviceMatcher.evaluateInputConnection(wiredIn, cfg, UsbAudioCardRegistry))
        assertEquals(FilterDecision.ALLOW_DISABLED, AudioDeviceMatcher.evaluateInputConnection(usbIn, cfg, UsbAudioCardRegistry))
        assertEquals(FilterDecision.ALLOW_DISABLED, AudioDeviceMatcher.evaluateInputConnection(btIn, cfg, UsbAudioCardRegistry))
    }

    @Test
    fun bluetoothCodecSnapshotDecodesRatesBitsChannelsAndFormats() {
        assertEquals(96000, BluetoothCodecSnapshot.decodeSampleRate(BluetoothCodecConfig.SAMPLE_RATE_96000))
        assertEquals(44100, BluetoothCodecSnapshot.decodeSampleRate(BluetoothCodecConfig.SAMPLE_RATE_44100))
        assertEquals(24, BluetoothCodecSnapshot.decodeBitsPerSample(BluetoothCodecConfig.BITS_PER_SAMPLE_24))
        assertEquals(32, BluetoothCodecSnapshot.decodeBitsPerSample(BluetoothCodecConfig.BITS_PER_SAMPLE_32))
        assertEquals("立体声", BluetoothCodecSnapshot.decodeChannelMode(BluetoothCodecConfig.CHANNEL_MODE_STEREO))
        assertEquals("990 kbps", BluetoothCodecSnapshot.decodeBitrateHint("LDAC", BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC, 1000L))
        assertEquals("LDAC", AudioDeviceConstants.audioFormatToCodecName(0x23000000))
        assertEquals("AAC", AudioDeviceConstants.audioFormatToCodecName(0x04000000))
        assertEquals("aptX HD", AudioDeviceConstants.audioFormatToCodecName(0x21000000))

        val snap = BluetoothCodecSnapshot(
            connected = true,
            deviceName = "WF-1000XM5",
            codecName = "LDAC",
            sampleRateHz = 96000,
            bitsPerSample = 32,
            channelMode = "立体声",
            bitrateHint = "990 kbps",
            transportLabel = "A2DP"
        )
        assertEquals("LDAC (990 kbps) · 96 kHz · 32-bit", snap.compactSummary())
    }

    @Test
    fun extractAlsaCardKeyParsesStandardAndCustomFormats() {
        assertEquals("card=1", AudioDeviceConstants.extractAlsaCardKey("card=1;device=0"))
        assertEquals("card=12", AudioDeviceConstants.extractAlsaCardKey("CARD = 12;device=1"))
        assertEquals("usb-custom", AudioDeviceConstants.extractAlsaCardKey("  usb-custom  "))
        assertEquals(null, AudioDeviceConstants.extractAlsaCardKey("   "))
    }
}
