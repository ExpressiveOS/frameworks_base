/*
* Copyright (C) 2023-2024 The risingOS Android Project
* Copyright (C) 2025 The AxionAOSP Project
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

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionLegacyHelper
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MediaSessionManagerHelper private constructor(private val context: Context) {

    interface MediaMetadataListener {
        fun onMediaMetadataChanged() {}
        fun onPlaybackStateChanged() {}
    }

    private val appContext: Context = context.applicationContext ?: context
    private val _mediaMetadata = MutableStateFlow<MediaMetadata?>(null)
    val mediaMetadata: StateFlow<MediaMetadata?> = _mediaMetadata

    private val _playbackState = MutableStateFlow<PlaybackState?>(null)
    val playbackState: StateFlow<PlaybackState?> = _playbackState

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bgExecutor = Dispatchers.IO.asExecutor()

    @Volatile
    private var lastSavedPackageName: String? = null
    private val mediaSessionManager: MediaSessionManager? =
        appContext.getSystemService(MediaSessionManager::class.java)

    @Volatile
    private var activeController: MediaController? = null
    private val observedControllers = mutableMapOf<MediaController, MediaController.Callback>()
    private val listeners = CopyOnWriteArraySet<MediaMetadataListener>()
    private var sessionListenerRegistered = false

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            mainScope.launch {
                if (listeners.isEmpty()) return@launch
                updateObservedControllers(controllers.orEmpty())
            }
        }

    init {
        mainScope.launch(Dispatchers.IO) {
            lastSavedPackageName = runCatching {
                Settings.System.getStringForUser(
                    appContext.contentResolver,
                    Settings.System.MEDIA_SESSION_LAST_PACKAGE_NAME,
                    UserHandle.USER_CURRENT
                )
            }.getOrNull()
        }
    }

    fun addMediaMetadataListener(listener: MediaMetadataListener) {
        val wasEmpty = listeners.isEmpty()
        listeners.add(listener)
        if (wasEmpty && listeners.isNotEmpty()) {
            startObservingSessions()
        }
        listener.onMediaMetadataChanged()
        listener.onPlaybackStateChanged()
    }

    fun removeMediaMetadataListener(listener: MediaMetadataListener) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            stopObservingSessions()
        }
    }

    private fun startObservingSessions() {
        mainScope.launch {
            if (sessionListenerRegistered || listeners.isEmpty()) return@launch
            val msm = mediaSessionManager ?: return@launch
            val registered = runCatching {
                msm.addOnActiveSessionsChangedListener(
                    null,
                    UserHandle.ALL,
                    bgExecutor,
                    activeSessionsListener
                )
                true
            }.getOrElse { e ->
                Log.w(TAG, "Failed to register active sessions listener", e)
                false
            }
            if (!registered) return@launch
            sessionListenerRegistered = true

            bgExecutor.execute {
                val initial = runCatching {
                    msm.getActiveSessionsForUser(null, UserHandle.ALL)
                }.getOrElse {
                    runCatching { msm.getActiveSessions(null) }.getOrDefault(emptyList())
                }
                mainScope.launch {
                    if (listeners.isNotEmpty() && sessionListenerRegistered) {
                        updateObservedControllers(initial)
                    }
                }
            }
        }
    }

    private fun stopObservingSessions() {
        mainScope.launch {
            if (listeners.isNotEmpty()) return@launch
            if (sessionListenerRegistered) {
                runCatching {
                    mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
                }
                sessionListenerRegistered = false
            }
            clearObservedControllers()
            activeController = null
        }
    }

    private fun clearObservedControllers() {
        observedControllers.forEach { (controller, cb) ->
            runCatching { controller.unregisterCallback(cb) }
        }
        observedControllers.clear()
    }

    private fun updateObservedControllers(controllers: List<MediaController>) {
        // Unregister controllers that are no longer active
        val toRemove = observedControllers.keys.filter { existing ->
            controllers.none { sameSessions(existing, it) }
        }
        for (stale in toRemove) {
            observedControllers.remove(stale)?.let { cb ->
                runCatching { stale.unregisterCallback(cb) }
            }
        }

        // Register callbacks on newly active controllers
        for (controller in controllers) {
            if (observedControllers.keys.none { sameSessions(it, controller) }) {
                val cb = object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        mainScope.launch {
                            if (sameSessions(activeController, controller)) {
                                _mediaMetadata.value = metadata
                                notifyListeners { onMediaMetadataChanged() }
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        mainScope.launch {
                            if (sameSessions(activeController, controller)) {
                                _playbackState.value = state
                                notifyListeners { onPlaybackStateChanged() }
                            }
                            selectActiveController(observedControllers.keys.toList())
                        }
                    }

                    override fun onSessionDestroyed() {
                        mainScope.launch {
                            observedControllers.remove(controller)
                            selectActiveController(observedControllers.keys.toList())
                        }
                    }
                }
                observedControllers[controller] = cb
                runCatching { controller.registerCallback(cb) }
            }
        }

        selectActiveController(controllers)
    }

    private fun selectActiveController(controllers: List<MediaController>) {
        val selected = pickLocalPlayingController(controllers)
        if (!sameSessions(activeController, selected)) {
            activeController = selected
            _mediaMetadata.value = selected?.metadata
            _playbackState.value = selected?.playbackState
            saveLastNonNullPackageName()
            notifyListeners { onMediaMetadataChanged() }
            notifyListeners { onPlaybackStateChanged() }
        }
    }

    private fun pickLocalPlayingController(controllers: List<MediaController>): MediaController? {
        var localController: MediaController? = null
        val remoteSessions = mutableSetOf<String>()
        for (controller in controllers) {
            if (controller.playbackState?.state != PlaybackState.STATE_PLAYING) continue
            val info = controller.playbackInfo ?: continue
            when (info.playbackType) {
                MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE -> {
                    remoteSessions.add(controller.packageName)
                    if (localController?.packageName == controller.packageName) {
                        localController = null
                    }
                }
                MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL -> {
                    if (!remoteSessions.contains(controller.packageName)) {
                        localController = localController ?: controller
                    }
                }
            }
        }
        return localController
    }

    private fun notifyListeners(action: MediaMetadataListener.() -> Unit) {
        listeners.forEach { it.action() }
    }

    fun seekTo(time: Long) {
        activeController?.transportControls?.seekTo(time)
    }

    fun getTotalDuration() = mediaMetadata.value?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    private fun saveLastNonNullPackageName() {
        val pkg = activeController?.packageName?.takeIf { it.isNotEmpty() } ?: return
        if (pkg != lastSavedPackageName) {
            lastSavedPackageName = pkg
            bgExecutor.execute {
                runCatching {
                    Settings.System.putStringForUser(
                        appContext.contentResolver,
                        Settings.System.MEDIA_SESSION_LAST_PACKAGE_NAME,
                        pkg,
                        UserHandle.USER_CURRENT
                    )
                }
            }
        }
    }

    fun getMediaBitmap(): Bitmap? = mediaMetadata.value?.let {
        it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?:
        it.getBitmap(MediaMetadata.METADATA_KEY_ART) ?:
        it.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
    }

    fun getCurrentMediaMetadata(): MediaMetadata? {
        return mediaMetadata.value
    }

    fun getMediaAppIcon(): Drawable? {
        val packageName = activeController?.packageName ?: return null
        return try {
            appContext.packageManager.getApplicationIcon(packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    fun isMediaControllerAvailable() = activeController?.packageName?.isNotEmpty() ?: false

    fun isMediaPlaying() = playbackState.value?.state == PlaybackState.STATE_PLAYING

    fun getMediaControllerPlaybackState(): PlaybackState? {
        return activeController?.playbackState
    }

    private fun sameSessions(a: MediaController?, b: MediaController?): Boolean {
        if (a == b) return true
        if (a == null || b == null) return false
        return a.controlsSameSession(b)
    }

    private fun dispatchMediaKeyWithWakeLockToMediaSession(keycode: Int) {
        val helper = MediaSessionLegacyHelper.getHelper(appContext) ?: return
        var event = KeyEvent(
            SystemClock.uptimeMillis(),
            SystemClock.uptimeMillis(),
            KeyEvent.ACTION_DOWN,
            keycode,
            0
        )
        helper.sendMediaButtonEvent(event, true)
        event = KeyEvent.changeAction(event, KeyEvent.ACTION_UP)
        helper.sendMediaButtonEvent(event, true)
    }

    fun prevSong() {
        dispatchMediaKeyWithWakeLockToMediaSession(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
    }

    fun nextSong() {
        dispatchMediaKeyWithWakeLockToMediaSession(KeyEvent.KEYCODE_MEDIA_NEXT)
    }

    fun toggleMediaPlaybackState() {
        if (isMediaPlaying()) {
            dispatchMediaKeyWithWakeLockToMediaSession(KeyEvent.KEYCODE_MEDIA_PAUSE)
        } else {
            dispatchMediaKeyWithWakeLockToMediaSession(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
    }

    fun launchMediaApp() {
        lastSavedPackageName?.takeIf { it.isNotEmpty() }?.let {
            launchMediaPlayerApp(it)
        }
    }

    fun launchMediaPlayerApp(packageName: String) {
        if (packageName.isNotEmpty()) {
            val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName)
            launchIntent?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            launchIntent?.let { intent ->
                runCatching { appContext.startActivity(intent) }
            }
        }
    }

    companion object {
        private const val TAG = "MediaSessionManagerHelper"

        @Volatile
        private var instance: MediaSessionManagerHelper? = null

        fun getInstance(context: Context): MediaSessionManagerHelper =
            instance ?: synchronized(this) {
                instance ?: MediaSessionManagerHelper(context.applicationContext ?: context)
                    .also { instance = it }
            }
    }
}
