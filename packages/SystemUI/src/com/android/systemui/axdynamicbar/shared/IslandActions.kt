package com.android.systemui.axdynamicbar.shared

import android.net.Uri
import com.android.systemui.axdynamicbar.model.IslandEvent

const val EVENT_TYPE_SCREEN_RECORDING = "screen_recording"
const val EVENT_TYPE_PRIVACY = "privacy"
const val EVENT_TYPE_CASTING = "casting"

val EVENT_TYPE_IDS: Map<Class<out IslandEvent>, String> =
    mapOf(
        IslandEvent.AudioRecording::class.java to "audio_recording",
        IslandEvent.PromotedOngoing::class.java to "promoted_ongoing",
        IslandEvent.Sports::class.java to "sports",
        IslandEvent.Media::class.java to "media",
        IslandEvent.NowPlaying::class.java to "media",
        IslandEvent.Call::class.java to "call",
        IslandEvent.Bluetooth::class.java to "bluetooth",
        IslandEvent.Hotspot::class.java to "hotspot",
        IslandEvent.Charging::class.java to "charging",
        IslandEvent.Alarm::class.java to "alarm",
        IslandEvent.Timer::class.java to "timer",
        IslandEvent.Stopwatch::class.java to "stopwatch",
        IslandEvent.RingerMode::class.java to "ringer",
        IslandEvent.Vpn::class.java to "vpn",
        IslandEvent.Clipboard::class.java to "clipboard",
        IslandEvent.Notification::class.java to "notification",
        IslandEvent.AppSwitch::class.java to "app_switch",
        IslandEvent.Torch::class.java to "torch",
        IslandEvent.BiometricUnlock::class.java to "biometric_unlock",
        IslandEvent.AospChip::class.java to "aosp_chip",
    )

/**
 * Resolves the Evolver event-type toggle ID(s) for an [IslandEvent], including AOSP absorbed chips
 * ("screen_recording", "casting", "privacy", "call").
 */
fun eventTypeIdsFor(event: IslandEvent): List<String> =
    when (event) {
        is IslandEvent.AospChip -> {
            val key = event.active.key
            val ids = mutableListOf("aosp_chip")
            when {
                key == "ScreenRecord" -> ids.add(EVENT_TYPE_SCREEN_RECORDING)
                key == "ShareToApp" || key == "CastToOtherDevice" -> ids.add(EVENT_TYPE_CASTING)
                key.startsWith("callChip-") -> ids.add("call")
            }
            if (event.active.isImportantForPrivacy) {
                ids.add(EVENT_TYPE_PRIVACY)
            }
            ids
        }
        is IslandEvent.NowPlaying -> listOf("media", "now_playing")
        else -> listOfNotNull(EVENT_TYPE_IDS[event::class.java])
    }

interface IslandActions {
    val onFocusableRequested: ((Boolean) -> Unit)?
        get() = null
    fun collapseIsland()
    fun dismissEvent(event: IslandEvent)
    fun togglePlayPause()
    fun skipNext()
    fun skipPrev()
    fun seekTo(position: Long)
    fun sendCustomAction(action: String)
    fun openMediaOutputSwitcher()
    fun openMediaApp()
    fun disconnectBluetooth(address: String)
    fun setRingerMode(mode: Int)
    fun toggleTorch()
    fun setTorchLevel(level: Int)
    fun setTorchLevelTemporary(level: Int)
    fun copyToClipboard(text: String)
    fun copyUriToClipboard(uri: Uri)
    fun openUrl(url: String)
    fun removeClipboardItem(id: Long)
    fun switchToApp(taskId: Int)
    fun killApp(taskId: Int)
    fun onNotificationInteraction(eventId: String)
    fun onNotificationInteractionEnd(eventId: String)
    fun onNotificationAlertInteractionStart()
    fun onNotificationAlertInteractionEnd()
    fun onAlertReplyActiveChanged(active: Boolean) {}
    fun launchNotificationDismissingKeyguard(event: IslandEvent.Notification)
}
