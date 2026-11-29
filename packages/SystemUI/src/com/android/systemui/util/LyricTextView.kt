/*
 * Copyright (C) 2020 The exTHmUI Open Source Project
 *               2022 Project Kaleidoscope
 *               2025-2026 RisingOS (revived) Android Project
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

package com.android.systemui.util

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.icu.text.Bidi
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max

class LyricTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0,
) : TextView(context, attrs, defStyleAttr, defStyleRes) {

    private var stopped = true
    private var textWidth = 0f
    private var scrollSpeed = DEFAULT_SCROLL_SPEED
    private var offset = 0f
    private var offsetInitialized = false
    private var text: String? = null
    private var textRtl = false
    private var lastFrameTimeMs = 0L

    private val startScrollRunnable = Runnable { startScroll() }
    private val invalidateRunnable = Runnable { invalidate() }

    override fun onDetachedFromWindow() {
        stopScroll()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            removeCallbacks(startScrollRunnable)
            removeCallbacks(invalidateRunnable)
            lastFrameTimeMs = 0L
        } else if (!stopped && ValueAnimator.areAnimatorsEnabled()) {
            lastFrameTimeMs = SystemClock.uptimeMillis()
            scheduleNextFrame()
        }
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        stopScroll()
        if (text != null) {
            this.text = text.toString()
            textRtl = Bidi.getBaseDirection(this.text) == Bidi.RTL
            if (textRtl) {
                paint.textAlign = Paint.Align.RIGHT
                offsetInitialized = false
            } else {
                paint.textAlign = Paint.Align.LEFT
                if (View.LAYOUT_DIRECTION_RTL == layoutDirection) {
                    offsetInitialized = false
                } else {
                    offset = 0f
                    offsetInitialized = true
                }
            }
            textWidth = paint.measureText(this.text)
            postInvalidate()
            if (ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow) {
                postDelayed(startScrollRunnable, START_SCROLL_DELAY)
            }
        } else {
            this.text = null
        }
    }

    override fun setTextColor(color: Int) {
        super.setTextColor(color)
        paint.color = color
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val viewRtl = View.LAYOUT_DIRECTION_RTL == layoutDirection
        if (!offsetInitialized) {
            offset = if (textRtl) {
                width.toFloat()
            } else if (viewRtl) {
                max(0f, width - textWidth)
            } else {
                0f
            }
            offsetInitialized = true
        }
        val currentText = text
        if (currentText != null) {
            val y = height / 2.0f + abs(paint.ascent() + paint.descent()) / 2f
            canvas.drawText(currentText, offset, y, paint)
        }
        if (!stopped) {
            if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow || !isShown) {
                stopScroll()
                return
            }
            val now = SystemClock.uptimeMillis()
            val dtSec = if (lastFrameTimeMs > 0L) {
                ((now - lastFrameTimeMs).coerceIn(1L, MAX_FRAME_DELTA_MS)) / 1000f
            } else {
                0f
            }
            lastFrameTimeMs = now
            val stepPx = scrollSpeed * DP_PER_SEC_PER_SPEED_UNIT * resources.displayMetrics.density * dtSec
            if (!textRtl) {
                if (width - offset + stepPx >= textWidth) {
                    offset = if (width > textWidth && !viewRtl) 0f else width - textWidth
                    stopScroll()
                } else {
                    offset -= stepPx
                    scheduleNextFrame()
                }
            } else {
                if (offset + stepPx >= textWidth) {
                    offset = max(width.toFloat(), textWidth)
                    stopScroll()
                } else {
                    offset += stepPx
                    scheduleNextFrame()
                }
            }
        }
    }

    private fun scheduleNextFrame() {
        removeCallbacks(invalidateRunnable)
        postOnAnimation(invalidateRunnable)
    }

    fun startScroll() {
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow || !isShown) {
            stopScroll()
            return
        }
        if (textWidth <= width) {
            stopScroll()
            return
        }
        stopped = false
        lastFrameTimeMs = SystemClock.uptimeMillis()
        scheduleNextFrame()
    }

    fun stopScroll() {
        stopped = true
        lastFrameTimeMs = 0L
        removeCallbacks(startScrollRunnable)
        removeCallbacks(invalidateRunnable)
        postInvalidate()
    }

    fun setScrollSpeed(scrollSpeed: Int) {
        this.scrollSpeed = max(1, scrollSpeed)
    }

    companion object {
        private const val DEFAULT_SCROLL_SPEED = 4
        private const val DP_PER_SEC_PER_SPEED_UNIT = 15f
        private const val START_SCROLL_DELAY = 500L
        private const val MAX_FRAME_DELTA_MS = 100L
    }
}
