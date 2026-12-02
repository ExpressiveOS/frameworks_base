/*
 * Copyright (C) 2025 The AxionAOSP Project
 *           (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.pulse

import android.content.Context
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PulseEngine(
    private val context: Context,
    private val settingsRepo: PulseSettingsRepository,
    private val onDataProcessed: (FloatArray) -> Unit
) {
    private data class FrameInput(val isWaveform: Boolean, val data: ByteArray)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val channel = Channel<FrameInput>(Channel.CONFLATED)
    private var consumerJob: Job? = null

    private var fftAverage: Array<FFTAverage>? = null
    private var waveformAverage: Array<FFTAverage>? = null
    private val fudgeFactor = 20

    private fun ensureConsumerRunning() {
        val current = consumerJob
        if (current != null && current.isActive) return
        consumerJob = scope.launch {
            for (frame in channel) {
                val output = if (frame.isWaveform) {
                    computeWaveform(frame.data)
                } else {
                    computeFFT(frame.data)
                }
                withContext(Dispatchers.Main) {
                    onDataProcessed(output)
                }
            }
        }
    }

    fun processFFT(data: ByteArray) {
        ensureConsumerRunning()
        channel.trySend(FrameInput(isWaveform = false, data = data.copyOf()))
    }

    fun processWaveform(data: ByteArray) {
        ensureConsumerRunning()
        channel.trySend(FrameInput(isWaveform = true, data = data.copyOf()))
    }

    private fun computeFFT(data: ByteArray): FloatArray {
        val barCount = settingsRepo.getBarCount()
        if (fftAverage == null || fftAverage!!.size != barCount) {
            fftAverage = Array(barCount) { FFTAverage() }
        }
        val heightMultiplier = if (settingsRepo.isPulseMediaEnabled()) {
            25 / 100f
        } else {
            settingsRepo.getHeightMultiplier()
        }
        val output = FloatArray(barCount)
        val avg = fftAverage!!
        for (i in 0 until barCount) {
            val realIndex = i * 2 + 2
            val imagIndex = i * 2 + 3
            if (realIndex >= data.size || imagIndex >= data.size) continue
            val rfk = data[realIndex].toInt()
            val ifk = data[imagIndex].toInt()
            val magnitude = (rfk * rfk + ifk * ifk).toFloat()
            var dbValue = if (magnitude > 0) (10 * log10(magnitude.toDouble())).toInt() else 0
            dbValue = avg[i].average(dbValue)
            output[i] = dbValue * fudgeFactor.toFloat() * heightMultiplier
        }
        return output
    }

    private fun computeWaveform(data: ByteArray): FloatArray {
        val barCount = settingsRepo.getBarCount()
        if (waveformAverage == null || waveformAverage!!.size != barCount) {
            waveformAverage = Array(barCount) { FFTAverage() }
        }
        val output = FloatArray(barCount)
        val samplesPerBar = (data.size / barCount).coerceAtLeast(1)
        val heightMultiplier = if (settingsRepo.isPulseMediaEnabled()) {
            25 / 100f
        } else {
            settingsRepo.getHeightMultiplier()
        }
        val avg = waveformAverage!!

        for (i in 0 until barCount) {
            val start = i * samplesPerBar
            val end = (start + samplesPerBar).coerceAtMost(data.size)
            if (start >= data.size) continue

            var sum = 0
            for (j in start until end) {
                val centered = (data[j].toInt() and 0xFF) - 128
                sum += abs(centered)
            }
            val avgAmplitude = if (end > start) sum / (end - start) else 0
            val smoothed = avg[i].average(avgAmplitude)
            output[i] = smoothed * fudgeFactor.toFloat() * (heightMultiplier * 0.6f)
        }
        return output
    }

    fun pause() {
        consumerJob?.cancel()
        consumerJob = null
    }

    fun stop() {
        pause()
    }

    private class FFTAverage {
        companion object {
            private const val WINDOW_LENGTH = 2
        }

        private val window = ArrayDeque<Float>(WINDOW_LENGTH)
        private var average = 0f

        fun average(db: Int): Int {
            if (window.size >= WINDOW_LENGTH) {
                val removed = window.removeFirst()
                average -= removed
            }

            val newVal = db / WINDOW_LENGTH.toFloat()
            average += newVal
            window.addLast(newVal)

            return average.roundToInt()
        }
    }
}
