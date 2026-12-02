/*
 * Copyright (C) 2025-2026 AxionOS Project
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

package com.android.systemui.charging

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.MathUtils
import android.view.Display
import android.view.View
import android.view.animation.PathInterpolator
import com.android.app.animation.Interpolators
import com.android.systemui.res.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReferenceArray

class AXRippleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val TAG = "AXRippleView"
        private const val DECODE_BITMAP_MAX_THREAD_POOL = 2
    }

    private val animator = ValueAnimator.ofInt(0, 40).apply {
        duration = 800L
        interpolator = Interpolators.LINEAR
    }

    private val darkOverlayAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 300L
        interpolator = PathInterpolator(0.4f, 0f, 0f, 1f)
    }

    private val darkOverlayReverseAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
        duration = 800L
        interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
    private var rippleAnimatorListener: Animator.AnimatorListener? = null
    private var rippleAnimatorUpdateListener: ValueAnimator.AnimatorUpdateListener? = null
    private var darkOverlayUpdateListener: ValueAnimator.AnimatorUpdateListener? = null
    private var darkOverlayReverseUpdateListener: ValueAnimator.AnimatorUpdateListener? = null

    private var currentAlpha = 0f
    private var currentIndex = 0
    private var images: AtomicReferenceArray<Bitmap?> = AtomicReferenceArray(0)
    private var glare: Bitmap? = null
    private var activeFrameResIds: IntArray = IntArray(0)
    private var executorService: ExecutorService? = null
    private var activeAnimatorSet: AnimatorSet? = null
    private val drawRect = RectF()
    private val glarePaint = Paint()

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
    }

    fun preloadRes() {
        releaseRes()
        val ta = resources.obtainTypedArray(R.array.config_chargingAnimFrames)
        val frameCount = ta.length()
        activeFrameResIds = IntArray(frameCount) { ta.getResourceId(it, 0) }
        ta.recycle()

        animator.setIntValues(0, (frameCount - 1).coerceAtLeast(0))

        images = AtomicReferenceArray(frameCount)
        startLoadExecutor()

        val glareTa = resources.obtainTypedArray(R.array.config_chargingAnimGlare)
        val glareResId = if (glareTa.length() > 0) glareTa.getResourceId(0, 0) else 0
        glareTa.recycle()
        glare = if (glareResId != 0) BitmapFactory.decodeResource(resources, glareResId) else null
    }

    private fun releaseRes() {
        executorService?.shutdownNow()
        executorService = null
        val len = images.length()
        for (i in 0 until len) {
            images.set(i, null)
        }
        images = AtomicReferenceArray(0)
        glare = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        activeAnimatorSet?.cancel()
        activeAnimatorSet = null
        animator.cancel()
        darkOverlayAnimator.cancel()
        darkOverlayReverseAnimator.cancel()
        releaseRes()
    }

    fun startRipple(onAnimationEnd: Runnable? = null) {
        if (animator.isRunning) return

        rippleAnimatorUpdateListener?.let(animator::removeUpdateListener)
        rippleAnimatorListener?.let(animator::removeListener)
        darkOverlayUpdateListener?.let(darkOverlayAnimator::removeUpdateListener)
        darkOverlayReverseUpdateListener?.let(darkOverlayReverseAnimator::removeUpdateListener)

        val updateListener = ValueAnimator.AnimatorUpdateListener {
            currentIndex = it.animatedValue as Int
            invalidate()
            val prev = currentIndex - 2
            if (prev >= 0 && prev < images.length()) {
                images.set(prev, null)
            }
        }
        animator.addUpdateListener(updateListener)

        val endListener = object : AnimatorListenerAdapter() {
            private var callbackInvoked = false

            private fun runOnAnimationFinished() {
                if (callbackInvoked) {
                    return
                }
                callbackInvoked = true
                onAnimationEnd?.run()
                releaseRes()
            }

            override fun onAnimationEnd(animation: Animator) {
                runOnAnimationFinished()
            }

            override fun onAnimationCancel(animation: Animator) {
                runOnAnimationFinished()
            }
        }
        animator.addListener(endListener)

        val alphaUpdateListener = ValueAnimator.AnimatorUpdateListener {
            currentAlpha = it.animatedValue as Float
            invalidate()
        }

        darkOverlayAnimator.addUpdateListener(alphaUpdateListener)
        darkOverlayReverseAnimator.addUpdateListener(alphaUpdateListener)
        rippleAnimatorUpdateListener = updateListener
        rippleAnimatorListener = endListener
        darkOverlayUpdateListener = alphaUpdateListener
        darkOverlayReverseUpdateListener = alphaUpdateListener

        currentIndex = 0
        currentAlpha = 0f

        activeAnimatorSet?.cancel()
        activeAnimatorSet = AnimatorSet().apply {
            playSequentially(
                darkOverlayAnimator,
                AnimatorSet().apply { playTogether(animator, darkOverlayReverseAnimator) }
            )
            start()
        }
    }

    fun rippleInProgress(): Boolean = animator.isRunning

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val min = MathUtils.min(width, height).toFloat()
        val max = MathUtils.max(width, height).toFloat()

        val activeDisplay: Display? = display ?: context.display
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            canvas.rotate(-90f, min / 2, min / 2)
            activeDisplay?.rotation?.takeIf { it == 3 }?.let {
                canvas.scale(1f, -1f, height / 2f, width / 2f)
            }
        }

        canvas.drawARGB((currentAlpha * (255 * 0.2f)).toInt(), 0, 0, 0)

        if (currentIndex in 0 until images.length()) {
            images.get(currentIndex)?.let { bitmap ->
                if (!bitmap.isRecycled && bitmap.width > 0) {
                    val scale = min / bitmap.width
                    val destH = bitmap.height * scale
                    val destTop = (max - destH) / 2f
                    drawRect.set(0f, destTop, min, destTop + destH)
                    canvas.drawBitmap(bitmap, null, drawRect, null)
                }
            }
        }

        glare?.takeIf { !it.isRecycled }?.let { bmp ->
            glarePaint.alpha = (currentAlpha * 255).toInt().coerceIn(0, 255)
            canvas.drawBitmap(
                bmp,
                (min - bmp.width) / 2,
                max - (bmp.height / 2),
                glarePaint
            )
        }
    }

    private fun startLoadExecutor() {
        if (executorService != null) return
        val targetImages = images
        executorService = Executors.newFixedThreadPool(DECODE_BITMAP_MAX_THREAD_POOL) { r ->
            Thread(r, "AXRippleDecode").apply { isDaemon = true }
        }
        activeFrameResIds.indices.forEach { i ->
            executorService?.execute(DecodeBitmapTask(targetImages, resources, i, activeFrameResIds[i]))
        }
    }

    private class DecodeBitmapTask(
        private val images: AtomicReferenceArray<Bitmap?>,
        private val resources: Resources,
        private val index: Int,
        private val resId: Int
    ) : Runnable {

        override fun run() {
            if (Thread.currentThread().isInterrupted) return
            try {
                if (resId != 0 && index < images.length()) {
                    resources.openRawResource(resId).use { stream ->
                        if (!Thread.currentThread().isInterrupted) {
                            images.set(index, BitmapFactory.decodeStream(stream))
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }
}
