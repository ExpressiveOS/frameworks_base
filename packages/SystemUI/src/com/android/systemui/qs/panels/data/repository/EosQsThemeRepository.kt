/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.data.repository

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.UserHandle
import android.provider.Settings
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeCodec
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.shared.model.SavedQsTheme
import com.android.systemui.qs.panels.ui.compose.infinitegrid.QSTileIconShapes
import com.android.systemui.settings.UserTracker
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SystemSettings
import java.io.PrintWriter
import java.util.concurrent.Executor
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reactive repository owning Expressive QS Studio theme presets, geometry overrides, saved themes,
 * per-tile spans, and bidirectional sync with legacy ExpressiveOS Quick Settings keys.
 */
@SysUISingleton
class EosQsThemeRepository
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainExecutor: Executor,
    @Background private val backgroundExecutor: DelayableExecutor,
    private val systemSettings: SystemSettings,
    private val secureSettings: SecureSettings,
    private val userTracker: UserTracker,
) : CoreStartable {

    companion object {
        const val WRITE_DEBOUNCE_MS = 120L
        private const val VOLUME_MODE_OFF = 0
        private const val VOLUME_MODE_DEFAULT_BELOW = 3

        @Volatile
        private var INSTANCE: EosQsThemeRepository? = null

        @JvmStatic
        fun getOrNull(): EosQsThemeRepository? = INSTANCE

        private val OBSERVED_SYSTEM_KEYS = listOf(
            Settings.System.EOS_QS_PRESET,
            Settings.System.EOS_QS_THEME_SPEC,
            Settings.System.EOS_QS_SAVED_THEMES,
            Settings.System.QS_PANEL_STYLE,
            Settings.System.QS_TILES_COLUMNS,
            Settings.System.QS_TILE_ICON_SHAPE,
            Settings.System.QS_TILE_LABEL_HIDE,
            Settings.System.QS_SHOW_VOLUME_SLIDER,
        )

        private val OBSERVED_SECURE_KEYS = listOf(
            Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
        )
    }

    private val _themeSpec = MutableStateFlow(EosQsThemeSpec())
    val themeSpec: StateFlow<EosQsThemeSpec> = _themeSpec.asStateFlow()

    private val _savedThemes = MutableStateFlow<List<SavedQsTheme>>(emptyList())
    val savedThemes: StateFlow<List<SavedQsTheme>> = _savedThemes.asStateFlow()

    private val writeLock = Any()
    private var isStarted: Boolean = false
    private var pendingWriteCancel: Runnable? = null
    private var lastNonZeroVolumeMode: Int = VOLUME_MODE_DEFAULT_BELOW

    private val settingsObserver = object : ContentObserver(null) {
        override fun onChange(
            selfChange: Boolean,
            uris: Collection<Uri>,
            flags: Int,
            userId: Int,
        ) {
            if (userId != UserHandle.USER_ALL && userId != userTracker.userId) return
            val changedKeys = uris.mapNotNull { it.lastPathSegment }.toSet()
            mainExecutor.execute {
                if (isStarted) {
                    handleSettingsChange(userTracker.userId, changedKeys)
                }
            }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            mainExecutor.execute {
                if (isStarted) {
                    cancelPendingWrite()
                    reloadAll(newUser)
                }
            }
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true
        INSTANCE = this

        for (key in OBSERVED_SYSTEM_KEYS) {
            systemSettings.registerContentObserverForUserAsync(
                key,
                false,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        for (key in OBSERVED_SECURE_KEYS) {
            secureSettings.registerContentObserverForUserAsync(
                key,
                false,
                settingsObserver,
                UserHandle.USER_ALL,
            )
        }
        userTracker.addCallback(userTrackerCallback, mainExecutor)
        reloadAll(userTracker.userId)
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        cancelPendingWrite()
        if (INSTANCE === this) {
            INSTANCE = null
        }
        systemSettings.unregisterContentObserverAsync(settingsObserver)
        secureSettings.unregisterContentObserverAsync(settingsObserver)
        userTracker.removeCallback(userTrackerCallback)
    }

    fun selectPreset(preset: EosQsPreset) {
        val current = _themeSpec.value
        val next = EosQsThemeSpec.defaultForPreset(preset).copy(
            showVolumeSlider = current.showVolumeSlider,
            brightnessSliderAtTop = current.brightnessSliderAtTop,
        ).normalized()
        applySpecImmediate(next)
    }

    fun updateSpecNow(transform: (EosQsThemeSpec) -> EosQsThemeSpec) {
        val next = transform(_themeSpec.value).normalized()
        applySpecImmediate(next)
    }

    fun updateSpec(transform: (EosQsThemeSpec) -> EosQsThemeSpec) {
        val next = transform(_themeSpec.value).normalized()
        _themeSpec.value = next
        scheduleDebouncedPersist(next, userTracker.userId)
    }

    fun resetCurrentPreset() {
        val current = _themeSpec.value
        val next = EosQsThemeSpec.defaultForPreset(current.preset).normalized()
        applySpecImmediate(next)
    }

    fun applyShareCode(code: String): Boolean {
        val parsed = EosQsThemeCodec.importShareCode(code) ?: return false
        applySpecImmediate(parsed.normalized())
        return true
    }

    fun saveCurrentTheme(name: String): Boolean {
        val cleanName = EosQsThemeCodec.sanitizeThemeName(name) ?: return false
        val current = _themeSpec.value.normalized()
        val entry = SavedQsTheme(
            name = cleanName,
            shareCode = EosQsThemeCodec.exportShareCode(current),
            presetId = current.preset.id,
        )
        val filtered = _savedThemes.value.filterNot { it.name.equals(cleanName, ignoreCase = true) }
        val updated = (listOf(entry) + filtered).take(EosQsThemeCodec.MAX_SAVED_THEMES)
        _savedThemes.value = updated
        val userId = userTracker.userId
        val encoded = EosQsThemeCodec.encodeSavedThemes(updated)
        backgroundExecutor.execute {
            systemSettings.putStringForUser(Settings.System.EOS_QS_SAVED_THEMES, encoded, userId)
        }
        return true
    }

    fun applySavedTheme(theme: SavedQsTheme): Boolean = applyShareCode(theme.shareCode)

    fun deleteSavedTheme(name: String): Boolean {
        val updated = _savedThemes.value.filterNot { it.name.equals(name, ignoreCase = true) }
        if (updated.size == _savedThemes.value.size) return false
        _savedThemes.value = updated
        val userId = userTracker.userId
        val encoded = EosQsThemeCodec.encodeSavedThemes(updated)
        backgroundExecutor.execute {
            systemSettings.putStringForUser(Settings.System.EOS_QS_SAVED_THEMES, encoded, userId)
        }
        return true
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("EosQsThemeRepository:")
        pw.println("  themeSpec=${_themeSpec.value}")
        pw.println("  savedThemesCount=${_savedThemes.value.size}")
    }

    private fun applySpecImmediate(next: EosQsThemeSpec) {
        _themeSpec.value = next
        cancelPendingWrite()
        val targetUserId = userTracker.userId
        backgroundExecutor.execute {
            persistSpecSync(next, targetUserId)
        }
    }

    private fun scheduleDebouncedPersist(spec: EosQsThemeSpec, targetUserId: Int) {
        synchronized(writeLock) {
            pendingWriteCancel?.run()
            pendingWriteCancel = backgroundExecutor.executeDelayed(
                {
                    synchronized(writeLock) {
                        pendingWriteCancel = null
                    }
                    persistSpecSync(spec, targetUserId)
                },
                WRITE_DEBOUNCE_MS,
            )
        }
    }

    private fun cancelPendingWrite() {
        synchronized(writeLock) {
            pendingWriteCancel?.run()
            pendingWriteCancel = null
        }
    }

    private fun hasPendingWrite(): Boolean = synchronized(writeLock) { pendingWriteCancel != null }

    private fun persistSpecSync(spec: EosQsThemeSpec, userId: Int) {
        val norm = spec.normalized()
        val json = EosQsThemeCodec.encode(norm)
        val presetStr = norm.preset.id.toString()

        if (readSystemString(Settings.System.EOS_QS_PRESET, userId) != presetStr) {
            systemSettings.putIntForUser(Settings.System.EOS_QS_PRESET, norm.preset.id, userId)
        }
        if (readSystemString(Settings.System.EOS_QS_THEME_SPEC, userId) != json) {
            systemSettings.putStringForUser(Settings.System.EOS_QS_THEME_SPEC, json, userId)
        }

        val desiredPanelStyle = if (norm.preset == EosQsPreset.CLASSIC) 1 else 0
        if (readSystemInt(Settings.System.QS_PANEL_STYLE, 0, userId) != desiredPanelStyle) {
            systemSettings.putIntForUser(Settings.System.QS_PANEL_STYLE, desiredPanelStyle, userId)
        }

        if (readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId) != norm.iconShapeKey) {
            systemSettings.putStringForUser(
                Settings.System.QS_TILE_ICON_SHAPE,
                norm.iconShapeKey,
                userId,
            )
        }

        val desiredLabelHide = if (norm.labelMode == QsLabelMode.HIDDEN) 1 else 0
        if (readSystemInt(Settings.System.QS_TILE_LABEL_HIDE, 0, userId) != desiredLabelHide) {
            systemSettings.putIntForUser(
                Settings.System.QS_TILE_LABEL_HIDE,
                desiredLabelHide,
                userId,
            )
        }

        val currentCols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
        if (currentCols != norm.columns) {
            systemSettings.putIntForUser(Settings.System.QS_TILES_COLUMNS, norm.columns, userId)
        }

        val currentVolMode = readSystemInt(
            Settings.System.QS_SHOW_VOLUME_SLIDER,
            VOLUME_MODE_DEFAULT_BELOW,
            userId,
        )
        if (currentVolMode != VOLUME_MODE_OFF) {
            lastNonZeroVolumeMode = currentVolMode
        }
        if (!norm.showVolumeSlider && currentVolMode != VOLUME_MODE_OFF) {
            systemSettings.putIntForUser(
                Settings.System.QS_SHOW_VOLUME_SLIDER,
                VOLUME_MODE_OFF,
                userId,
            )
        } else if (norm.showVolumeSlider && currentVolMode == VOLUME_MODE_OFF) {
            systemSettings.putIntForUser(
                Settings.System.QS_SHOW_VOLUME_SLIDER,
                lastNonZeroVolumeMode,
                userId,
            )
        }

        val desiredBrightnessPos = if (norm.brightnessSliderAtTop) 0 else 1
        if (readSecureInt(Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION, 0, userId) !=
            desiredBrightnessPos
        ) {
            secureSettings.putIntForUser(
                Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                desiredBrightnessPos,
                userId,
            )
        }
    }

    private fun handleSettingsChange(userId: Int, changedKeys: Set<String>) {
        if (changedKeys.isEmpty() || Settings.System.EOS_QS_SAVED_THEMES in changedKeys) {
            reloadSavedThemes(userId)
        }
        if (hasPendingWrite()) return

        val onlyLegacyChanged = changedKeys.isNotEmpty() &&
            Settings.System.EOS_QS_PRESET !in changedKeys &&
            Settings.System.EOS_QS_THEME_SPEC !in changedKeys

        if (onlyLegacyChanged) {
            val current = _themeSpec.value
            var updated = current
            var changed = false

            if (Settings.System.QS_PANEL_STYLE in changedKeys) {
                val panelStyle = readSystemInt(Settings.System.QS_PANEL_STYLE, 0, userId)
                if (panelStyle == 1 && updated.preset != EosQsPreset.CLASSIC) {
                    updated = EosQsThemeSpec.defaultForPreset(EosQsPreset.CLASSIC).copy(
                        showVolumeSlider = updated.showVolumeSlider,
                        brightnessSliderAtTop = updated.brightnessSliderAtTop,
                    )
                    changed = true
                } else if (panelStyle == 0 && updated.preset == EosQsPreset.CLASSIC) {
                    updated = EosQsThemeSpec.defaultForPreset(EosQsPreset.EXPRESSIVE).copy(
                        showVolumeSlider = updated.showVolumeSlider,
                        brightnessSliderAtTop = updated.brightnessSliderAtTop,
                    )
                    changed = true
                }
            }
            if (Settings.System.QS_SHOW_VOLUME_SLIDER in changedKeys) {
                val volMode = readSystemInt(
                    Settings.System.QS_SHOW_VOLUME_SLIDER,
                    VOLUME_MODE_DEFAULT_BELOW,
                    userId,
                )
                if (volMode != VOLUME_MODE_OFF) lastNonZeroVolumeMode = volMode
                val showVol = volMode != VOLUME_MODE_OFF
                if (showVol != updated.showVolumeSlider) {
                    updated = updated.copy(showVolumeSlider = showVol)
                    changed = true
                }
            }
            if (Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION in changedKeys) {
                val pos = readSecureInt(Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION, 0, userId)
                val atTop = pos == 0
                if (atTop != updated.brightnessSliderAtTop) {
                    updated = updated.copy(brightnessSliderAtTop = atTop)
                    changed = true
                }
            }
            if (Settings.System.QS_TILES_COLUMNS in changedKeys) {
                val cols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
                if (cols != null) {
                    val clamped = cols.coerceIn(
                        EosQsThemeSpec.MIN_COLUMNS,
                        EosQsThemeSpec.MAX_COLUMNS,
                    )
                    if (clamped != updated.columns) {
                        updated = updated.copy(columns = clamped)
                        changed = true
                    }
                }
            }
            if (Settings.System.QS_TILE_ICON_SHAPE in changedKeys) {
                val shape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
                if (shape != null && QSTileIconShapes.isKnownKey(shape) &&
                    shape != updated.iconShapeKey
                ) {
                    updated = updated.copy(iconShapeKey = shape)
                    changed = true
                }
            }
            if (Settings.System.QS_TILE_LABEL_HIDE in changedKeys) {
                val hide = readSystemInt(Settings.System.QS_TILE_LABEL_HIDE, 0, userId) != 0
                val targetLabel = if (hide) {
                    QsLabelMode.HIDDEN
                } else if (updated.preset == EosQsPreset.CLASSIC) {
                    QsLabelMode.BELOW
                } else {
                    QsLabelMode.INSIDE
                }
                if (targetLabel != updated.labelMode) {
                    updated = updated.copy(labelMode = targetLabel)
                    changed = true
                }
            }

            if (changed) {
                val norm = updated.normalized()
                _themeSpec.value = norm
                backgroundExecutor.execute {
                    val json = EosQsThemeCodec.encode(norm)
                    systemSettings.putIntForUser(
                        Settings.System.EOS_QS_PRESET,
                        norm.preset.id,
                        userId,
                    )
                    systemSettings.putStringForUser(
                        Settings.System.EOS_QS_THEME_SPEC,
                        json,
                        userId,
                    )
                }
            }
            return
        }

        reloadSpec(userId)
    }

    private fun reloadAll(userId: Int) {
        reloadSpec(userId)
        reloadSavedThemes(userId)
    }

    private fun reloadSavedThemes(userId: Int) {
        val raw = readSystemString(Settings.System.EOS_QS_SAVED_THEMES, userId)
        _savedThemes.value = EosQsThemeCodec.decodeSavedThemes(raw)
    }

    private fun reloadSpec(userId: Int) {
        val rawPresetStr = readSystemString(Settings.System.EOS_QS_PRESET, userId)
        val rawSpecStr = readSystemString(Settings.System.EOS_QS_THEME_SPEC, userId)
        val legacyPanelStyle = readSystemInt(Settings.System.QS_PANEL_STYLE, 0, userId)

        val fallbackPreset = when {
            rawPresetStr != null -> EosQsPreset.fromId(rawPresetStr.toIntOrNull() ?: 0)
            legacyPanelStyle == 1 -> EosQsPreset.CLASSIC
            else -> EosQsPreset.EXPRESSIVE
        }

        var next = if (!rawSpecStr.isNullOrBlank()) {
            EosQsThemeCodec.decode(rawSpecStr, fallbackPreset.id)
        } else {
            EosQsThemeSpec.defaultForPreset(fallbackPreset)
        }

        if (rawSpecStr.isNullOrBlank()) {
            val cols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
            if (cols != null) next = next.copy(columns = cols)

            val shape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
            if (shape != null && QSTileIconShapes.isKnownKey(shape)) {
                next = next.copy(iconShapeKey = shape)
            }

            val hideLabel = readSystemNullableInt(Settings.System.QS_TILE_LABEL_HIDE, userId)
            if (hideLabel == 1) next = next.copy(labelMode = QsLabelMode.HIDDEN)

            val volMode = readSystemNullableInt(Settings.System.QS_SHOW_VOLUME_SLIDER, userId)
            if (volMode != null) {
                if (volMode != VOLUME_MODE_OFF) lastNonZeroVolumeMode = volMode
                next = next.copy(showVolumeSlider = volMode != VOLUME_MODE_OFF)
            }

            val brightnessPos = readSecureNullableInt(
                Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                userId,
            )
            if (brightnessPos != null) {
                next = next.copy(brightnessSliderAtTop = brightnessPos == 0)
            }
        } else {
            // Respect explicit preset updates if EOS_QS_PRESET changed independently.
            if (rawPresetStr != null && fallbackPreset != next.preset) {
                next = EosQsThemeSpec.defaultForPreset(fallbackPreset).copy(
                    showVolumeSlider = next.showVolumeSlider,
                    brightnessSliderAtTop = next.brightnessSliderAtTop,
                )
            }
        }

        val normalized = next.normalized()
        if (_themeSpec.value != normalized) {
            _themeSpec.value = normalized
        }
    }

    private fun readSystemString(key: String, userId: Int): String? =
        runCatching { systemSettings.getStringForUser(key, userId) }.getOrNull()

    private fun readSystemInt(key: String, default: Int, userId: Int): Int =
        runCatching { systemSettings.getIntForUser(key, default, userId) }.getOrDefault(default)

    private fun readSystemNullableInt(key: String, userId: Int): Int? =
        readSystemString(key, userId)?.trim()?.toIntOrNull()

    private fun readSecureInt(key: String, default: Int, userId: Int): Int =
        runCatching { secureSettings.getIntForUser(key, default, userId) }.getOrDefault(default)

    private fun readSecureNullableInt(key: String, userId: Int): Int? =
        runCatching { secureSettings.getStringForUser(key, userId) }
            .getOrNull()
            ?.trim()
            ?.toIntOrNull()
}
