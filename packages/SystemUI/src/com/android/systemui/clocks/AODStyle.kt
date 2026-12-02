/*
 * Copyright (C) 2023-2024 the risingOS Android Project
 * Copyright (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.clocks

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.os.AsyncTask
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import android.widget.RelativeLayout
import com.android.settingslib.drawable.CircleFramedDrawable
import com.android.systemui.Dependency
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.tuner.TunerService

class AODStyle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : RelativeLayout(context, attrs), TunerService.Tunable {

    private val tunerService: TunerService = Dependency.get(TunerService::class.java)
    private val statusBarStateController: StatusBarStateController =
        Dependency.get(StatusBarStateController::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val random = java.util.Random()

    private var aodImageView: ImageView? = null
    private var imagePath: String? = null
    private var currImagePath: String? = null
    private var rawAodImageEnabled = false
    private var aodImageEnabled = false
    private var imageLoaded = false
    private var loadingImage = false
    private var customClockEnabled = false
    private var isDozing = false
    private var callbacksRegistered = false

    private var currentShiftX = 0
    private var currentShiftY = 0

    private fun canRunBurnInProtection(): Boolean =
        aodImageEnabled &&
            isDozing &&
            isAttachedToWindow &&
            visibility == View.VISIBLE &&
            aodImageView?.visibility == View.VISIBLE

    private val burnInProtectionRunnable = object : Runnable {
        override fun run() {
            if (!canRunBurnInProtection()) return
            currentShiftX =
                random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2) - BURN_IN_PROTECTION_MAX_SHIFT
            currentShiftY =
                random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2) - BURN_IN_PROTECTION_MAX_SHIFT
            aodImageView?.apply {
                translationX = currentShiftX.toFloat()
                translationY = currentShiftY.toFloat()
            }
            invalidate()
            handler.postDelayed(this, BURN_IN_PROTECTION_INTERVAL)
        }
    }

    private val statusBarStateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) {}

        override fun onDozingChanged(dozing: Boolean) {
            if (isDozing == dozing) return
            isDozing = dozing
            updateAodImageView()
            if (!isDozing) {
                stopBurnInProtection()
            }
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        aodImageView = findViewById(R.id.custom_aod_image_view)
        aodImageView?.visibility = View.GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (callbacksRegistered) return
        callbacksRegistered = true
        tunerService.addTunable(
            this,
            ClockStyle.CLOCK_STYLE_KEY,
            CUSTOM_AOD_IMAGE_URI_KEY,
            CUSTOM_AOD_IMAGE_ENABLED_KEY,
        )
        statusBarStateController.addCallback(statusBarStateListener)
        isDozing = statusBarStateController.isDozing
        updateAodImageView()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (callbacksRegistered) {
            statusBarStateController.removeCallback(statusBarStateListener)
            tunerService.removeTunable(this)
            callbacksRegistered = false
        }
        stopBurnInProtection()
        aodImageView?.apply {
            animate().cancel()
            setImageDrawable(null)
            visibility = View.GONE
        }
        imageLoaded = false
        loadingImage = false
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!canRunBurnInProtection()) {
            handler.removeCallbacks(burnInProtectionRunnable)
        } else {
            startBurnInProtection()
        }
    }

    override fun onTuningChanged(key: String?, newValue: String?) {
        when (key) {
            ClockStyle.CLOCK_STYLE_KEY -> {
                val clockStyle = TunerService.parseInteger(newValue, 0)
                customClockEnabled = clockStyle != 0
                recomputeAodImageEnabled()
            }
            CUSTOM_AOD_IMAGE_URI_KEY -> {
                imagePath = newValue
                val path = imagePath
                if (path != currImagePath) {
                    currImagePath = path
                    imageLoaded = false
                    loadingImage = false
                    if (aodImageEnabled) {
                        loadAodImage()
                    }
                }
            }
            CUSTOM_AOD_IMAGE_ENABLED_KEY -> {
                rawAodImageEnabled = TunerService.parseIntegerSwitch(newValue, false)
                recomputeAodImageEnabled()
            }
        }
    }

    private fun recomputeAodImageEnabled() {
        val enabled = rawAodImageEnabled && customClockEnabled
        if (aodImageEnabled != enabled) {
            aodImageEnabled = enabled
            if (!aodImageEnabled) {
                stopBurnInProtection()
            }
            updateAodImageView()
        }
    }

    private fun startBurnInProtection() {
        handler.removeCallbacks(burnInProtectionRunnable)
        if (!canRunBurnInProtection()) return
        handler.postDelayed(burnInProtectionRunnable, BURN_IN_PROTECTION_INTERVAL)
    }

    private fun stopBurnInProtection() {
        handler.removeCallbacks(burnInProtectionRunnable)
        aodImageView?.apply {
            translationX = 0f
            translationY = 0f
        }
    }

    private fun updateAodImageView() {
        val imageView = aodImageView
        if (imageView == null || !aodImageEnabled) {
            stopBurnInProtection()
            imageView?.animate()?.cancel()
            imageView?.visibility = View.GONE
            return
        }
        loadAodImage()
        imageView.animate().cancel()
        if (isDozing) {
            imageView.visibility = View.VISIBLE
            if (ValueAnimator.areAnimatorsEnabled()) {
                imageView.scaleX = 0f
                imageView.scaleY = 0f
                imageView.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(500)
                    .withEndAction { startBurnInProtection() }
                    .start()
            } else {
                imageView.scaleX = 1f
                imageView.scaleY = 1f
                startBurnInProtection()
            }
        } else {
            stopBurnInProtection()
            if (ValueAnimator.areAnimatorsEnabled() && imageView.visibility == View.VISIBLE) {
                imageView.animate()
                    .scaleX(0f)
                    .scaleY(0f)
                    .setDuration(250)
                    .withEndAction {
                        imageView.visibility = View.GONE
                    }
                    .start()
            } else {
                imageView.scaleX = 0f
                imageView.scaleY = 0f
                imageView.visibility = View.GONE
            }
        }
    }

    private fun loadAodImage() {
        val imageView = aodImageView ?: return
        if (!aodImageEnabled) return
        val path = currImagePath
        if (path.isNullOrEmpty() || imageLoaded || loadingImage) return

        loadingImage = true
        val targetSize = context.resources.getDimensionPixelSize(R.dimen.custom_aod_image_size)
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            var decoded: Bitmap? = null
            var scaled: Bitmap? = null
            var drawable: Drawable? = null
            try {
                decoded = BitmapFactory.decodeFile(path)
                if (decoded != null && targetSize > 0) {
                    scaled = Bitmap.createScaledBitmap(decoded, targetSize, targetSize, true)
                    drawable = CircleFramedDrawable(scaled, targetSize)
                }
            } catch (_: Exception) {
                drawable = null
            } finally {
                if (scaled != null && scaled !== decoded) {
                    scaled.recycle()
                }
                decoded?.recycle()
            }

            val finalDrawable = drawable
            handler.post {
                loadingImage = false
                if (!isAttachedToWindow || currImagePath != path || !aodImageEnabled) {
                    return@post
                }
                if (finalDrawable != null) {
                    imageView.setImageDrawable(finalDrawable)
                    imageLoaded = true
                    if (canRunBurnInProtection()) {
                        startBurnInProtection()
                    }
                } else {
                    imageLoaded = false
                    imageView.visibility = View.GONE
                    stopBurnInProtection()
                }
            }
        }
    }

    companion object {
        private const val CUSTOM_AOD_IMAGE_URI_KEY = "system:custom_aod_image_uri"
        private const val CUSTOM_AOD_IMAGE_ENABLED_KEY = "system:custom_aod_image_enabled"

        private const val BURN_IN_PROTECTION_INTERVAL = 60_000L
        private const val BURN_IN_PROTECTION_MAX_SHIFT = 4
    }
}
