package io.github.dopoil.phonemicguard.hook

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks active USB ALSA sound cards that provide audio playback (output).
 *
 * Why this matters:
 * - Type-C earphones and Type-C-to-3.5mm DAC dongles (even cheap dongles that report
 *   DEVICE_IN_USB_DEVICE instead of DEVICE_IN_USB_HEADSET, or dongles with a mic-less
 *   3-pole headphone attached) expose an output channel on their ALSA card.
 * - Standalone USB microphones (e.g. DJI Mic, Rode Wireless, USB studio mic) typically
 *   have NO audio output channel on their ALSA card, so we can avoid blocking them by default.
 */
object UsbAudioCardRegistry {
    // cardKey -> active source tags (e.g. "usb_alsa", "audio_sys_out")
    private val outputCards = ConcurrentHashMap<String, MutableSet<String>>()

    fun registerOutputCard(addressOrCard: String?, sourceTag: String) {
        val key = AudioDeviceConstants.extractAlsaCardKey(addressOrCard) ?: return
        outputCards.compute(key) { _, existing ->
            val set = existing ?: ConcurrentHashMap.newKeySet()
            set.add(sourceTag)
            set
        }
    }

    fun unregisterOutputCard(addressOrCard: String?, sourceTag: String) {
        val key = AudioDeviceConstants.extractAlsaCardKey(addressOrCard) ?: return
        outputCards.computeIfPresent(key) { _, existing ->
            existing.remove(sourceTag)
            if (existing.isEmpty()) null else existing
        }
    }

    fun hasOutputForAddress(address: String?): Boolean {
        val key = AudioDeviceConstants.extractAlsaCardKey(address)
        if (key != null) {
            return outputCards.containsKey(key)
        }
        // Only fall back when the framework provided an empty address string
        return outputCards.isNotEmpty()
    }

    fun snapshotCards(): List<String> = outputCards.keys.sorted()
}
