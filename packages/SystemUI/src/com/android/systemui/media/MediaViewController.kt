/*
 * Copyright (C) 2025 The AxionAOSP Project
 * Copyright (C) 2025 Lunaris Project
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
package com.android.systemui.media

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import androidx.annotation.VisibleForTesting
import com.android.internal.graphics.ColorUtils
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.media.MediaScrimState.STATE_SCRIM_HIDDEN
import com.android.systemui.media.MediaScrimState.STATE_SCRIM_VISIBLE
import com.android.systemui.util.ScrimUtils

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.*
import javax.inject.Inject

enum class MediaScrimState {
    STATE_SCRIM_VISIBLE,
    STATE_SCRIM_HIDDEN
}

@SysUISingleton
class MediaViewController @Inject constructor(
    private val context: Context
) : MediaSessionManager.MediaDataListener, ScrimUtils.ScrimEventListener {

    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var scrimState = STATE_SCRIM_HIDDEN

    private var listening = false
    @Volatile private var featureEnabled = false
    @Volatile private var statusBarAboveArt = false

    /** Invoked on the main thread when "status bar above media art" changes. */
    var onStatusBarAboveArtChanged: ((Boolean) -> Unit)? = null
    @Volatile private var aodEnabled = false
    @Volatile private var artworkDrawable: Drawable? = null
    @Volatile private var hasSessionArtwork = false
    @Volatile private var isMediaPlaying = false
    @Volatile private var lastPlaybackState = PlaybackState.STATE_NONE
    @Volatile private var bouncerShowing = false
    @Volatile private var keyguardGoingAway = false
    @Volatile private var keyguardFadingAway = false
    // 1f = bouncer fully hidden, 0f = bouncer fully showing
    private var bouncerExpansion = 1f
    private val keyguardDismissing: Boolean
        get() = keyguardGoingAway || keyguardFadingAway
    @Volatile private var isGlanceableHubShowing = false

    @Volatile private var mediaFilter = 0
    @Volatile private var mediaFadeLevel = 40
    @Volatile private var mediaBlurLevel = 90
    @Volatile private var pixelSize = 20
    @Volatile private var aodDimLevel = 35
    @Volatile private var mediaArtStyle = STYLE_FULLSCREEN

    @Volatile private var expandedMusicOpen = false
    @Volatile private var floatingCoverUserCollapsed = false
    @Volatile private var activeMediaTransport: FloatingMediaTransport? = null

    internal interface FloatingMediaTransport {
        fun play()
        fun pause()
        fun skipToPrevious()
        fun skipToNext()
        fun seekTo(positionMs: Long)
    }

    data class FloatingPlayerState(
        val title: String = "",
        val artist: String = "",
        val deviceName: String? = null,
        val isPlaying: Boolean = false,
        val durationMs: Long = 0L,
        val positionMs: Long = 0L,
        val canShowSeekbar: Boolean = false,
        val canSeek: Boolean = false,
        val canSkipPrevious: Boolean = true,
        val canSkipNext: Boolean = true,
        val accentColor: Int? = null,
    )

    private val _floatingCoverEnabled = MutableStateFlow(false)
    val floatingCoverEnabled: StateFlow<Boolean> = _floatingCoverEnabled.asStateFlow()

    private val _floatingCoverExpanded = MutableStateFlow(false)
    val floatingCoverExpanded: StateFlow<Boolean> = _floatingCoverExpanded.asStateFlow()

    private val _floatingCoverArtwork = MutableStateFlow<Bitmap?>(null)
    val floatingCoverArtwork: StateFlow<Bitmap?> = _floatingCoverArtwork.asStateFlow()

    private val _floatingPlayerState = MutableStateFlow<FloatingPlayerState?>(null)
    val floatingPlayerState: StateFlow<FloatingPlayerState?> = _floatingPlayerState.asStateFlow()

    private val EXPANDED_MUSIC_BLUR_LEVEL = 120
    private val EXPANDED_MUSIC_FADE_LEVEL = 50
    private val EXPANDED_MUSIC_FILTER = 1

    private val settingsObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            updateSettings()
        }
    }

    private val mediaScrim = ImageView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private var mediaArtJob: Job? = null
    @Volatile private var isAlbumArtVisible = false
    @Volatile private var dismissingKeyguard = false
    private var retryRunnable: Runnable? = null
    private var coalesceJob: Job? = null
    
    private var showDelayJob: Job? = null
    private var hideDelayJob: Job? = null
    
    private val MEDIA_SHOW_DELAY_MS = 200L
    private val MEDIA_HIDE_DELAY_MS = 100L

    private val sharedTypedValue = TypedValue()
    private val grayscaleMatrix = ColorMatrix().apply { setSaturation(0f) }

    init {
        INSTANCE = this
        val uris = arrayOf(
            Settings.System.LS_MEDIA_ART_ENABLED,
            Settings.System.LS_MEDIA_ART_AOD_ENABLED,
            Settings.System.LS_MEDIA_ART_FILTER,
            Settings.System.LS_MEDIA_ART_FADE_LEVEL,
            Settings.System.LS_MEDIA_ART_BLUR_LEVEL,
            Settings.System.LS_MEDIA_ART_PIXEL_SIZE,
            Settings.System.LS_MEDIA_ART_AOD_DIM_LEVEL,
            Settings.System.LS_MEDIA_ART_STATUS_BAR_ABOVE,
            Settings.System.LS_MEDIA_ART_STYLE
        )
        for (key in uris) {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(key),
                false,
                settingsObserver,
                UserHandle.USER_ALL
            )
        }

        updateSettings()
    }

    private fun updateSettings() {
        featureEnabled = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_ENABLED,
            0,
            UserHandle.USER_CURRENT
        ) == 1

        aodEnabled = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_AOD_ENABLED,
            0,
            UserHandle.USER_CURRENT
        ) == 1

        mediaFilter = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_FILTER,
            1,
            UserHandle.USER_CURRENT
        )

        mediaFadeLevel = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_FADE_LEVEL,
            40,
            UserHandle.USER_CURRENT
        )

        mediaBlurLevel = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_BLUR_LEVEL,
            90,
            UserHandle.USER_CURRENT
        ).coerceIn(0, 200)

        pixelSize = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_PIXEL_SIZE,
            20,
            UserHandle.USER_CURRENT
        ).coerceIn(5, 50)

        aodDimLevel = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_AOD_DIM_LEVEL,
            35,
            UserHandle.USER_CURRENT
        ).coerceIn(0, 100)

        val above = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_STATUS_BAR_ABOVE,
            0,
            UserHandle.USER_CURRENT
        ) == 1
        if (above != statusBarAboveArt) {
            statusBarAboveArt = above
            onStatusBarAboveArtChanged?.invoke(above)
        }

        mediaArtStyle = Settings.System.getIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_STYLE,
            STYLE_FULLSCREEN,
            UserHandle.USER_CURRENT
        )
        val floatingEnabled = featureEnabled && mediaArtStyle == STYLE_FLOATING_CARD
        _floatingCoverEnabled.value = floatingEnabled
        if (!floatingEnabled && _floatingCoverExpanded.value) {
            collapseFloatingCover(byUser = false)
        } else if (floatingEnabled) {
            floatingCoverUserCollapsed = false
            maybeAutoExpandFloatingCover()
        }

        if ((!featureEnabled && !expandedMusicOpen) ||
            (mediaArtStyle == STYLE_FLOATING_CARD && !expandedMusicOpen)
        ) {
            cleanupResources(false)
        }

        refreshListening()
    }

    private fun refreshListening() {
        val shouldListen = featureEnabled || expandedMusicOpen
        if (shouldListen && !listening) {
            MediaSessionManager.get().addListener(this)
            ScrimUtils.get().addListener(this)
            listening = true
        } else if (!shouldListen && listening) {
            MediaSessionManager.get().removeListener(this)
            ScrimUtils.get().removeListener(this)
            listening = false
        }
    }

    private fun isDozing(): Boolean = ScrimUtils.get().isDozing()
    private fun isPulsing(): Boolean = ScrimUtils.get().isPulsing()

    private val effectiveMediaFilter: Int
        get() = if (expandedMusicOpen) EXPANDED_MUSIC_FILTER else mediaFilter

    private val effectiveMediaBlurLevel: Int
        get() = if (expandedMusicOpen) EXPANDED_MUSIC_BLUR_LEVEL else mediaBlurLevel

    private val effectiveMediaFadeLevel: Int
        get() = if (expandedMusicOpen) EXPANDED_MUSIC_FADE_LEVEL else mediaFadeLevel

    private fun setupMediaFilter() {
        if ((isDozing() || isPulsing()) && aodEnabled) {
            val grayscaleEffect = RenderEffect.createColorFilterEffect(
                ColorMatrixColorFilter(grayscaleMatrix)
            )
            mediaScrim.setRenderEffect(grayscaleEffect)
            mediaScrim.colorFilter = null
            return
        }

        val effect = when (effectiveMediaFilter) {
            1 -> RenderEffect.createBlurEffect(
                effectiveMediaBlurLevel.toFloat(),
                effectiveMediaBlurLevel.toFloat(),
                Shader.TileMode.MIRROR
            )
            2 -> {
                val grayMatrix = ColorMatrix().apply { setSaturation(0f) }
                RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(grayMatrix))
            }
            3 -> {
                val sepiaMatrix = ColorMatrix().apply { setSaturation(0f) }
                val sepia = floatArrayOf(
                    1f, 0f, 0f, 0f, 30f,
                    0f, 1f, 0f, 0f, 20f,
                    0f, 0f, 1f, 0f, -10f,
                    0f, 0f, 0f, 1f, 0f
                )
                sepiaMatrix.postConcat(ColorMatrix(sepia))
                RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(sepiaMatrix))
            }
            4 -> null
            5 -> {
                val invertMatrix = floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
                RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix(invertMatrix)))
            }
            6 -> {
                val grayMatrix = ColorMatrix().apply { setSaturation(0f) }
                val grayscaleEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(grayMatrix))
                val blurEffect = RenderEffect.createBlurEffect(
                    effectiveMediaBlurLevel.toFloat(),
                    effectiveMediaBlurLevel.toFloat(),
                    Shader.TileMode.MIRROR
                )
                RenderEffect.createChainEffect(blurEffect, grayscaleEffect)
            }
            7 -> null
            else -> null
        }

        mediaScrim.setRenderEffect(effect)
        if (effectiveMediaFilter == 4) {
            context.theme.resolveAttribute(android.R.attr.colorAccent, sharedTypedValue, true)
            val accent = sharedTypedValue.data
            mediaScrim.colorFilter = PorterDuffColorFilter(
                Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent)),
                PorterDuff.Mode.SRC_ATOP
            )
        } else {
            mediaScrim.colorFilter = null
        }
    }

    private fun shouldShowMediaArt(): Boolean {
        if (!featureEnabled && !expandedMusicOpen) return false
        if (mediaArtStyle == STYLE_FLOATING_CARD && !expandedMusicOpen) return false

        val dozing = isDozing()
        val pulsing = isPulsing()

        if ((dozing || pulsing) && !aodEnabled && !expandedMusicOpen) return false
        
        if (artworkDrawable == null) return false
        val isPortrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val isKeyguard = ScrimUtils.get().isKeyguardShowing()
        val isCollapsed = ScrimUtils.get().isPanelFullyCollapsed()
        if (isGlanceableHubShowing) return false
        if (!isPortrait || !isKeyguard || !isCollapsed) return false
        if (!isMediaPlaying && !_floatingCoverExpanded.value) return false
        // The bouncer is intentionally not checked here: while it is being swiped in, the art
        // follows the swipe through bouncerExpansion instead of being torn down.
        if (keyguardDismissing) return false
        return true
    }

    private fun cancelScrimAnim() {
        mediaScrim.animate().setListener(null).cancel()
    }

    private fun showMediaArt() {
        if (isAlbumArtVisible && scrimState == STATE_SCRIM_VISIBLE) {
            updateAodAlpha()
            return
        }

        dismissingKeyguard = false
        cancelScrimAnim()
        updateMediaArt()
        setupMediaFilter()
        
        val targetAlpha = getTargetAlpha()
        
        mediaScrim.apply {
            alpha = 0f
            visibility = View.VISIBLE
            scrimState = STATE_SCRIM_VISIBLE
            animate()
                .alpha(targetAlpha)
                .setDuration(300)
                .setListener(null)
                .start()
        }
        isAlbumArtVisible = true
    }

    private fun getTargetAlpha(): Float {
        val base = if ((isDozing() || isPulsing()) && aodEnabled) {
            aodDimLevel / 100f
        } else {
            1f
        }
        return base * bouncerExpansion
    }

    private fun applyBouncerAlpha() {
        if (scrimState != STATE_SCRIM_VISIBLE || dismissingKeyguard) return
        cancelScrimAnim()
        mediaScrim.alpha = getTargetAlpha()
    }

    private fun updateAodAlpha() {
        if (scrimState != STATE_SCRIM_VISIBLE) return
        
        dismissingKeyguard = false
        val targetAlpha = getTargetAlpha()
        
        cancelScrimAnim()
        setupMediaFilter()
        mediaScrim.animate()
            .alpha(targetAlpha)
            .setDuration(300)
            .setListener(null)
            .start()
    }

    private fun updateMediaArt() {
        coalesceJob?.cancel()
        coalesceJob = coroutineScope.launch {
            delay(40)
            mediaArtJob?.cancel()
            mediaArtJob = launch(Dispatchers.Default) {
                val drawable = try {
                    processArtwork()
                } catch (t: Throwable) {
                    Log.w(TAG, "processArtwork failed", t)
                    LayerDrawable(arrayOf())
                }
                withContext(Dispatchers.Main) {
                    mediaScrim.setImageDrawable(null)
                    mediaScrim.setImageDrawable(drawable)
                }
            }
        }
    }

    private suspend fun processArtwork(): LayerDrawable = withContext(Dispatchers.Default) {
        if (!featureEnabled && !expandedMusicOpen) return@withContext LayerDrawable(arrayOf())
        val drawable = artworkDrawable ?: return@withContext LayerDrawable(arrayOf())

        val sharedOriginal = (drawable as? BitmapDrawable)?.bitmap
        val bitmap = drawableToBitmap(drawable)
        val resizedBitmap = getResizedBitmap(bitmap)
        if (resizedBitmap !== bitmap && bitmap !== sharedOriginal && !bitmap.isRecycled) {
            bitmap.recycle()
        }

        val processedBitmap = if (effectiveMediaFilter == 7) {
            applyPixelation(resizedBitmap, canRecycleSource = resizedBitmap !== sharedOriginal)
        } else {
            resizedBitmap
        }

        val bitmapDrawable = BitmapDrawable(context.resources, processedBitmap).apply {
            alpha = 255
        }

        val effectiveFadeLevel = if ((isDozing() || isPulsing()) && aodEnabled && !expandedMusicOpen) {
            min(effectiveMediaFadeLevel + 15, 100)
        } else {
            effectiveMediaFadeLevel
        }

        val fadeColor = ColorUtils.blendARGB(
            Color.TRANSPARENT,
            Color.BLACK,
            effectiveFadeLevel / 100f
        )

        val overlay = ColorDrawable(fadeColor)

        val layers = arrayOf<Drawable>(bitmapDrawable, overlay)
        return@withContext LayerDrawable(layers).apply {
            setBounds(0, 0, processedBitmap.width, processedBitmap.height)
            setLayerInset(1, 0, 0, 0, 0)
        }
    }

    private fun applyPixelation(source: Bitmap, canRecycleSource: Boolean): Bitmap {
        val readable = if (source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: source
        } else {
            source
        }
        val width = readable.width
        val height = readable.height
        val step = pixelSize.coerceAtLeast(1)
        val config = readable.config?.takeUnless { it == Bitmap.Config.HARDWARE }
            ?: Bitmap.Config.ARGB_8888
        val pixelated = Bitmap.createBitmap(width, height, config)
        val canvas = Canvas(pixelated)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = false
        }

        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val blockWidth = min(step, width - x)
                val blockHeight = min(step, height - y)

                val sampleX = x + blockWidth / 2
                val sampleY = y + blockHeight / 2
                val color = readable.getPixel(
                    min(sampleX, width - 1),
                    min(sampleY, height - 1)
                )

                paint.color = color
                canvas.drawRect(
                    x.toFloat(),
                    y.toFloat(),
                    (x + blockWidth).toFloat(),
                    (y + blockHeight).toFloat(),
                    paint
                )

                x += step
            }
            y += step
        }

        if (readable !== source && !readable.isRecycled) {
            readable.recycle()
        }
        if (canRecycleSource && source !== pixelated && !source.isRecycled) {
            source.recycle()
        }

        return pixelated
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable) {
            drawable.bitmap?.let { return it }
        }

        val w = max(1, drawable.intrinsicWidth)
        val h = max(1, drawable.intrinsicHeight)

        val cfg = if (drawable.opacity == PixelFormat.OPAQUE) {
            Bitmap.Config.RGB_565
        } else {
            Bitmap.Config.ARGB_8888
        }
        val bitmap = Bitmap.createBitmap(w, h, cfg)
        val canvas = Canvas(bitmap)
        val oldBounds = Rect(drawable.bounds)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        drawable.setBounds(oldBounds)
        return bitmap
    }

    @VisibleForTesting
    fun computeCenterCropSrcRect(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
    ): Rect {
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
            return Rect(0, 0, max(1, srcWidth), max(1, srcHeight))
        }
        val srcAspect = srcWidth.toFloat() / srcHeight.toFloat()
        val dstAspect = dstWidth.toFloat() / dstHeight.toFloat()
        return if (srcAspect > dstAspect) {
            val cropW = (srcHeight * dstAspect).roundToInt().coerceIn(1, srcWidth)
            val left = (srcWidth - cropW) / 2
            Rect(left, 0, left + cropW, srcHeight)
        } else {
            val cropH = (srcWidth / dstAspect).roundToInt().coerceIn(1, srcHeight)
            val top = (srcHeight - cropH) / 2
            Rect(0, top, srcWidth, top + cropH)
        }
    }

    @VisibleForTesting
    fun resizeAndCropArtwork(bitmap: Bitmap, dstWidth: Int, dstHeight: Int): Bitmap {
        val targetW = dstWidth.coerceAtLeast(1)
        val targetH = dstHeight.coerceAtLeast(1)
        val softwareSource =
            if (bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
            } else {
                bitmap
            }
        val srcRect =
            computeCenterCropSrcRect(softwareSource.width, softwareSource.height, targetW, targetH)
        val output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(softwareSource, srcRect, Rect(0, 0, targetW, targetH), paint)
        if (softwareSource !== bitmap && !softwareSource.isRecycled) {
            softwareSource.recycle()
        }
        return output
    }

    private fun getResizedBitmap(bitmap: Bitmap): Bitmap {
        val displayBounds = context.getSystemService(WindowManager::class.java)
            .currentWindowMetrics.bounds
        return resizeAndCropArtwork(bitmap, displayBounds.width(), displayBounds.height())
    }

    private fun clearResources() {
        mediaScrim.setImageDrawable(null)
        mediaScrim.setRenderEffect(null)
        mediaScrim.colorFilter = null
        mediaScrim.visibility = View.GONE
        scrimState = STATE_SCRIM_HIDDEN
        isAlbumArtVisible = false
        dismissingKeyguard = false
    }

    fun cleanupResources(animate: Boolean) {
        showDelayJob?.cancel()
        hideDelayJob?.cancel()
        coalesceJob?.cancel()

        retryRunnable?.let { mediaScrim.removeCallbacks(it) }
        retryRunnable = null
        mediaArtJob?.cancel()
        cancelScrimAnim()
        
        if (!animate) {
            dismissingKeyguard = false
            clearResources()
            return
        }
        
        dismissingKeyguard = true
        mediaScrim.animate()
            .alpha(0f)
            .setDuration(100)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    clearResources()
                }
            })
            .start()
    }

    override fun onAlbumArtChanged(drawable: Drawable?) {
        if (artworkDrawable === drawable) return
        coroutineScope.launch {
            val hadSessionArtwork = hasSessionArtwork
            hasSessionArtwork = drawable != null
            if (drawable == null && !hadSessionArtwork && _floatingCoverExpanded.value) {
                updateMediaState()
                return@launch
            }
            artworkDrawable = drawable
            _floatingCoverArtwork.value = drawable?.let { extractFloatingArtworkBitmap(it) }
            if (drawable == null && _floatingCoverExpanded.value) {
                collapseFloatingCover(byUser = false)
            } else if (drawable != null) {
                maybeAutoExpandFloatingCover()
            }
            if (scrimState == STATE_SCRIM_VISIBLE) {
                updateMediaArt()
            }
            updateMediaState()
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        val wasActive = lastPlaybackState == PlaybackState.STATE_PLAYING ||
            lastPlaybackState == PlaybackState.STATE_PAUSED ||
            lastPlaybackState == PlaybackState.STATE_BUFFERING
        lastPlaybackState = state
        isMediaPlaying = state == PlaybackState.STATE_PLAYING
        if (wasActive || state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_PAUSED) {
            _floatingPlayerState.value?.let { current ->
                if (current.isPlaying != isMediaPlaying) {
                    _floatingPlayerState.value = current.copy(isPlaying = isMediaPlaying)
                }
            }
        }
        val keepPausedFloatingArt =
            _floatingCoverEnabled.value && state == PlaybackState.STATE_PAUSED
        coroutineScope.launch {
            if (!isMediaPlaying && !keepPausedFloatingArt) {
                if (wasActive || !_floatingCoverExpanded.value) {
                    floatingCoverUserCollapsed = false
                    artworkDrawable = null
                    _floatingCoverArtwork.value = null
                    if (_floatingCoverExpanded.value) {
                        collapseFloatingCover(byUser = false)
                    }
                }
            } else if (isMediaPlaying) {
                maybeAutoExpandFloatingCover()
            }
            updateMediaState()
        }
    }

    override fun onPrimaryBouncerShowingChanged(showing: Boolean) {
        bouncerShowing = showing
        if (showing && _floatingCoverExpanded.value) {
            collapseFloatingCover(byUser = false)
        } else if (!showing) {
            // Swipe cancelled or bouncer dismissed: bring the art straight back without
            // reprocessing it, the resources were kept alive while the bouncer was swiping in.
            bouncerExpansion = 1f
            applyBouncerAlpha()
            coroutineScope.launch {
                maybeAutoExpandFloatingCover()
                updateMediaState()
            }
        }
    }

    override fun onPrimaryBouncerExpansionChanged(expansion: Float) {
        if (!bouncerShowing && expansion >= 1f && bouncerExpansion >= 1f) return
        bouncerExpansion = expansion.coerceIn(0f, 1f)
        applyBouncerAlpha()
    }

    override fun onKeyguardGoingAwayChanged(goingAway: Boolean) {
        keyguardGoingAway = goingAway
        if (goingAway) {
            floatingCoverUserCollapsed = false
            collapseFloatingCover(byUser = false)
            showDelayJob?.cancel()
            hideDelayJob?.cancel()
            cleanupResources(true)
        }
    }

    override fun onKeyguardFadingAwayChanged(fadingAway: Boolean) {
        keyguardFadingAway = fadingAway
        if (fadingAway) {
            floatingCoverUserCollapsed = false
            collapseFloatingCover(byUser = false)
            showDelayJob?.cancel()
            hideDelayJob?.cancel()
            cleanupResources(true)
        }
    }

    override fun onDozingChanged(dozing: Boolean) {
        if (dozing && _floatingCoverExpanded.value) {
            collapseFloatingCover(byUser = false)
        }
        coroutineScope.launch {
            if (!dozing) {
                maybeAutoExpandFloatingCover()
            }
            if (scrimState == STATE_SCRIM_VISIBLE) {
                updateAodAlpha()
            }
            updateMediaElevation()
            updateMediaState()
        }
    }

    override fun setPulsing(pulsing: Boolean) {
        coroutineScope.launch {
            if (scrimState == STATE_SCRIM_VISIBLE) {
                updateAodAlpha()
            }
            updateMediaElevation()
            updateMediaState()
        }
    }

    private fun updateMediaElevation() {
        val ambient = isDozing() || isPulsing()
        mediaScrim.translationZ = if (ambient) 1f else 0f
    }

    override fun onExpandedFractionChanged(expandedFraction: Float) {
        coroutineScope.launch {
            if (!ScrimUtils.get().isPanelFullyCollapsed() && _floatingCoverExpanded.value) {
                collapseFloatingCover(byUser = false)
            } else if (ScrimUtils.get().isPanelFullyCollapsed()) {
                maybeAutoExpandFloatingCover()
            }
            updateMediaState()
        }
    }

    override fun onBarStateChanged(state: Int) {
        coroutineScope.launch {
            maybeAutoExpandFloatingCover()
            updateMediaState()
        }
    }

    override fun onQsVisibilityChanged(visible: Boolean) {
        coroutineScope.launch {
            if (visible && _floatingCoverExpanded.value) {
                collapseFloatingCover(byUser = false)
            } else if (!visible) {
                maybeAutoExpandFloatingCover()
            }
            updateMediaState()
        }
    }

    override fun onKeyguardShowingChanged(showing: Boolean) {
        if (showing) {
            dismissingKeyguard = false
        } else {
            floatingCoverUserCollapsed = false
            collapseFloatingCover(byUser = false)
            showDelayJob?.cancel()
            hideDelayJob?.cancel()
            cleanupResources(false)
        }
        coroutineScope.launch {
            if (showing) {
                maybeAutoExpandFloatingCover()
            }
            updateMediaState()
        }
    }

    fun onGlanceableHubShowingChanged(showing: Boolean) {
        isGlanceableHubShowing = showing
        if (isGlanceableHubShowing) {
            collapseFloatingCover(byUser = false)
            cleanupResources(true)
        }
        coroutineScope.launch {
            if (!showing) {
                maybeAutoExpandFloatingCover()
            }
            updateMediaState()
        }
    }

    override fun onScreenTurnedOff() {
        floatingCoverUserCollapsed = false
        collapseFloatingCover(byUser = false)
        showDelayJob?.cancel()
        hideDelayJob?.cancel()
        dismissingKeyguard = false
        cleanupResources(false)
    }

    override fun onStartedWakingUp() {
        dismissingKeyguard = false
        coroutineScope.launch {
            maybeAutoExpandFloatingCover()
            updateMediaState()
        }
    }

    private suspend fun updateMediaState() {
        val shouldShow = shouldShowMediaArt()
        
        showDelayJob?.cancel()
        hideDelayJob?.cancel()
        
        if (shouldShow && scrimState == STATE_SCRIM_HIDDEN) {
            showDelayJob = coroutineScope.launch {
                delay(MEDIA_SHOW_DELAY_MS)
                if (shouldShowMediaArt() && scrimState == STATE_SCRIM_HIDDEN) {
                    showMediaArt()
                }
            }
        } else if (!shouldShow && scrimState == STATE_SCRIM_VISIBLE) {
            hideDelayJob = coroutineScope.launch {
                delay(MEDIA_HIDE_DELAY_MS)
                if (!shouldShowMediaArt() && scrimState == STATE_SCRIM_VISIBLE) {
                    cleanupResources(true)
                }
            }
        } else if (shouldShow && scrimState == STATE_SCRIM_VISIBLE) {
            updateAodAlpha()
        }
    }

    fun getMediaArtScrim() = mediaScrim

    fun isStatusBarAboveArt() = statusBarAboveArt

    fun albumArtVisible() = isAlbumArtVisible

    fun isExpandedMusicOpen() = expandedMusicOpen

    fun updateFloatingPlayerState(
        state: FloatingPlayerState?,
        controller: MediaController?,
    ) {
        val transport =
            controller?.let { mediaController ->
                object : FloatingMediaTransport {
                    override fun play() = mediaController.transportControls.play()
                    override fun pause() = mediaController.transportControls.pause()
                    override fun skipToPrevious() =
                        mediaController.transportControls.skipToPrevious()
                    override fun skipToNext() = mediaController.transportControls.skipToNext()
                    override fun seekTo(positionMs: Long) =
                        mediaController.transportControls.seekTo(positionMs)
                }
            }
        updateFloatingPlayerStateInternal(state, transport)
    }

    @VisibleForTesting
    internal fun updateFloatingPlayerStateInternal(
        state: FloatingPlayerState?,
        transport: FloatingMediaTransport?,
    ) {
        activeMediaTransport = transport
        _floatingPlayerState.value = state
        if (state == null && _floatingCoverExpanded.value) {
            floatingCoverUserCollapsed = false
            collapseFloatingCover(byUser = false)
        } else if (state?.isPlaying == true) {
            coroutineScope.launch {
                maybeAutoExpandFloatingCover()
            }
        }
    }

    fun playPauseFloatingMedia() {
        val transport = activeMediaTransport ?: return
        val currentlyPlaying =
            _floatingPlayerState.value?.isPlaying ?: isMediaPlaying
        try {
            if (currentlyPlaying) {
                transport.pause()
            } else {
                transport.play()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to toggle play/pause from floating cover", t)
        }
    }

    fun skipPreviousFloatingMedia() {
        val transport = activeMediaTransport ?: return
        try {
            transport.skipToPrevious()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to skip previous from floating cover", t)
        }
    }

    fun skipNextFloatingMedia() {
        val transport = activeMediaTransport ?: return
        try {
            transport.skipToNext()
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to skip next from floating cover", t)
        }
    }

    fun seekFloatingMediaTo(positionMs: Long) {
        val transport = activeMediaTransport ?: return
        val current = _floatingPlayerState.value
        val clamped =
            if (current != null && current.durationMs > 0L) {
                positionMs.coerceIn(0L, current.durationMs)
            } else {
                positionMs.coerceAtLeast(0L)
            }
        try {
            transport.seekTo(clamped)
            if (current != null) {
                _floatingPlayerState.value = current.copy(positionMs = clamped)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to seek from floating cover", t)
        }
    }

    private fun canAutoExpandFloatingCover(): Boolean {
        if (!_floatingCoverEnabled.value) return false
        if (floatingCoverUserCollapsed) return false
        if (!isMediaPlaying) return false
        if (isDozing() || isPulsing()) return false
        if (bouncerShowing || keyguardDismissing || isGlanceableHubShowing) return false
        val isPortrait =
            context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        if (!isPortrait) return false
        if (!ScrimUtils.get().isKeyguardShowing() || !ScrimUtils.get().isPanelFullyCollapsed()) {
            return false
        }
        return true
    }

    private fun maybeAutoExpandFloatingCover() {
        if (_floatingCoverExpanded.value) return
        if (!canAutoExpandFloatingCover()) return
        val artwork = _floatingCoverArtwork.value
            ?: artworkDrawable?.let { extractFloatingArtworkBitmap(it) }
            ?: return
        if (artwork.isRecycled) return
        _floatingCoverArtwork.value = artwork
        _floatingCoverExpanded.value = true
        setExpandedMusicOpen(true)
    }

    fun toggleFloatingCover(fallbackBitmap: Bitmap? = null) {
        if (!_floatingCoverEnabled.value) {
            collapseFloatingCover(byUser = false)
            return
        }
        if (_floatingCoverExpanded.value) {
            collapseFloatingCover(byUser = true)
            return
        }
        expandFloatingCover(fallbackBitmap)
    }

    fun expandFloatingCover(fallbackBitmap: Bitmap? = null) {
        if (!_floatingCoverEnabled.value) return
        val artwork = _floatingCoverArtwork.value
            ?: fallbackBitmap?.takeUnless { it.isRecycled }
            ?: artworkDrawable?.let { extractFloatingArtworkBitmap(it) }
            ?: return
        if (artwork.isRecycled) return
        floatingCoverUserCollapsed = false
        _floatingCoverArtwork.value = artwork
        if (artworkDrawable == null) {
            artworkDrawable = BitmapDrawable(context.resources, artwork)
        }
        _floatingCoverExpanded.value = true
        setExpandedMusicOpen(true)
    }

    fun collapseFloatingCover(byUser: Boolean = false) {
        if (byUser) {
            floatingCoverUserCollapsed = true
        }
        val wasExpanded = _floatingCoverExpanded.value
        _floatingCoverExpanded.value = false
        if (wasExpanded || expandedMusicOpen) {
            setExpandedMusicOpen(false)
        }
    }

    private fun extractFloatingArtworkBitmap(drawable: Drawable): Bitmap? {
        return try {
            val raw = drawableToBitmap(drawable)
            if (raw.isRecycled) null else raw
        } catch (t: Throwable) {
            Log.w(TAG, "Failed extracting floating cover bitmap", t)
            null
        }
    }

    fun setSubjectAlpha(alpha: Float) {
        mediaScrim.post {
            mediaScrim.alpha = alpha.coerceIn(0f, 1f)
        }
    }

    fun setExpandedMusicOpen(open: Boolean) {
        if (expandedMusicOpen == open) return
        expandedMusicOpen = open
        coroutineScope.launch {
            refreshListening()
            if (open) {
                dismissingKeyguard = false
                if (scrimState == STATE_SCRIM_VISIBLE) {
                    updateMediaArt()
                    setupMediaFilter()
                    updateMediaState()
                } else if (shouldShowMediaArt()) {
                    // Explicit expand transition: start blurring the backdrop immediately
                    // instead of waiting for MEDIA_SHOW_DELAY_MS playback debounce.
                    showDelayJob?.cancel()
                    hideDelayJob?.cancel()
                    showMediaArt()
                } else {
                    updateMediaState()
                }
            } else if (!shouldShowMediaArt()) {
                // Keep the blurred RenderEffect intact while fading the scrim out so
                // collapsing the floating cover never flashes unblurred square artwork.
                if (scrimState == STATE_SCRIM_VISIBLE) {
                    cleanupResources(true)
                } else {
                    updateMediaState()
                }
            } else {
                if (scrimState == STATE_SCRIM_VISIBLE) {
                    updateMediaArt()
                    setupMediaFilter()
                }
                updateMediaState()
            }
        }
    }

    fun onDetachedFromWindow() {
        context.contentResolver.unregisterContentObserver(settingsObserver)
        if (listening) {
            MediaSessionManager.get().removeListener(this)
            ScrimUtils.get().removeListener(this)
            listening = false
        }
        showDelayJob?.cancel()
        hideDelayJob?.cancel()
        mediaArtJob?.cancel()
        mediaScrim.setImageDrawable(null)
        mediaScrim.setRenderEffect(null)
        mediaScrim.colorFilter = null
        artworkDrawable = null
        hasSessionArtwork = false
        isAlbumArtVisible = false
        expandedMusicOpen = false
        floatingCoverUserCollapsed = false
        activeMediaTransport = null
        _floatingCoverExpanded.value = false
        _floatingCoverArtwork.value = null
        _floatingPlayerState.value = null
        retryRunnable?.let { mediaScrim.removeCallbacks(it) }
        retryRunnable = null
        coalesceJob?.cancel()
        coroutineScope.cancel()
    }

    companion object {
        private const val TAG = "MediaViewController"
        const val STYLE_FULLSCREEN = 0
        const val STYLE_FLOATING_CARD = 1

        @Volatile
        private var INSTANCE: MediaViewController? = null

        @JvmStatic
        fun get(context: Context): MediaViewController {
            return INSTANCE ?: throw IllegalStateException(
                "MediaViewController not initialized"
            )
        }
        @JvmStatic
        fun getOrNull(): MediaViewController? = INSTANCE
    }
}
