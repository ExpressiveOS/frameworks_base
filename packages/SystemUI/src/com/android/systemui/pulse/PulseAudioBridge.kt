package com.android.systemui.pulse

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.media.MediaSessionManager
import javax.inject.Inject

@SysUISingleton
class PulseAudioBridge @Inject constructor(
    private val context: Context,
    private val settingsRepository: PulseSettingsRepository,
) : MediaSessionManager.MediaDataListener {
    private val pulseEnabledState = mutableStateOf(
        settingsRepository.isPulseEnabled() && settingsRepository.isPulseMediaEnabled()
    )
    val pulseEnabled: Boolean by pulseEnabledState

    private var activeClientCount = 0
    private var onPulseEnabledChanged: (() -> Unit)? = null

    private val rendererLock = Any()
    @Volatile
    private var rendererInstance: PulseRenderer? = null
    private var latestMediaColor: Int? = null

    val renderer: PulseRenderer
        get() = rendererInstance ?: synchronized(rendererLock) {
            rendererInstance ?: PulseRenderer(context, settingsRepository).also { r ->
                latestMediaColor?.let { color -> r.onMediaColorsChanged(color) }
                rendererInstance = r
            }
        }

    private val engineDelegate = lazy {
        PulseEngine(context, settingsRepository) { heights ->
            renderer.updateHeights(heights)
        }
    }
    private val engine: PulseEngine by engineDelegate

    fun setOnPulseEnabledChangedListener(listener: () -> Unit) {
        onPulseEnabledChanged = listener
    }

    private val dataListener = object : PulseAudioDataProcessor.DataListener {
        override fun onDataUpdate(data: PulseData) {
            when (audioProcessor.captureMode) {
                PulseAudioDataProcessor.CaptureMode.FFT ->
                    data.fftBytes?.let { engine.processFFT(it) }
                PulseAudioDataProcessor.CaptureMode.WAVEFORM ->
                    data.waveformBytes?.let { engine.processWaveform(it) }
            }
        }
    }

    private val audioProcessorDelegate = lazy {
        PulseAudioDataProcessor(context).apply {
            captureMode = settingsRepository.getCaptureMode()
            setDataListener(dataListener)
        }
    }
    private val audioProcessor: PulseAudioDataProcessor by audioProcessorDelegate

    private val onSettingsChanged: () -> Unit = {
        val newEnabled = settingsRepository.isPulseEnabled() && settingsRepository.isPulseMediaEnabled()
        if (newEnabled != pulseEnabledState.value) {
            pulseEnabledState.value = newEnabled
            if (!newEnabled && activeClientCount > 0 && audioProcessorDelegate.isInitialized()) {
                audioProcessor.stopCapture()
            } else if (newEnabled && activeClientCount > 0 && !audioProcessor.isCapturing()) {
                audioProcessor.startCapture()
            }
            onPulseEnabledChanged?.invoke()
        }
        if (audioProcessorDelegate.isInitialized()) {
            audioProcessor.captureMode = settingsRepository.getCaptureMode()
        }
    }

    init {
        settingsRepository.setOnSettingsChangedListener(onSettingsChanged)
        settingsRepository.startObserving()
        // Receive media color updates when Compose remedia bypasses legacy MediaControlPanel.
        MediaSessionManager.get().addListener(this)
    }

    fun acquire() {
        activeClientCount++
        if (!pulseEnabled) return
        if (!audioProcessor.isCapturing()) audioProcessor.startCapture()
    }

    fun release() {
        activeClientCount = (activeClientCount - 1).coerceAtLeast(0)
        if (activeClientCount == 0 && audioProcessorDelegate.isInitialized()) {
            audioProcessor.stopCapture()
        }
    }

    fun destroy() {
        MediaSessionManager.get().removeListener(this)
        settingsRepository.removeOnSettingsChangedListener(onSettingsChanged)
        if (engineDelegate.isInitialized()) {
            engine.stop()
        }
        if (audioProcessorDelegate.isInitialized()) {
            audioProcessor.cleanup()
        }
        rendererInstance?.cleanup()
    }

    override fun onMediaColorsChanged(color: Int) {
        val targetRenderer = synchronized(rendererLock) {
            if (latestMediaColor == color) return
            latestMediaColor = color
            rendererInstance
        }
        targetRenderer?.onMediaColorsChanged(color)
    }
}
