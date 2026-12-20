/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.data.repository

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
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
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.shared.model.SavedQsTheme
import com.android.systemui.settings.UserFileManager
import com.android.systemui.settings.UserTracker
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SystemSettings
import java.io.PrintWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Reactive repository owning Expressive QS Studio theme presets, geometry overrides, per-user
 * saved looks (via [UserFileManager]), user-scoped clipboard import/export, and safe bidirectional
 * sync with legacy EOS QS settings.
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
    private val userFileManager: UserFileManager,
) : CoreStartable {

    enum class PasteResult {
        APPLIED,
        INVALID,
    }

    private class UserWriteState {
        val lock = Any()
        val writeSeq = AtomicLong(0L)
        val inFlightWrites = AtomicInteger(0)
        var pendingWriteCancel: Runnable? = null
        val pendingExternalKeys = LinkedHashSet<String>()
    }

    companion object {
        private const val TAG = "EosQsThemeRepository"
        const val WRITE_DEBOUNCE_MS = 120L
        const val PREFS_SAVED_LOOKS = "eos_qs_saved_looks"
        const val KEY_SAVED_LOOKS_JSON = "saved_looks_json"
        private const val VOLUME_MODE_OFF = 0
        private const val VOLUME_MODE_DEFAULT_BELOW = 3

        @Volatile
        private var INSTANCE: EosQsThemeRepository? = null

        @JvmStatic
        fun getOrNull(): EosQsThemeRepository? = INSTANCE

        private val OBSERVED_SYSTEM_KEYS = listOf(
            Settings.System.EOS_QS_PRESET,
            Settings.System.EOS_QS_THEME_SPEC,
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

    private val _qsRequestsGlass = MutableStateFlow(false)
    val qsRequestsGlass: StateFlow<Boolean> = _qsRequestsGlass.asStateFlow()

    fun isTileGlassRequested(): Boolean = _themeSpec.value.fillStyle == QsFillStyle.GLASS

    private fun publishThemeSpec(next: EosQsThemeSpec) {
        _themeSpec.value = next
        _qsRequestsGlass.value = next.fillStyle == QsFillStyle.GLASS
    }

    private inline fun updateThemeSpec(crossinline block: (EosQsThemeSpec) -> EosQsThemeSpec) {
        _themeSpec.update { current -> block(current) }
        _qsRequestsGlass.value = _themeSpec.value.fillStyle == QsFillStyle.GLASS
    }

    private val _savedThemes = MutableStateFlow<List<SavedQsTheme>>(emptyList())
    val savedThemes: StateFlow<List<SavedQsTheme>> = _savedThemes.asStateFlow()
    private val savedThemesLock = Any()
    private val savedThemesPersistDiskLock = Any()
    private var loadedSavedThemesUserId: Int = UserHandle.USER_NULL
    private var savedThemesMutationGeneration: Long = 0L
    private val latestSavedThemesPersistGenByUser = HashMap<Int, Long>()

    private val userStates = ConcurrentHashMap<Int, UserWriteState>()
    // Accessed exclusively on backgroundExecutor.
    private val lastNonZeroVolumeModeByUser = SparseIntArray()

    @Volatile
    private var isStarted: Boolean = false
    private var unlockReceiverRegistered: Boolean = false

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isStarted || intent?.action != Intent.ACTION_USER_UNLOCKED) return
            val unlockedUser = intent.getIntExtra(Intent.EXTRA_USER_HANDLE, userTracker.userId)
            val expectedGen = synchronized(savedThemesLock) {
                if (loadedSavedThemesUserId == unlockedUser) return
                savedThemesMutationGeneration
            }
            backgroundExecutor.execute {
                if (isStarted && userTracker.userId == unlockedUser) {
                    reloadSavedThemes(unlockedUser, expectedGen)
                }
            }
        }
    }

    private val settingsObserver = object : ContentObserver(null) {
        override fun onChange(
            selfChange: Boolean,
            uris: Collection<Uri>,
            flags: Int,
            userId: Int,
        ) {
            val activeUser = userTracker.userId
            if (userId != UserHandle.USER_ALL && userId != activeUser) return
            val changedKeys = uris.mapNotNull { it.lastPathSegment }.toSet()
            backgroundExecutor.execute {
                if (isStarted && userTracker.userId == activeUser) {
                    handleSettingsChange(activeUser, changedKeys)
                }
            }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            if (!isStarted) return
            cancelPendingDebouncedWrite(newUser)
            val expectedGen = synchronized(savedThemesLock) {
                if (loadedSavedThemesUserId != newUser) {
                    loadedSavedThemesUserId = UserHandle.USER_NULL
                    savedThemesMutationGeneration++
                    _savedThemes.value = emptyList()
                }
                savedThemesMutationGeneration
            }
            backgroundExecutor.execute {
                if (isStarted && userTracker.userId == newUser) {
                    reloadAll(newUser, expectedGen)
                }
            }
        }
    }

    private fun stateForUser(userId: Int): UserWriteState =
        userStates.computeIfAbsent(userId) { UserWriteState() }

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
        unlockReceiverRegistered = runCatching {
            context.registerReceiverAsUser(
                userUnlockedReceiver,
                UserHandle.ALL,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                null,
                null,
            )
            true
        }.getOrDefault(false)
        val initialUser = userTracker.userId
        val expectedGen = synchronized(savedThemesLock) {
            loadedSavedThemesUserId = UserHandle.USER_NULL
            savedThemesMutationGeneration++
            savedThemesMutationGeneration
        }
        backgroundExecutor.execute {
            if (isStarted && userTracker.userId == initialUser) {
                reloadAll(initialUser, expectedGen)
            }
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        synchronized(savedThemesLock) {
            loadedSavedThemesUserId = UserHandle.USER_NULL
            savedThemesMutationGeneration++
        }
        for (uState in userStates.values) {
            synchronized(uState.lock) {
                uState.pendingWriteCancel?.run()
                uState.pendingWriteCancel = null
                uState.pendingExternalKeys.clear()
            }
            uState.writeSeq.incrementAndGet()
        }
        if (INSTANCE === this) {
            INSTANCE = null
        }
        systemSettings.unregisterContentObserverAsync(settingsObserver)
        secureSettings.unregisterContentObserverAsync(settingsObserver)
        userTracker.removeCallback(userTrackerCallback)
        if (unlockReceiverRegistered) {
            unlockReceiverRegistered = false
            runCatching { context.unregisterReceiver(userUnlockedReceiver) }
        }
    }

    @VisibleForTesting
    fun onSettingsChangedForTesting(changedKeys: Set<String>) {
        val activeUser = userTracker.userId
        backgroundExecutor.execute {
            if (isStarted) {
                handleSettingsChange(activeUser, changedKeys)
            }
        }
    }

    fun selectPreset(preset: EosQsPreset) {
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            next = EosQsThemeSpec.defaultForPreset(preset).copy(
                columnsOverride = current.columnsOverride,
                showVolumeSlider = current.showVolumeSlider,
                brightnessSliderAtTop = current.brightnessSliderAtTop,
                tileSpans = current.tileSpans,
                customChrome = preset != EosQsPreset.EXPRESSIVE,
            ).normalized()
            next
        }
        applySpecImmediate(next, clearColumnsIfNull = false)
    }

    /**
     * Applies an interactive Studio chrome/style edit immediately, marking [customChrome] true
     * when any visual chrome property is edited.
     */
    fun updateSpecNow(
        markCustomChrome: Boolean = true,
        transform: (EosQsThemeSpec) -> EosQsThemeSpec,
    ) {
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            val transformed = transform(current)
            val withChrome = if (markCustomChrome) {
                transformed.copy(customChrome = true)
            } else {
                transformed
            }
            next = withChrome.normalized()
            next
        }
        applySpecImmediate(next, clearColumnsIfNull = false)
    }

    fun updateSpec(transform: (EosQsThemeSpec) -> EosQsThemeSpec) {
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            next = transform(current).copy(customChrome = true).normalized()
            next
        }
        scheduleDebouncedPersist(next, userTracker.userId)
    }

    fun clearColumnsOverride() {
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            next = current.copy(columnsOverride = null).normalized()
            next
        }
        applySpecImmediate(next, clearColumnsIfNull = true)
    }

    fun clearTileSpan(tileSpec: String) {
        var modified = false
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            if (!current.tileSpans.containsKey(tileSpec)) {
                next = current
                current
            } else {
                modified = true
                val updated = LinkedHashMap(current.tileSpans).apply { remove(tileSpec) }
                next = current.copy(tileSpans = updated)
                next
            }
        }
        if (modified) {
            applySpecImmediate(next, clearColumnsIfNull = false)
        }
    }

    fun clearAllTileSpans() {
        var modified = false
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            if (current.tileSpans.isEmpty()) {
                next = current
                current
            } else {
                modified = true
                next = current.copy(tileSpans = emptyMap())
                next
            }
        }
        if (modified) {
            applySpecImmediate(next, clearColumnsIfNull = false)
        }
    }

    fun retainTileSpans(activeSpecs: Set<String>) {
        var modified = false
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            val filtered = current.tileSpans.filterKeys { it in activeSpecs }
            if (filtered.size == current.tileSpans.size) {
                next = current
                current
            } else {
                modified = true
                next = current.copy(tileSpans = filtered)
                next
            }
        }
        if (modified) {
            applySpecImmediate(next, clearColumnsIfNull = false)
        }
    }

    fun resetCurrentPreset() {
        var hadColumnsOverride = false
        lateinit var next: EosQsThemeSpec
        updateThemeSpec { current ->
            hadColumnsOverride = current.columnsOverride != null
            next = EosQsThemeSpec.defaultForPreset(current.preset).copy(
                columnsOverride = null,
                showVolumeSlider = current.showVolumeSlider,
                brightnessSliderAtTop = current.brightnessSliderAtTop,
                customChrome = current.preset != EosQsPreset.EXPRESSIVE,
            ).normalized()
            next
        }
        applySpecImmediate(next, clearColumnsIfNull = hadColumnsOverride)
    }

    fun applyShareCode(code: String): Boolean {
        val parsed = EosQsThemeCodec.importShareCode(code) ?: return false
        val norm = parsed.normalized()
        publishThemeSpec(norm)
        applySpecImmediate(norm, clearColumnsIfNull = false)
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
        // Inspect raw item.text directly without coerceToText to avoid content:// URI resolution.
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
        val userId = userTracker.userId
        val entry = SavedQsTheme(
            name = cleanName,
            shareCode = EosQsThemeCodec.exportShareCode(spec),
            presetId = spec.preset.id,
        )
        val encoded: String
        val persistGen: Long
        synchronized(savedThemesLock) {
            val baseList = if (loadedSavedThemesUserId == userId) {
                _savedThemes.value
            } else {
                loadSavedThemesSnapshotForUserLocked(userId) ?: return false
            }
            val filtered = baseList.filterNot { it.name.equals(cleanName, ignoreCase = true) }
            val updated = (listOf(entry) + filtered).take(EosQsThemeCodec.MAX_SAVED_THEMES)
            _savedThemes.value = updated
            loadedSavedThemesUserId = userId
            savedThemesMutationGeneration++
            persistGen = savedThemesMutationGeneration
            latestSavedThemesPersistGenByUser[userId] = persistGen
            encoded = EosQsThemeCodec.encodeSavedThemesCompact(updated)
        }
        backgroundExecutor.execute {
            persistSavedThemesPrefs(userId, encoded, persistGen)
        }
        return true
    }

    fun applySavedTheme(theme: SavedQsTheme): Boolean = applyShareCode(theme.shareCode)

    fun deleteSavedTheme(name: String): Boolean {
        val userId = userTracker.userId
        val encoded: String
        val persistGen: Long
        synchronized(savedThemesLock) {
            val baseList = if (loadedSavedThemesUserId == userId) {
                _savedThemes.value
            } else {
                loadSavedThemesSnapshotForUserLocked(userId) ?: return false
            }
            val updated = baseList.filterNot { it.name.equals(name, ignoreCase = true) }
            if (updated.size == baseList.size) {
                loadedSavedThemesUserId = userId
                _savedThemes.value = baseList
                return false
            }
            _savedThemes.value = updated
            loadedSavedThemesUserId = userId
            savedThemesMutationGeneration++
            persistGen = savedThemesMutationGeneration
            latestSavedThemesPersistGenByUser[userId] = persistGen
            encoded = EosQsThemeCodec.encodeSavedThemesCompact(updated)
        }
        backgroundExecutor.execute {
            persistSavedThemesPrefs(userId, encoded, persistGen)
        }
        return true
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        val cur = _themeSpec.value
        pw.println(
            "EosQsThemeRepository(preset=${cur.preset.name}, customChrome=${cur.customChrome}, " +
                "colsOverride=${cur.columnsOverride ?: "auto"}, height=${cur.tileHeightDp}dp, " +
                "fill=${cur.fillStyle.key}, shape=${cur.iconShapeKey}, " +
                "label=${cur.labelMode.key}, spans=${cur.tileSpans.size}, " +
                "saved=${_savedThemes.value.size})",
        )
    }

    private fun activeClipboardManager(): ClipboardManager? =
        runCatching {
            userTracker.userContext.getSystemService(ClipboardManager::class.java)
        }.getOrNull()

    private fun cancelPendingDebouncedWrite(userId: Int) {
        val uState = stateForUser(userId)
        synchronized(uState.lock) {
            uState.pendingWriteCancel?.run()
            uState.pendingWriteCancel = null
        }
        uState.writeSeq.incrementAndGet()
    }

    private fun hasPendingWrite(userId: Int): Boolean {
        val uState = stateForUser(userId)
        return synchronized(uState.lock) { uState.pendingWriteCancel != null } ||
            uState.inFlightWrites.get() > 0
    }

    private fun applySpecImmediate(next: EosQsThemeSpec, clearColumnsIfNull: Boolean) {
        val norm = next.normalized()
        publishThemeSpec(norm)
        val targetUser = userTracker.userId
        val uState = stateForUser(targetUser)
        cancelPendingDebouncedWrite(targetUser)
        val seq = uState.writeSeq.incrementAndGet()
        uState.inFlightWrites.incrementAndGet()
        backgroundExecutor.execute {
            try {
                if (uState.writeSeq.get() == seq) {
                    persistSpecSync(norm, targetUser, clearColumnsIfNull)
                }
            } finally {
                onWriteCompleted(targetUser, uState)
            }
        }
    }

    private fun scheduleDebouncedPersist(norm: EosQsThemeSpec, targetUser: Int) {
        val uState = stateForUser(targetUser)
        val seq = uState.writeSeq.incrementAndGet()
        synchronized(uState.lock) {
            uState.pendingWriteCancel?.run()
            var selfCancel: Runnable? = null
            selfCancel = backgroundExecutor.executeDelayed(
                {
                    synchronized(uState.lock) {
                        if (uState.pendingWriteCancel === selfCancel) {
                            uState.pendingWriteCancel = null
                        }
                    }
                    uState.inFlightWrites.incrementAndGet()
                    try {
                        if (uState.writeSeq.get() == seq) {
                            persistSpecSync(norm, targetUser, clearColumnsIfNull = false)
                        }
                    } finally {
                        onWriteCompleted(targetUser, uState)
                    }
                },
                WRITE_DEBOUNCE_MS,
            )
            uState.pendingWriteCancel = selfCancel
        }
    }

    private fun onWriteCompleted(userId: Int, uState: UserWriteState) {
        val remaining = uState.inFlightWrites.decrementAndGet()
        if (remaining > 0) return
        val pendingKeys: Set<String> = synchronized(uState.lock) {
            if (uState.pendingWriteCancel != null || uState.pendingExternalKeys.isEmpty()) {
                emptySet()
            } else {
                val copy = LinkedHashSet(uState.pendingExternalKeys)
                uState.pendingExternalKeys.clear()
                copy
            }
        }
        if (pendingKeys.isNotEmpty() && isStarted && userTracker.userId == userId) {
            handleSettingsChange(userId, pendingKeys)
        }
    }

    private fun persistSpecSync(
        norm: EosQsThemeSpec,
        userId: Int,
        clearColumnsIfNull: Boolean,
    ) {
        val json = EosQsThemeCodec.encode(norm)
        if (readSystemString(Settings.System.EOS_QS_THEME_SPEC, userId) != json) {
            putSystemStringSafe(Settings.System.EOS_QS_THEME_SPEC, json, userId)
        }
        if (readSystemNullableInt(Settings.System.EOS_QS_PRESET, userId) != norm.preset.id) {
            putSystemIntSafe(Settings.System.EOS_QS_PRESET, norm.preset.id, userId)
        }

        val panelStyle = if (norm.preset == EosQsPreset.CLASSIC) 1 else 0
        if (readSystemInt(Settings.System.QS_PANEL_STYLE, 0, userId) != panelStyle) {
            putSystemIntSafe(Settings.System.QS_PANEL_STYLE, panelStyle, userId)
        }

        val currentCols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
        if (norm.columnsOverride != null) {
            if (currentCols != norm.columnsOverride) {
                putSystemIntSafe(Settings.System.QS_TILES_COLUMNS, norm.columnsOverride, userId)
            }
        } else if (clearColumnsIfNull && currentCols != null) {
            putSystemStringSafe(Settings.System.QS_TILES_COLUMNS, null, userId)
        }

        val currentShape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
        if (norm.customChrome && currentShape != norm.iconShapeKey) {
            putSystemStringSafe(Settings.System.QS_TILE_ICON_SHAPE, norm.iconShapeKey, userId)
        }

        val targetHide = if (norm.labelMode == QsLabelMode.HIDDEN) 1 else 0
        val currentHide = readSystemInt(Settings.System.QS_TILE_LABEL_HIDE, 0, userId)
        if (norm.customChrome && currentHide != targetHide) {
            putSystemIntSafe(Settings.System.QS_TILE_LABEL_HIDE, targetHide, userId)
        }

        val currentVolMode = readSystemNullableInt(Settings.System.QS_SHOW_VOLUME_SLIDER, userId)
        if (currentVolMode != null && currentVolMode != VOLUME_MODE_OFF) {
            lastNonZeroVolumeModeByUser.put(userId, currentVolMode)
        }
        val storedLast = lastNonZeroVolumeModeByUser.get(userId, VOLUME_MODE_DEFAULT_BELOW)
        if (!norm.showVolumeSlider) {
            if (currentVolMode != VOLUME_MODE_OFF) {
                putSystemIntSafe(Settings.System.QS_SHOW_VOLUME_SLIDER, VOLUME_MODE_OFF, userId)
            }
        } else if (currentVolMode == VOLUME_MODE_OFF) {
            putSystemIntSafe(Settings.System.QS_SHOW_VOLUME_SLIDER, storedLast, userId)
        }

        val targetBrightnessPos = if (norm.brightnessSliderAtTop) 0 else 1
        val currentBrightnessPos = readSecureNullableInt(
            Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
            userId,
        )
        if (currentBrightnessPos != targetBrightnessPos) {
            putSecureIntSafe(
                Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                targetBrightnessPos,
                userId,
            )
        }
    }

    private fun handleSettingsChange(userId: Int, changedKeys: Set<String>) {
        if (hasPendingWrite(userId)) {
            val uState = stateForUser(userId)
            synchronized(uState.lock) {
                uState.pendingExternalKeys.addAll(changedKeys)
            }
            return
        }

        val onlyLegacyChanged = changedKeys.isNotEmpty() &&
            Settings.System.EOS_QS_PRESET !in changedKeys &&
            Settings.System.EOS_QS_THEME_SPEC !in changedKeys

        if (onlyLegacyChanged) {
            var changed = false
            lateinit var norm: EosQsThemeSpec
            updateThemeSpec { current ->
                var updated = current
                if (Settings.System.QS_PANEL_STYLE in changedKeys) {
                    val panelStyle = readSystemInt(Settings.System.QS_PANEL_STYLE, 0, userId)
                    if (panelStyle == 1 && updated.preset != EosQsPreset.CLASSIC) {
                        updated = EosQsThemeSpec.defaultForPreset(EosQsPreset.CLASSIC).copy(
                            columnsOverride = updated.columnsOverride,
                            showVolumeSlider = updated.showVolumeSlider,
                            brightnessSliderAtTop = updated.brightnessSliderAtTop,
                            tileSpans = updated.tileSpans,
                            customChrome = true,
                        )
                        changed = true
                    } else if (panelStyle == 0 && updated.preset == EosQsPreset.CLASSIC) {
                        updated = EosQsThemeSpec.defaultForPreset(EosQsPreset.EXPRESSIVE).copy(
                            columnsOverride = updated.columnsOverride,
                            showVolumeSlider = updated.showVolumeSlider,
                            brightnessSliderAtTop = updated.brightnessSliderAtTop,
                            tileSpans = updated.tileSpans,
                            customChrome = false,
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
                    val pos = readSecureInt(
                        Settings.Secure.QS_BRIGHTNESS_SLIDER_POSITION,
                        0,
                        userId,
                    )
                    val atTop = pos == 0
                    if (atTop != updated.brightnessSliderAtTop) {
                        updated = updated.copy(brightnessSliderAtTop = atTop)
                        changed = true
                    }
                }
                if (Settings.System.QS_TILES_COLUMNS in changedKeys) {
                    val cols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
                    val nextCols = when {
                        cols == null -> null
                        cols > EosQsThemeSpec.MAX_COLUMNS -> null
                        else -> cols.coerceAtLeast(EosQsThemeSpec.MIN_COLUMNS)
                    }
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
                        if (updated.customChrome || updated.preset == EosQsPreset.CLASSIC) {
                            QsLabelMode.HIDDEN
                        } else {
                            updated.labelMode
                        }
                    } else if (updated.labelMode == QsLabelMode.HIDDEN) {
                        if (updated.preset == EosQsPreset.CLASSIC) {
                            QsLabelMode.BELOW
                        } else {
                            QsLabelMode.INSIDE
                        }
                    } else {
                        updated.labelMode
                    }
                    if (targetLabel != updated.labelMode) {
                        updated = updated.copy(
                            labelMode = targetLabel,
                            customChrome = updated.customChrome || targetLabel == QsLabelMode.BELOW,
                        )
                        changed = true
                    }
                }
                norm = if (changed) updated.normalized() else current
                norm
            }

            if (changed) {
                val uState = stateForUser(userId)
                val seq = uState.writeSeq.incrementAndGet()
                uState.inFlightWrites.incrementAndGet()
                try {
                    if (uState.writeSeq.get() == seq) {
                        val json = EosQsThemeCodec.encode(norm)
                        if (readSystemString(Settings.System.EOS_QS_THEME_SPEC, userId) != json) {
                            putSystemStringSafe(Settings.System.EOS_QS_THEME_SPEC, json, userId)
                        }
                        if (readSystemNullableInt(Settings.System.EOS_QS_PRESET, userId) !=
                            norm.preset.id
                        ) {
                            putSystemIntSafe(Settings.System.EOS_QS_PRESET, norm.preset.id, userId)
                        }
                    }
                } finally {
                    onWriteCompleted(userId, uState)
                }
            }
            return
        }

        reloadSpec(userId, changedKeys)
    }

    private fun reloadAll(userId: Int, expectedSavedThemesGen: Long) {
        reloadSpec(userId, emptySet())
        reloadSavedThemes(userId, expectedSavedThemesGen)
    }

    private fun loadSavedThemesSnapshotForUserLocked(userId: Int): List<SavedQsTheme>? {
        val prefs = runCatching {
            userFileManager.getSharedPreferences(PREFS_SAVED_LOOKS, Context.MODE_PRIVATE, userId)
        }.getOrNull() ?: return null
        val storedJson = prefs.getString(KEY_SAVED_LOOKS_JSON, null)
        if (!storedJson.isNullOrBlank()) {
            return EosQsThemeCodec.decodeSavedThemes(storedJson)
        }
        val legacyRaw = readSystemString(Settings.System.EOS_QS_SAVED_THEMES, userId)
        if (!legacyRaw.isNullOrBlank()) {
            return EosQsThemeCodec.decodeSavedThemes(legacyRaw)
        }
        return emptyList()
    }

    private fun reloadSavedThemes(userId: Int, expectedGen: Long) {
        synchronized(savedThemesLock) {
            if (!isStarted ||
                userTracker.userId != userId ||
                savedThemesMutationGeneration != expectedGen
            ) {
                return
            }
        }
        val prefs = runCatching {
            userFileManager.getSharedPreferences(PREFS_SAVED_LOOKS, Context.MODE_PRIVATE, userId)
        }.getOrNull()
        val storedJson = prefs?.getString(KEY_SAVED_LOOKS_JSON, null)
        val loadedList: List<SavedQsTheme>
        var migratedLegacyToCommit: List<SavedQsTheme>? = null
        if (!storedJson.isNullOrBlank()) {
            loadedList = EosQsThemeCodec.decodeSavedThemes(storedJson)
        } else {
            val legacyRaw = readSystemString(Settings.System.EOS_QS_SAVED_THEMES, userId)
            if (!legacyRaw.isNullOrBlank()) {
                loadedList = EosQsThemeCodec.decodeSavedThemes(legacyRaw)
                migratedLegacyToCommit = loadedList
            } else {
                loadedList = emptyList()
            }
        }

        if (migratedLegacyToCommit != null && prefs != null && migratedLegacyToCommit.isNotEmpty()) {
            val stillCurrent = synchronized(savedThemesLock) {
                isStarted &&
                    userTracker.userId == userId &&
                    savedThemesMutationGeneration == expectedGen
            }
            if (stillCurrent) {
                val committed = synchronized(savedThemesPersistDiskLock) {
                    runCatching {
                        prefs.edit()
                            .putString(
                                KEY_SAVED_LOOKS_JSON,
                                EosQsThemeCodec.encodeSavedThemesCompact(migratedLegacyToCommit),
                            )
                            .commit()
                    }.getOrDefault(false)
                }
                if (committed) {
                    putSystemStringSafe(Settings.System.EOS_QS_SAVED_THEMES, null, userId)
                }
            }
        } else if (migratedLegacyToCommit != null && prefs != null) {
            putSystemStringSafe(Settings.System.EOS_QS_SAVED_THEMES, null, userId)
        }

        synchronized(savedThemesLock) {
            if (!isStarted ||
                userTracker.userId != userId ||
                savedThemesMutationGeneration != expectedGen
            ) {
                return
            }
            _savedThemes.value = loadedList
            loadedSavedThemesUserId = if (prefs != null) userId else UserHandle.USER_NULL
        }
    }

    private fun persistSavedThemesPrefs(userId: Int, encoded: String, persistGen: Long) {
        synchronized(savedThemesPersistDiskLock) {
            val isLatestForUser = synchronized(savedThemesLock) {
                latestSavedThemesPersistGenByUser[userId] == persistGen
            }
            if (!isLatestForUser) return
            runCatching {
                val prefs = userFileManager.getSharedPreferences(
                    PREFS_SAVED_LOOKS,
                    Context.MODE_PRIVATE,
                    userId,
                )
                prefs.edit().putString(KEY_SAVED_LOOKS_JSON, encoded).apply()
            }.onFailure {
                Log.w(TAG, "Failed persisting saved looks for user $userId", it)
            }
        }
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
            EosQsThemeSpec.defaultForPreset(fallbackPreset).copy(
                customChrome = fallbackPreset != EosQsPreset.EXPRESSIVE,
            )
        }

        if (rawSpecStr.isNullOrBlank()) {
            val cols = readSystemNullableInt(Settings.System.QS_TILES_COLUMNS, userId)
            if (cols != null && cols <= EosQsThemeSpec.MAX_COLUMNS) {
                next = next.copy(columnsOverride = cols)
            }

            val shape = readSystemString(Settings.System.QS_TILE_ICON_SHAPE, userId)
            if (EosQsIconShapeCatalog.isKnownKey(shape)) {
                next = next.copy(iconShapeKey = shape!!)
            }

            val hideLabel = readSystemNullableInt(Settings.System.QS_TILE_LABEL_HIDE, userId)
            if (hideLabel == 1 && fallbackPreset == EosQsPreset.CLASSIC) {
                next = next.copy(labelMode = QsLabelMode.HIDDEN)
            }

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
            !hasPendingWrite(userId)
        ) {
            next = EosQsThemeSpec.defaultForPreset(fallbackPreset).copy(
                columnsOverride = next.columnsOverride,
                showVolumeSlider = next.showVolumeSlider,
                brightnessSliderAtTop = next.brightnessSliderAtTop,
                tileSpans = next.tileSpans,
                customChrome = fallbackPreset != EosQsPreset.EXPRESSIVE,
            )
        }

        val normalized = next.normalized()
        if (_themeSpec.value != normalized) {
            publishThemeSpec(normalized)
        }
    }

    private fun putSystemIntSafe(key: String, value: Int, userId: Int) {
        runCatching { systemSettings.putIntForUser(key, value, userId) }
            .onFailure { Log.w(TAG, "Failed writing system int $key for user $userId", it) }
    }

    private fun putSystemStringSafe(key: String, value: String?, userId: Int) {
        runCatching { systemSettings.putStringForUser(key, value, userId) }
            .onFailure { Log.w(TAG, "Failed writing system string $key for user $userId", it) }
    }

    private fun putSecureIntSafe(key: String, value: Int, userId: Int) {
        runCatching { secureSettings.putIntForUser(key, value, userId) }
            .onFailure { Log.w(TAG, "Failed writing secure int $key for user $userId", it) }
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
