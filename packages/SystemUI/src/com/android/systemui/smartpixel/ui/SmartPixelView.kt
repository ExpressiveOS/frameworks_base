/*
 * Copyright (C) 2025-2026 AxionOS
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

package com.android.systemui.smartpixel.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.PowerManager
import android.view.View

class SmartPixelView(context: Context) : View(context) {

    companion object {
        private const val SHIFT_INTERVAL_MS = 60_000L
        private const val TILE_MOD = 8
    }

    private val patternPaint = Paint()
    private val shaderMatrix = Matrix()
    private var patternShader: BitmapShader? = null
    private var patternBitmap: Bitmap? = null
    private var shiftStep = 0
    private var aggregatedVisible = false

    private val powerManager = context.getSystemService(PowerManager::class.java)

    private val shiftRunnable = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || !aggregatedVisible || patternShader == null) return
            if (powerManager?.isInteractive == true) {
                shiftStep = (shiftStep + 1) % (TILE_MOD * TILE_MOD)
                val dx = (shiftStep % TILE_MOD).toFloat()
                val dy = ((shiftStep / TILE_MOD) % TILE_MOD).toFloat()
                shaderMatrix.setTranslate(dx, dy)
                patternShader?.setLocalMatrix(shaderMatrix)
                invalidate()
            }
            postDelayed(this, SHIFT_INTERVAL_MS)
        }
    }

    fun updatePattern(bitmap: Bitmap) {
        val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        val dx = (shiftStep % TILE_MOD).toFloat()
        val dy = ((shiftStep / TILE_MOD) % TILE_MOD).toFloat()
        shaderMatrix.setTranslate(dx, dy)
        shader.setLocalMatrix(shaderMatrix)
        patternPaint.shader = shader
        patternShader = shader
        // Do not manually recycle old bitmap while RenderThread may still reference it
        patternBitmap = bitmap
        invalidate()
        scheduleShiftIfNeeded()
    }

    private fun scheduleShiftIfNeeded() {
        removeCallbacks(shiftRunnable)
        if (isAttachedToWindow && aggregatedVisible && patternShader != null) {
            postDelayed(shiftRunnable, SHIFT_INTERVAL_MS)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (patternBitmap == null) return
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), patternPaint)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        scheduleShiftIfNeeded()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleShiftIfNeeded()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(shiftRunnable)
        patternPaint.shader = null
        patternShader = null
        patternBitmap = null
        super.onDetachedFromWindow()
    }
}
