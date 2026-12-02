/*
 * Copyright (C) 2025 AxionOS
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
package com.android.systemui.media.controls.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import android.widget.SeekBar
import com.android.systemui.media.MediaSessionManager
import kotlin.math.*

class WaveformSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.seekBarStyle,
) : SeekBar(context, attrs, defStyleAttr), MediaSessionManager.MediaDataListener {

    private val density = resources.displayMetrics.density
    
    private val progressPath = Path()
    private val backgroundRect = RectF()
    private val progressRect = RectF()
    private var wavePointsX = FloatArray(256)
    private var wavePointsY = FloatArray(256)
    
    private val trackHeight = 6f * density
    private val cornerRadius = 8f * density
    private val thumbRadius = 8f * density
    
    private val waveHeight = 12f * density
    private val waveLength = 80f * density
    private val minWaveTrackLength = waveLength * 1.0f
    
    private val defaultPrimaryColor =
        context.getColor(com.android.internal.R.color.materialColorPrimary)
    private val defaultTrackColor =
        context.getColor(com.android.internal.R.color.materialColorOnSurfaceVariant)

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = defaultTrackColor
        alpha = 77
    }
    
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = defaultPrimaryColor
    }
    
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = defaultPrimaryColor
    }
    
    private var wavePhase = 0f
    private var waveAmplitudeMultiplier = 0f
    private var waveAnimator: ValueAnimator? = null
    private var fadeAnimator: ValueAnimator? = null
    var isPlaying = false
        private set
    var followsMediaColors = true
    
    init {
        thumb = TransparentDrawable()
        splitTrack = false
        progressDrawable = TransparentDrawable()
    }
    
    fun startWaveAnimation() {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            isPlaying = true
            waveAnimator?.cancel()
            waveAnimator = null
            fadeAnimator?.cancel()
            fadeAnimator = null
            waveAmplitudeMultiplier = 0f
            wavePhase = 0f
            invalidate()
            return
        }
        if (isPlaying && waveAnimator?.isRunning == true) return
        isPlaying = true
        
        fadeAnimator?.cancel()
        fadeAnimator = ValueAnimator.ofFloat(waveAmplitudeMultiplier, 1f).apply {
            duration = 300L
            addUpdateListener { 
                waveAmplitudeMultiplier = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        
        waveAnimator?.cancel()
        waveAnimator = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
            duration = 3500L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { 
                wavePhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
    
    fun stopWaveAnimation() {
        isPlaying = false
        waveAnimator?.cancel()
        waveAnimator = null
        
        fadeAnimator?.cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            fadeAnimator = null
            waveAmplitudeMultiplier = 0f
            invalidate()
            return
        }
        fadeAnimator = ValueAnimator.ofFloat(waveAmplitudeMultiplier, 0f).apply {
            duration = 300L
            addUpdateListener { 
                waveAmplitudeMultiplier = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
    
    fun regenerateWaveform(seed: Long = System.currentTimeMillis()) {
        invalidate()
    }
    
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MediaSessionManager.get().addListener(this)
        
        if (isPlaying && !ValueAnimator.areAnimatorsEnabled()) {
            waveAmplitudeMultiplier = 0f
            invalidate()
        } else if (isPlaying && ValueAnimator.areAnimatorsEnabled() && waveAnimator?.isRunning != true) {
            waveAnimator?.cancel()
            waveAnimator = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
                duration = 3500L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { 
                    wavePhase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }
    
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            waveAnimator?.cancel()
            waveAnimator = null
            fadeAnimator?.cancel()
            fadeAnimator = null
        } else if (isPlaying && ValueAnimator.areAnimatorsEnabled() && waveAnimator?.isRunning != true) {
            waveAmplitudeMultiplier = 1f
            waveAnimator = ValueAnimator.ofFloat(0f, (2 * Math.PI).toFloat()).apply {
                duration = 3500L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    wavePhase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        MediaSessionManager.get().removeListener(this)
        waveAnimator?.cancel()
        waveAnimator = null
        fadeAnimator?.cancel()
        fadeAnimator = null
    }
    
    override fun onMediaColorsChanged(color: Int) {
        if (followsMediaColors) {
            post { setWaveformColor(color) }
        }
    }
    
    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        val pLeft = paddingLeft.toFloat()
        val pRight = paddingRight.toFloat()
        
        val drawWidth = width - pLeft - pRight
        if (drawWidth <= 0) return
        
        val centerY = height / 2f
        val trackTop = centerY - trackHeight / 2f
        val trackBottom = centerY + trackHeight / 2f
        
        val ratio = if (max > 0) progress.toFloat() / max else 0f
        val progressX = pLeft + drawWidth * ratio
        
        backgroundRect.set(pLeft, trackTop, pLeft + drawWidth, trackBottom)
        canvas.drawRoundRect(backgroundRect, cornerRadius, cornerRadius, backgroundPaint)
        
        if (progressX > pLeft) {
            if (waveAmplitudeMultiplier > 0.01f && ValueAnimator.areAnimatorsEnabled()) {
                drawWaveProgress(canvas, pLeft, progressX, centerY, trackTop, trackBottom)
            } else {
                progressRect.set(pLeft, trackTop, progressX, trackBottom)
                canvas.drawRoundRect(progressRect, cornerRadius, cornerRadius, progressPaint)
            }
        }
        canvas.drawCircle(progressX, centerY, thumbRadius, thumbPaint)
    }
    
    private fun drawWaveProgress(
        canvas: Canvas,
        startX: Float,
        endX: Float,
        centerY: Float,
        trackTop: Float,
        trackBottom: Float
    ) {
        progressPath.reset()
        
        val progressLength = endX - startX
        
        val minLength = waveLength * 0.8f
        val lengthRatio = (progressLength / minLength).coerceIn(0f, 1f)
        val progressLengthFactor = (sqrt(lengthRatio) * 0.7f + 0.3f).coerceIn(0.3f, 1f)
        
        val edgeRadius = (trackHeight / 2f).coerceAtMost(cornerRadius)
        
        progressPath.moveTo(startX + edgeRadius, trackBottom)
        
        progressPath.arcTo(
            startX, trackTop,
            startX + edgeRadius * 2, trackBottom,
            90f, 90f, false
        )
        
        val waveStartX = startX + edgeRadius
        val firstWaveY = calculateWaveY(waveStartX, waveStartX, endX, trackTop, progressLengthFactor)
        progressPath.quadTo(startX, trackTop, waveStartX, firstWaveY)
        
        drawSmoothWave(waveStartX, endX, trackTop, progressLengthFactor)
        
        progressPath.lineTo(endX, trackTop)
        progressPath.lineTo(endX, trackBottom)
        progressPath.close()
        
        canvas.drawPath(progressPath, progressPaint)
    }
    
    private fun calculateWaveY(
        x: Float,
        waveStartX: Float,
        waveEndX: Float,
        trackTop: Float,
        progressLengthFactor: Float
    ): Float {
        val totalDist = waveEndX - waveStartX
        if (totalDist <= 0) return trackTop
        
        val waveProgress = (x - waveStartX) / waveLength
        val sinValue = sin(waveProgress * 2 * PI.toFloat() + wavePhase)
        
        val normalizedWave = (sinValue + 1f) / 2f
        
        val distFromStart = x - waveStartX
        val distFromEnd = waveEndX - x
        val taperZone = waveLength * 0.4f
        
        val envelope = when {
            totalDist < taperZone * 2 -> {
                val t = distFromStart / totalDist
                4f * t * (1f - t)
            }
            distFromStart < taperZone -> {
                val t = distFromStart / taperZone
                t * t * (3f - 2f * t)
            }
            distFromEnd < taperZone -> {
                val t = distFromEnd / taperZone
                t * t * (3f - 2f * t)
            }
            else -> 1f
        }.coerceIn(0f, 1f)
        
        return trackTop - (normalizedWave * waveHeight * envelope * waveAmplitudeMultiplier * progressLengthFactor)
    }
    
    private fun drawSmoothWave(
        startX: Float,
        endX: Float,
        trackTop: Float,
        progressLengthFactor: Float
    ) {
        if (endX <= startX) return
        
        val step = (2f * density).coerceAtLeast(1f)
        val estimated = (((endX - startX) / step).toInt() + 3).coerceAtLeast(2)
        if (wavePointsX.size < estimated) {
            wavePointsX = FloatArray(estimated)
            wavePointsY = FloatArray(estimated)
        }

        var count = 0
        var x = startX
        while (x <= endX) {
            if (count >= wavePointsX.size) {
                wavePointsX = wavePointsX.copyOf(wavePointsX.size * 2)
                wavePointsY = wavePointsY.copyOf(wavePointsY.size * 2)
            }
            wavePointsX[count] = x
            wavePointsY[count] = calculateWaveY(x, startX, endX, trackTop, progressLengthFactor)
            count++
            x += step
        }

        if (count == 0 || wavePointsX[count - 1] < endX) {
            if (count >= wavePointsX.size) {
                wavePointsX = wavePointsX.copyOf(wavePointsX.size * 2)
                wavePointsY = wavePointsY.copyOf(wavePointsY.size * 2)
            }
            wavePointsX[count] = endX
            wavePointsY[count] = calculateWaveY(endX, startX, endX, trackTop, progressLengthFactor)
            count++
        }

        if (count < 2) {
            progressPath.lineTo(endX, trackTop)
            return
        }

        val tensionDiv3 = 0.5f / 3f
        for (i in 0 until count - 1) {
            val i0 = if (i > 0) i - 1 else i
            val i1 = i
            val i2 = i + 1
            val i3 = if (i + 2 < count) i + 2 else i + 1

            val cp1x = wavePointsX[i1] + (wavePointsX[i2] - wavePointsX[i0]) * tensionDiv3
            val cp1y = wavePointsY[i1] + (wavePointsY[i2] - wavePointsY[i0]) * tensionDiv3
            val cp2x = wavePointsX[i2] - (wavePointsX[i3] - wavePointsX[i1]) * tensionDiv3
            val cp2y = wavePointsY[i2] - (wavePointsY[i3] - wavePointsY[i1]) * tensionDiv3

            progressPath.cubicTo(cp1x, cp1y, cp2x, cp2y, wavePointsX[i2], wavePointsY[i2])
        }
    }

    
    fun setWaveformColor(color: Int) {
        progressPaint.color = color
        backgroundPaint.color = color
        backgroundPaint.alpha = 77
        invalidate()
    }
    
    fun setThumbColor(color: Int) {
        thumbPaint.color = color
        thumbPaint.clearShadowLayer()
        invalidate()
    }
    
    private class TransparentDrawable : Drawable() {
        override fun draw(canvas: Canvas) {}
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        override fun getOpacity(): Int = PixelFormat.TRANSPARENT
    }
}
