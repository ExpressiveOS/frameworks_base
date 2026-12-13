/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.data.repository

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.UserHandle
import android.provider.Settings
import android.util.SparseIntArray
import androidx.annotation.VisibleForTesting
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.qs.panels.shared.model.EosQsIconShapeCatalog
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeCodec
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.shared.model.SavedQsTheme
import com.android.systemui.settings.UserTracker
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SystemSettings
import java.io.PrintWriter
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reactive repository owning Expressive QS Studio theme presets, geometry overrides, saved themes,
 * per-tile spans, clipboard import/export, and bidirectional sync with legacy EOS QS settings.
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

    enum class PasteResult {
        APPLIED,
        INVALID,
    }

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
    private val writeSeq = AtomicLong(0L)
    private val inFlightWrites = AtomicInteger(0)
    // Accessed exclusively on backgroundExecutor.
    private val lastNonZeroVolumeModeByUser = SparseIntArray()

    @Volatile
    private var isStarted: Boolean = false
    private var pendingWriteCancel: Runnable? = null

    private val settingsObserver = object : ContentObserver(null) {
        override fun onChange(
            selfChange: Boolean,
            uris: Collection<Uri>,
            flags: Int,
            userId: Int,
        ) {
            if (userId != UserHandle.USER_ALL && userId != userTracker.userId) return
            val changedKeys = uris.mapNotNull { it.lastPathSegment }.toSet()
            backgroundExecutor.execute {
                if (isStarted) {
                    handleSettingsChange(userTracker.userId, changedKeys)
                }
            }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            if (!isStarted) return
            cancelPendingWrite()
            writeSeq.incrementAndGet()
            backgroundExecutor.execute {
                if (isStarted) {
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
        val initialUser = userTracker.userId
        backgroundExecutor.execute {
            if (isStarted) {
                reloadAll(initialUser)
            }
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        cancelPendingWrite()
        writeSeq.incrementAndGet()
        if (INSTANCE === this) {
            INSTANCE = null
        }
        systemSettings.unregisterContentObserverAsync(settingsObserver)
        secureSettings.unregisterContentObserverAsync(settingsObserver)
        userTracker.removeCallback(userTrackerCallback)
    }

    @VisibleForTesting
    fun onSettingsChangedForTesting(changedKeys: Set<String>) {
        backgroundExecutor.execute {
            if (isStarted) {
                handleSettingsChange(userTracker.userId, changedKeys)
            }
        }
    }

    fun selectPreset(preset: EosQsPreset) {
        val current = _themeSpec.value
        val next = EosQsThemeSpec.defaultForPreset(preset).copy(
            showVolumeSlider = current.showVolumeSlider,
            brightnessSliderAtTop = current.brightnessSliderAtTop,
        ).normalized()
        applySpecImmediate(next, clearColumnsIfNull = true)
    }

    fun updateSpecNow(transform: (EosQsThemeSpec) -> EosQsThemeSpec) {
        val next = transform(_themeSpec.value).normalized()
        applySpecImmediate(next, clearColumnsIfNull = false)
    }

    fun updateSpec(transform: (EosQsThemeSpec) -> EosQsThemeSpec) {
        val next = transform(_themeSpec.value).normalized()
        _themeSpec.value = next
        scheduleDebouncedPersist(next, userTracker.userId)
    }

    fun clearColumnsOverride() {
        val next = _themeSpec.value.copy(columnsOverride = null).normalized()
        applySpecImmediate(next, clearColumnsIfNull = true)
    }

    fun clearTileSpan(tileSpec: String) {
        val current = _themeSpec.value
        if (!current.tileSpans.containsKey(tileSpec)) return
        val updated = LinkedHashMap(current.tileSpans).apply { remove(tileSpec) }
        applySpecImmediate(current.copy(tileSpans = updated), clearColumnsIfNull = false)
    }

    fun clearAllTileSpans() {
        val current = _themeSpec.value
        if (current.tileSpans.isEmpty()) return
        applySpecImmediate(current.copy(tileSpans = emptyMap()), clearColumnsIfNull = false)
    }

    fun resetCurrentPreset() {
        val current = _themeSpec.value
        val next = EosQsThemeSpec.defaultForPreset(current.preset).copy(
            showVolumeSlider = current.showVolumeSlider,
            brightnessSliderAtTop = current.brightnessSliderAtTop,
        ).normalized()
        applySpecImmediate(next, clearColumnsIfNull = true)
    }

    fun applyShareCode(code: String): Boolean {
        val (parsed, optionalName) = EosQsThemeCodec.importShareCodeWithName(code) ?: return false
        val norm = parsed.normalized()
        applySpecImmediate(norm, clearColumnsIfNull = norm.columnsOverride == null)
        if (optionalName != null) {
            saveSpecUnderName(norm, optionalName)
        }
        return true
    }

    fun copyShareCodeToClipboard(): Boolean {
        val cm = activeClipboardManager() ?: return false
        val code = EosQsThemeCodec.exportShareCode(_themeSpec.value.normalized())
        return runCatching {
            cm.setPrimaryClip(ClipData.newPlainText("EOS QS Look", code))
            true
        }.getOrDefault(false)
    }

    fun pasteShareCodeFromClipboard(): PasteResult {
        val cm = activeClipboardManager() ?: return PasteResult.INVALID
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return PasteResult.INVALID
        if (clip.itemCount <= 0) return PasteResult.INVALID
        // Inspect raw item.text directly without coerceToText to avoid content:// URI resolution
        // under SystemUI's privileged identity on the main thread.
        val rawSeq: CharSequence = clip.getItemAt(0)?.text ?: return PasteResult.INVALID
        if (rawSeq.isBlank() || rawSeq.length > EosQsThemeCodec.MAX_PAYLOAD_CHARS) {
            return PasteResult.INVALID
        }
        return if (applyShareCode(rawSeq.toString())) {
            PasteResult.APPLIED
        } else {
            PasteResult.INVALID
        }
    }

    fun saveCurrentTheme(name: String): Boolean {
        return saveSpecUnderName(_themeSpec.value.normalized(), name)
    }

    private fun saveSpecUnderName(spec: EosQsThemeSpec, name: String): Boolean {
        val cleanName = EosQsThemeCodec.sanitizeThemeName(name) ?: return false
        val entry = SavedQsTheme(
            name = cleanName,
            shareCode = EosQsThemeCodec.exportShareCode(spec),
            presetId = spec.preset.id,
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
        val cur = _themeSpec.value
        pw.println(
            "EosQsThemeRepository(preset=${cur.preset.name}, " +
                "colsOverride=${cur.columnsOverride ?: "auto"}, height=${cur.tileHeightDp}dp, " +
                "fill=${cur.fillStyle.key}, shape=${cur.iconShapeKey}, " +
                "label=${cur.labelMode.key}, spans=${cur.tileSpans.size}, " +
                "saved=${_savedThemes.value.size})",
        )
    }

    private fun activeClipboardManager(): ClipboardManager? {
        val targetContext = runCatching { userTracker.userContext }.getOrNull() ?: context
        return targetContext.getSystemService(ClipboardManager::class.java)
            ?: context.getSystemService(ClipboardManager::class.java)
    }

    private fun cancelPendingWrite() {
        synchronized(writeLock) {
            pendingWriteCancel?.run()
            pendingWriteCancel = null
        }
    }

    private fun hasPendingWrite(): Boolean =
        synchronized(writeLock) { pendingWriteCancel != null } || inFlightWrites.get() > 0

    private fun applySpecImmediate(next: EosQsThemeSpec, clearColumnsIfNull: Boolean) {
        val norm = next.normalized()
        _themeSpec.value = norm
        cancelPendingWrite()
        val seq = writeSeq.incrementAndGet()
        val targetUser = userTracker.userId
        inFlightWrites.incrementAndGet()
        backgroundExecutor.execute {
            try {
                if (writeSeq.get() == seq) {
                    persistSpecSync(norm, targetUser, clearColumnsIfNull)
                }
            } finally {
                inFlightWrites.decrementAndGet()
            }
        }
    }

    private fun scheduleDebouncedPersist(norm: EosQsThemeSpec, targetUser: Int) {
        val seq = writeSeq.incrementAndGet()
        synchronized(writeLock) {
            pendingWriteCancel?.run()
            pendingWriteCancel = backgroundExecutor.executeDelayed(
                {
                    synchronized(writeLock) { pendingWriteCancel = null }
                    inFlightWrites.incrementAndGet()
                    try {
                        if (writeSeq.get() == seq) {
                            persistSpecSync(norm, targetUser, clearColumnsIfNull = false)
                        }
                    } finally {
                        inFlightWrites.decrementAndGet()
                    }
                },
                WRITE_DEBOUNCE_MS,
            )
        }
    }

    private fun persistSpecSync(
        norm: EosQsThemeSpec,
        userId: Int,
        clearColumnsIfNull: Boolean,
    ) {
        // Always persist JSON spec BEFORE EOS_QS_PRESET so observers never see a mismatched
        // preset key pointing at a stale JSON spec.
        val json = EosQsThemeCodec.encode(norm)
        systemSettings.putStringForUser(Settings.System.EOS_QS_THEME_SPEC, json, userId)
        systemSettings.putIntForUser(Settings.System.EOS_QS_PRESET, norm.preset.id, userId)

        val panelStyle = if (norm.preset == EosQsPreset.CLASSIC) 1 else 0
        if (readSystemNullableInt(Settings.System.QS_PANEL_STYLE, userId) != panelStyle) {
            systemSettings.putIntForUser(Settings.System.QS_PANEL_STYLE, panelStyle, userId)
        }

        val currentCols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
        if (norm.columnsOverride != null) {
            if (currentCols != norm.columnsOverride) {
                systemSettings.putIntForUser(
                    Settings.System.QS_TILES_COLUMNS,
                    norm.columnsOverride,
                    userId,
                )
            }
        } else if (clearColumnsIfNull && currentCols != null) {
            systemSettings.putStringForUser(Settings.System.QS_TILES_COLUMNS, null, userId)
        }

        val currentShape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
        if (currentShape != norm.iconShapeKey) {
            systemSettings.putStringForUser(
                Settings.System.QS_TILE_ICON_SHAPE,
                norm.iconShapeKey,
                userId,
            )
        }

        val targetHide = if (norm.labelMode == QsLabelMode.HIDDEN) 1 else 0
        val currentHide = readSystemInt(Settings.System.QS_TILE_LABEL_HIDE, 0, userId)
        if (currentHide != targetHide) {
            systemSettings.putIntForUser(Settings.System.QS_TILE_LABEL_HIDE, targetHide, userId)
        }

        val currentVolMode = readSystemNullableInt(Settings.System.QS_SHOW_VOLUME_SLIDER, userId)
        if (currentVolMode != null && currentVolMode != VOLUME_MODE_OFF) {
            lastNonZeroVolumeModeByUser.put(userId, currentVolMode)
        }
        val storedLast = lastNonZeroVolumeModeByUser.get(userId, VOLUME_MODE_DEFAULT_BELOW)
        if (!norm.showVolumeSlider) {
            if (currentVolMode != VOLUME_MODE_OFF) {
                systemSettings.putIntForUser(
                    Settings.System.QS_SHOW_VOLUME_SLIDER,
                    VOLUME_MODE_OFF,
                    userId,
                )
            }
        } else if (currentVolMode == VOLUME_MODE_OFF) {
            systemSettings.putIntForUser(
                Settings.System.QS_SHOW_VOLUME_SLIDER,
                storedLast,
                userId,
            )
        }

        val targetBrightnessPos = if (norm.brightnessSliderAtTop) 0 else 1
        val currentBrightnessPos = readSecureNullableInt(
            Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
            userId,
        )
        if (currentBrightnessPos != targetBrightnessPos) {
            secureSettings.putIntForUser(
                Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                targetBrightnessPos,
                userId,
            )
        }
    }

    private fun handleSettingsChange(userId: Int, changedKeys: Set<String>) {
        if (Settings.System.EOS_QS_SAVED_THEMES in changedKeys) {
            reloadSavedThemes(userId)
        }
        // Ignore self-echo or intermediate notifications while a write is pending or in-flight.
        if (hasPendingWrite()) return

        val onlyLegacyChanged = changedKeys.isNotEmpty() &&
            Settings.System.EOS_QS_PRESET !in changedKeys &&
            Settings.System.EOS_QS_THEME_SPEC !in changedKeys &&
            Settings.System.EOS_QS_SAVED_THEMES !in changedKeys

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
                if (volMode != VOLUME_MODE_OFF) {
                    lastNonZeroVolumeModeByUser.put(userId, volMode)
                }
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
                val nextCols = cols?.coerceIn(
                    EosQsThemeSpec.MIN_COLUMNS,
                    EosQsThemeSpec.MAX_COLUMNS,
                )
                if (nextCols != updated.columnsOverride) {
                    updated = updated.copy(columnsOverride = nextCols)
                    changed = true
                }
            }
            if (Settings.System.QS_TILE_ICON_SHAPE in changedKeys) {
                val shape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
                if (EosQsIconShapeCatalog.isKnownKey(shape) && shape != updated.iconShapeKey) {
                    updated = updated.copy(iconShapeKey = shape!!)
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
                val seq = writeSeq.incrementAndGet()
                inFlightWrites.incrementAndGet()
                try {
                    if (writeSeq.get() == seq) {
                        val json = EosQsThemeCodec.encode(norm)
                        systemSettings.putStringForUser(
                            Settings.System.EOS_QS_THEME_SPEC,
                            json,
                            userId,
                        )
                        systemSettings.putIntForUser(
                            Settings.System.EOS_QS_PRESET,
                            norm.preset.id,
                            userId,
                        )
                    }
                } finally {
                    inFlightWrites.decrementAndGet()
                }
            }
            return
        }

        reloadSpec(userId, changedKeys)
    }

    private fun reloadAll(userId: Int) {
        reloadSpec(userId, emptySet())
        reloadSavedThemes(userId)
    }

    private fun reloadSavedThemes(userId: Int) {
        val raw = readSystemString(Settings.System.EOS_QS_SAVED_THEMES, userId)
        _savedThemes.value = EosQsThemeCodec.decodeSavedThemes(raw)
    }

    private fun reloadSpec(userId: Int, changedKeys: Set<String>) {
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
            if (cols != null) next = next.copy(columnsOverride = cols)

            val shape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
            if (EosQsIconShapeCatalog.isKnownKey(shape)) {
                next = next.copy(iconShapeKey = shape!!)
            }

            val hideLabel = readSystemNullableInt(Settings.System.QS_TILE_LABEL_HIDE, userId)
            if (hideLabel == 1) next = next.copy(labelMode = QsLabelMode.HIDDEN)

            val volMode = readSystemNullableInt(Settings.System.QS_SHOW_VOLUME_SLIDER, userId)
            if (volMode != null) {
                if (volMode != VOLUME_MODE_OFF) {
                    lastNonZeroVolumeModeByUser.put(userId, volMode)
                }
                next = next.copy(showVolumeSlider = volMode != VOLUME_MODE_OFF)
            }

            val brightnessPos = readSecureNullableInt(
                Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                userId,
            )
            if (brightnessPos != null) {
                next = next.copy(brightnessSliderAtTop = brightnessPos == 0)
            }
        } else if (Settings.System.EOS_QS_PRESET in changedKeys &&
            Settings.System.EOS_QS_THEME_SPEC !in changedKeys &&
            rawPresetStr != null &&
            fallbackPreset != next.preset &&
            !hasPendingWrite()
        ) {
            // Only honor a standalone preset change when no spec change occurred alongside it.
            next = EosQsThemeSpec.defaultForPreset(fallbackPreset).copy(
                showVolumeSlider = next.showVolumeSlider,
                brightnessSliderAtTop = next.brightnessSliderAtTop,
            )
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
