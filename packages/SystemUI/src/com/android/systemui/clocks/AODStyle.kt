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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.RelativeLayout
import com.android.settingslib.drawable.CircleFramedDrawable
import com.android.systemui.Dependency
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.tuner.TunerService
import java.io.File
import kotlin.math.roundToInt

class AODStyle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : RelativeLayout(context, attrs), TunerService.Tunable {

    private val tunerService: TunerService = Dependency.get(TunerService::class.java)
    private val statusBarStateController: StatusBarStateController =
        Dependency.get(StatusBarStateController::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val imageHandler = Handler(Dependency.get(Dependency.BG_LOOPER))
    private val random = java.util.Random()

    private var aodImageView: ImageView? = null
    private var imagePath: String? = null
    private var loadingPath: String? = null
    private var failedPath: String? = null
    private var aodImageEnabled = false
    private var imageLoaded = false
    private var isDozing = false
    private var callbacksRegistered = false
    private var unlockReceiverRegistered = false
    private var loadGeneration = 0

    private fun canRunBurnInProtection(): Boolean =
        isAttachedToWindow &&
            isDozing &&
            aodImageEnabled &&
            imageLoaded &&
            visibility == View.VISIBLE &&
            aodImageView?.visibility == View.VISIBLE

    private val burnInProtectionRunnable = object : Runnable {
        override fun run() {
            if (!canRunBurnInProtection()) return
            aodImageView?.apply {
                translationX =
                    (random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2 + 1) -
                        BURN_IN_PROTECTION_MAX_SHIFT).toFloat()
                translationY =
                    (random.nextInt(BURN_IN_PROTECTION_MAX_SHIFT * 2 + 1) -
                        BURN_IN_PROTECTION_MAX_SHIFT).toFloat()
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
            loadAodImage()
            updateAodImageView()
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (Intent.ACTION_USER_UNLOCKED == intent.action) {
                failedPath = null
                loadAodImage()
            }
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        aodImageView = findViewById(R.id.custom_aod_image_view)
        aodImageView?.visibility = View.GONE
        visibility = View.GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (callbacksRegistered) return
        callbacksRegistered = true
        isDozing = statusBarStateController.isDozing
        statusBarStateController.addCallback(statusBarStateListener)
        try {
            context.registerReceiver(
                unlockReceiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                Context.RECEIVER_NOT_EXPORTED,
            )
            unlockReceiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register user unlock receiver", e)
            unlockReceiverRegistered = false
        }
        tunerService.addTunable(
            this,
            CUSTOM_AOD_IMAGE_URI_KEY,
            CUSTOM_AOD_IMAGE_ENABLED_KEY,
        )
        loadAodImage()
        updateAodImageView()
    }

    override fun onDetachedFromWindow() {
        if (callbacksRegistered) {
            statusBarStateController.removeCallback(statusBarStateListener)
            tunerService.removeTunable(this)
            callbacksRegistered = false
        }
        if (unlockReceiverRegistered) {
            try {
                context.unregisterReceiver(unlockReceiver)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister user unlock receiver", e)
            } finally {
                unlockReceiverRegistered = false
            }
        }
        loadGeneration++
        imageHandler.removeCallbacksAndMessages(null)
        handler.removeCallbacksAndMessages(null)
        stopBurnInProtection()
        loadingPath = null
        failedPath = null
        imageLoaded = false
        aodImageView?.apply {
            animate().cancel()
            setImageDrawable(null)
            visibility = View.GONE
        }
        visibility = View.GONE
        super.onDetachedFromWindow()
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
            CUSTOM_AOD_IMAGE_URI_KEY -> {
                val sanitized = newValue?.takeIf { it.isNotBlank() }
                if (sanitized == imagePath && imageLoaded) return
                imagePath = sanitized
                loadGeneration++
                loadingPath = null
                failedPath = null
                imageLoaded = false
                aodImageView?.setImageDrawable(null)
            }
            CUSTOM_AOD_IMAGE_ENABLED_KEY -> {
                aodImageEnabled = TunerService.parseIntegerSwitch(newValue, false)
            }
            else -> return
        }
        loadAodImage()
        updateAodImageView()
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
        val imageView = aodImageView ?: return
        val show = isAttachedToWindow && aodImageEnabled && isDozing && imageLoaded
        if (!show) {
            imageView.animate().cancel()
            imageView.scaleX = 0f
            imageView.scaleY = 0f
            imageView.visibility = View.GONE
            visibility = View.GONE
            stopBurnInProtection()
            return
        }
        val wasVisible = visibility == View.VISIBLE && imageView.visibility == View.VISIBLE
        visibility = View.VISIBLE
        imageView.visibility = View.VISIBLE
        if (!wasVisible) {
            imageView.animate().cancel()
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
        }
    }

    private fun loadAodImage() {
        val path = imagePath ?: return
        if (
            !isAttachedToWindow ||
                !aodImageEnabled ||
                imageLoaded ||
                loadingPath == path ||
                failedPath == path
        ) {
            return
        }
        loadingPath = path
        val generation = ++loadGeneration
        val targetSize = resources.getDimensionPixelSize(R.dimen.custom_aod_image_size)
        if (targetSize <= 0) {
            loadingPath = null
            return
        }
        imageHandler.post {
            val drawable = try {
                decodeAvatar(path, targetSize)
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "OOM loading AOD avatar", e)
                null
            } catch (e: Exception) {
                Log.w(TAG, "Could not load AOD avatar", e)
                null
            }
            handler.post result@{
                if (generation != loadGeneration || !isAttachedToWindow) return@result
                loadingPath = null
                failedPath = if (drawable == null) path else null
                imageLoaded = drawable != null
                aodImageView?.setImageDrawable(drawable)
                updateAodImageView()
            }
        }
    }

    private fun decodeAvatar(path: String, targetSize: Int): Drawable? {
        val maxDecodeDim = maxOf(targetSize * 2, 256).coerceAtMost(MAX_DECODE_DIMENSION)
        val bitmap = decodeBitmapSafely(path, maxDecodeDim) ?: return null
        try {
            val side = minOf(bitmap.width, bitmap.height)
            if (side <= 0) return null
            val square = Bitmap.createBitmap(
                bitmap,
                (bitmap.width - side) / 2,
                (bitmap.height - side) / 2,
                side,
                side,
            )
            try {
                return CircleFramedDrawable(square, targetSize)
            } finally {
                if (square !== bitmap && !square.isRecycled) {
                    square.recycle()
                }
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun decodeBitmapSafely(path: String, maxDimension: Int): Bitmap? {
        try {
            val uri = Uri.parse(path)
            val source = if (uri.scheme.isNullOrEmpty() || uri.scheme == "file") {
                val filePath = if (uri.scheme == "file") uri.path ?: path else path
                ImageDecoder.createSource(File(filePath))
            } else {
                ImageDecoder.createSource(context.contentResolver, uri)
            }
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val maxDim = maxOf(info.size.width, info.size.height)
                val scale = if (maxDim > maxDimension) {
                    maxDimension.toFloat() / maxDim
                } else {
                    1f
                }
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM decoding AOD avatar via ImageDecoder", e)
            return null
        } catch (e: Exception) {
            return decodeFileBounded(path, maxDimension)
        }
    }

    private fun decodeFileBounded(path: String, maxDimension: Int): Bitmap? {
        return try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, boundsOpts)
            val outW = boundsOpts.outWidth
            val outH = boundsOpts.outHeight
            if (outW <= 0 || outH <= 0) {
                return null
            }
            var sampleSize = 1
            while ((outW / sampleSize) > maxDimension || (outH / sampleSize) > maxDimension) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(path, decodeOpts)
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM decoding AOD avatar via BitmapFactory", e)
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode AOD avatar via BitmapFactory", e)
            null
        }
    }

    companion object {
        private const val TAG = "AODStyle"
        private const val CUSTOM_AOD_IMAGE_URI_KEY = "system:custom_aod_image_uri"
        private const val CUSTOM_AOD_IMAGE_ENABLED_KEY = "system:custom_aod_image_enabled"

        private const val MAX_DECODE_DIMENSION = 1024
        private const val BURN_IN_PROTECTION_INTERVAL = 60_000L
        private const val BURN_IN_PROTECTION_MAX_SHIFT = 4
    }
}
