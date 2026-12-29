/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.data

import android.animation.ValueAnimator
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.net.Uri
import android.os.UserHandle
import android.provider.Settings
import android.view.WindowManager
import androidx.annotation.VisibleForTesting
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassMaterial
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.ConfigurationController
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.GlobalSettings
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SystemSettings
import java.io.PrintWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single source of truth for Expressive Liquid Glass configuration and runtime power/blur/theme
 * gating across SystemUI Views and Compose surfaces.
 */
@SysUISingleton
class ExpressiveGlassRepository @Inject constructor(
    @Application private val context: Context,
    @Main private val mainExecutor: DelayableExecutor,
    private val systemSettings: SystemSettings,
    private val secureSettings: SecureSettings,
    private val globalSettings: GlobalSettings,
    private val windowManager: WindowManager,
    private val configurationController: ConfigurationController,
    private val userTracker: UserTracker,
    private val batteryController: BatteryController,
) : CoreStartable,
    ConfigurationController.ConfigurationListener,
    BatteryController.BatteryStateChangeCallback {

    companion object {
        private const val SETTING_BERRY_BLACK_THEME = "berry_black_theme"
        /** Settings.System: 1 (default) keeps glass readable over any backdrop, 0 lets it be
         *  as see-through as the tint slider says. */
        private const val SETTING_GLASS_READABILITY = "eos_glass_readability"

        @Volatile
        private var INSTANCE: ExpressiveGlassRepository? = null

        @JvmStatic
        fun getOrNull(): ExpressiveGlassRepository? = INSTANCE

        private val OBSERVED_SYSTEM_KEYS = listOf(
            Settings.System.EOS_GLASS_MATERIAL,
            Settings.System.EOS_GLASS_BLUR_STRENGTH,
            Settings.System.EOS_GLASS_REFRACTION,
            Settings.System.EOS_GLASS_RIM_LIGHT,
            Settings.System.EOS_GLASS_RIM_WIDTH,
            Settings.System.EOS_GLASS_DISPERSION,
            Settings.System.EOS_GLASS_TINT,
            Settings.System.EOS_GLASS_TILT_ENABLED,
            Settings.System.EOS_GLASS_TOUCH_GLOW,
            Settings.System.EOS_GLASS_SURFACES,
            SETTING_GLASS_READABILITY,
        )

        private val OBSERVED_SECURE_KEYS = listOf(
            Settings.Secure.EOS_BLACK_THEME,
            SETTING_BERRY_BLACK_THEME,
            Settings.Secure.ACCESSIBILITY_HIGH_TEXT_CONTRAST_ENABLED,
        )

        private val OBSERVED_GLOBAL_KEYS = listOf(
            Settings.Global.DISABLE_WINDOW_BLURS,
            Settings.Global.ANIMATOR_DURATION_SCALE,
        )
    }

    private val _spec = MutableStateFlow(ExpressiveGlassSpec())
    val spec: StateFlow<ExpressiveGlassSpec> = _spec.asStateFlow()

    private val uiModeManager: UiModeManager? =
        context.getSystemService(UiModeManager::class.java)
    private val listeners = ConcurrentHashMap.newKeySet<Consumer<ExpressiveGlassSpec>>()
    private var isStarted: Boolean = false
    private var isPowerSaveActive: Boolean = false
    private var wmBlurEnabled: Boolean = true
    private var isBlurListenerRegistered: Boolean = false
    private var uiModeContrast: Float = 0f
    private var uiModeContrastOverrideForTest: Float? = null
    private var isContrastListenerRegistered: Boolean = false
    private var durationScaleFromAnimator: Float = 1f
    private var lastUiModeNight: Int =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    @VisibleForTesting
    internal var reloadCountForTest: Int = 0
        private set

    val isLightTheme: Boolean
        get() = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) !=
            Configuration.UI_MODE_NIGHT_YES

    private val settingsObserver = object : ContentObserver(null) {
        override fun onChange(
            selfChange: Boolean,
            uris: Collection<Uri>,
            flags: Int,
            userId: Int,
        ) {
            if (userId != UserHandle.USER_ALL && userId != userTracker.userId) return
            mainExecutor.execute {
                if (isStarted) {
                    reloadSpec(userTracker.userId)
                }
            }
        }
    }

    private val globalObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            mainExecutor.execute {
                if (isStarted) {
                    reloadSpec(userTracker.userId)
                }
            }
        }
    }

    private val wmBlurListener = Consumer<Boolean> { enabled ->
        wmBlurEnabled = enabled
        if (isStarted) {
            reloadSpec(userTracker.userId)
        }
    }

    private val contrastChangeListener = UiModeManager.ContrastChangeListener { contrast ->
        uiModeContrast = contrast
        if (isStarted) {
            reloadSpec(userTracker.userId)
        }
    }

    private val durationScaleListener = ValueAnimator.DurationScaleChangeListener { scale ->
        mainExecutor.execute {
            durationScaleFromAnimator = scale
            if (isStarted) {
                reloadSpec(userTracker.userId)
            }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            if (isStarted) {
                reloadSpec(newUser)
            }
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true
        INSTANCE = this

        lastUiModeNight =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        isPowerSaveActive = runCatching { batteryController.isPowerSave }.getOrDefault(false)
        wmBlurEnabled = runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(true)
        uiModeContrast = runCatching { uiModeManager?.contrast ?: 0f }.getOrDefault(0f)
        durationScaleFromAnimator =
            runCatching { ValueAnimator.getDurationScale() }.getOrDefault(1f)

        for (key in OBSERVED_SYSTEM_KEYS) {
            systemSettings.registerContentObserverForUserAsync(
                key,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        for (key in OBSERVED_SECURE_KEYS) {
            secureSettings.registerContentObserverForUserAsync(
                key,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        for (key in OBSERVED_GLOBAL_KEYS) {
            globalSettings.registerContentObserverAsync(key, globalObserver)
        }

        userTracker.addCallback(userTrackerCallback, mainExecutor)
        configurationController.addCallback(this)
        batteryController.addCallback(this)
        runCatching { ValueAnimator.registerDurationScaleChangeListener(durationScaleListener) }
        isBlurListenerRegistered = runCatching {
            windowManager.addCrossWindowBlurEnabledListener(mainExecutor, wmBlurListener)
            true
        }.getOrDefault(false)
        isContrastListenerRegistered = runCatching {
            uiModeManager?.addContrastChangeListener(mainExecutor, contrastChangeListener)
            uiModeManager != null
        }.getOrDefault(false)

        reloadSpec(userTracker.userId)
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        if (INSTANCE === this) {
            INSTANCE = null
        }
        systemSettings.unregisterContentObserverAsync(settingsObserver)
        secureSettings.unregisterContentObserverAsync(settingsObserver)
        globalSettings.unregisterContentObserverAsync(globalObserver)
        userTracker.removeCallback(userTrackerCallback)
        configurationController.removeCallback(this)
        batteryController.removeCallback(this)
        runCatching { ValueAnimator.unregisterDurationScaleChangeListener(durationScaleListener) }
        if (isBlurListenerRegistered) {
            runCatching { windowManager.removeCrossWindowBlurEnabledListener(wmBlurListener) }
            isBlurListenerRegistered = false
        }
        if (isContrastListenerRegistered) {
            runCatching { uiModeManager?.removeContrastChangeListener(contrastChangeListener) }
            isContrastListenerRegistered = false
        }
    }

    @VisibleForTesting
    internal fun setUiModeContrastForTest(contrast: Float) {
        uiModeContrastOverrideForTest = contrast
        if (isStarted) {
            reloadSpec(userTracker.userId)
        }
    }

    @JvmOverloads
    fun addSpecListener(
        listener: Consumer<ExpressiveGlassSpec>,
        notifyImmediately: Boolean = true,
    ) {
        listeners.add(listener)
        if (notifyImmediately) {
            listener.accept(_spec.value)
        }
    }

    fun removeSpecListener(listener: Consumer<ExpressiveGlassSpec>) {
        listeners.remove(listener)
    }

    override fun onConfigChanged(newConfig: Configuration?) {
        if (!isStarted) return
        val nightBits = (newConfig?.uiMode ?: context.resources.configuration.uiMode) and
            Configuration.UI_MODE_NIGHT_MASK
        if (nightBits != lastUiModeNight) {
            lastUiModeNight = nightBits
            reloadSpec(userTracker.userId)
        }
    }

    override fun onUiModeChanged() {
        if (!isStarted) return
        lastUiModeNight =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        reloadSpec(userTracker.userId)
    }

    override fun onThemeChanged() {
        if (!isStarted) return
        lastUiModeNight =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        reloadSpec(userTracker.userId)
    }

    override fun onPowerSaveChanged(isPowerSave: Boolean) {
        isPowerSaveActive = isPowerSave
        if (isStarted) reloadSpec(userTracker.userId)
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        val current = _spec.value
        pw.println("ExpressiveGlassRepository:")
        pw.println("  spec=$current isLightTheme=$isLightTheme")
    }

    private fun reloadSpec(userId: Int) {
        reloadCountForTest++
        val materialId = readSystemInt(Settings.System.EOS_GLASS_MATERIAL, 0, userId)
        val blurStrength = readSystemInt(
            Settings.System.EOS_GLASS_BLUR_STRENGTH,
            ExpressiveGlassSpec.DEFAULT_BLUR_STRENGTH,
            userId,
        )
        val refraction = readSystemInt(
            Settings.System.EOS_GLASS_REFRACTION,
            ExpressiveGlassSpec.DEFAULT_REFRACTION,
            userId,
        )
        val rimLight = readSystemInt(
            Settings.System.EOS_GLASS_RIM_LIGHT,
            ExpressiveGlassSpec.DEFAULT_RIM_LIGHT,
            userId,
        )
        val rimWidthDp = readSystemInt(
            Settings.System.EOS_GLASS_RIM_WIDTH,
            ExpressiveGlassSpec.DEFAULT_RIM_WIDTH_DP,
            userId,
        )
        val dispersion = readSystemInt(
            Settings.System.EOS_GLASS_DISPERSION,
            ExpressiveGlassSpec.DEFAULT_DISPERSION,
            userId,
        )
        val tint = readSystemInt(
            Settings.System.EOS_GLASS_TINT,
            ExpressiveGlassSpec.DEFAULT_TINT,
            userId,
        )
        val tiltEnabled = readSystemInt(Settings.System.EOS_GLASS_TILT_ENABLED, 1, userId) != 0
        val touchGlow = readSystemInt(Settings.System.EOS_GLASS_TOUCH_GLOW, 1, userId) != 0
        val readabilityFirst = readSystemInt(SETTING_GLASS_READABILITY, 1, userId) != 0
        val rawSurfaces = runCatching {
            systemSettings.getStringForUser(Settings.System.EOS_GLASS_SURFACES, userId)
        }.getOrNull()

        val disableBlurs = runCatching {
            globalSettings.getInt(Settings.Global.DISABLE_WINDOW_BLURS, 0) != 0
        }.getOrDefault(false)
        val animatorScale = runCatching {
            globalSettings.getFloat(Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        val animationsEnabled = animatorScale > 0f && durationScaleFromAnimator > 0f

        val nightMode =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        lastUiModeNight = if (nightMode) {
            Configuration.UI_MODE_NIGHT_YES
        } else {
            Configuration.UI_MODE_NIGHT_NO
        }
        val eosBlack = readSecureInt(Settings.Secure.EOS_BLACK_THEME, 0, userId) == 1
        val berryBlack = readSecureInt(SETTING_BERRY_BLACK_THEME, 0, userId) == 1
        val pureBlackDark = nightMode && (eosBlack || berryBlack)
        val highTextContrast = readSecureInt(
            Settings.Secure.ACCESSIBILITY_HIGH_TEXT_CONTRAST_ENABLED,
            0,
            userId,
        ) == 1
        val effectiveContrast = uiModeContrastOverrideForTest ?: uiModeContrast
        val highContrastActive = highTextContrast || effectiveContrast >= 0.5f

        val nextSpec = ExpressiveGlassSpec(
            material = GlassMaterial.fromId(materialId),
            blurStrength = blurStrength,
            refraction = refraction,
            rimLight = rimLight,
            rimWidthDp = rimWidthDp,
            dispersion = dispersion,
            tint = tint,
            tiltEnabled = tiltEnabled,
            touchGlowEnabled = touchGlow,
            enabledSurfaces = ExpressiveGlassSpec.parseSurfaces(rawSurfaces),
            windowBlurAllowed = !disableBlurs && wmBlurEnabled,
            batterySaverActive = isPowerSaveActive,
            pureBlackDarkActive = pureBlackDark,
            animationsEnabled = animationsEnabled,
            highContrastActive = highContrastActive,
            readabilityFirst = readabilityFirst,
        ).normalized()

        val prevSpec = _spec.value
        if (prevSpec != nextSpec) {
            _spec.value = nextSpec
            if (nextSpec.isEffectiveActive && !prevSpec.isEffectiveActive) {
                mainExecutor.execute { ExpressiveGlassShader.warmUp() }
            }
            for (listener in listeners) {
                listener.accept(nextSpec)
            }
        }
    }

    private fun readSystemInt(key: String, default: Int, userId: Int): Int {
        return runCatching { systemSettings.getIntForUser(key, default, userId) }
            .getOrDefault(default)
    }

    private fun readSecureInt(key: String, default: Int, userId: Int): Int {
        return runCatching { secureSettings.getIntForUser(key, default, userId) }
            .getOrDefault(default)
    }
}
