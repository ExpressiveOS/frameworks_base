/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.media

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.testing.TestableLooper
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.internal.logging.InstanceId
import com.android.systemui.SysuiTestCase
import com.android.systemui.common.shared.model.Icon as SysuiIcon
import com.android.systemui.deviceentry.domain.interactor.deviceUnlockedInteractor
import com.android.systemui.eos.EosCompatShadowNativeSystemFonts
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.media.MediaSessionManager
import com.android.systemui.media.controls.shared.model.MediaData
import com.android.systemui.media.controls.util.MediaControllerFactory
import com.android.systemui.media.remedia.data.repository.MediaRepositoryImpl
import com.android.systemui.media.remedia.shared.flag.MediaControlsInComposeFlag
import com.android.systemui.pulse.PulseAudioBridge
import com.android.systemui.pulse.PulseSettingsRepository
import com.android.systemui.settings.UserTracker
import com.android.systemui.testKosmos
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@SmallTest
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    shadows = [
        EosCompatShadowWindowManagerGlobal::class,
        EosCompatShadowNativeSystemFonts::class,
    ]
)
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class MediaRepositoryArtworkBridgeTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private val kosmos = testKosmos()
    private val testDispatcher = StandardTestDispatcher()
    private val applicationScope = CoroutineScope(SupervisorJob() + testDispatcher)
    private val fakeSystemClock = FakeSystemClock()
    private val fakeSettings = FakeSettings(testDispatcher)
    private val mockController = mock<MediaController>()
    private val mockControllerFactory = mock<MediaControllerFactory>()
    private val mockAccessibilityManager = mock<AccessibilityManager>()
    private val sessions = mutableListOf<MediaSession>()

    private lateinit var repository: MediaRepositoryImpl
    private val artEvents = mutableListOf<Drawable?>()
    private val colorEvents = mutableListOf<Int>()
    private val lastArtLatch = AtomicReference<CountDownLatch?>(null)
    private val lastColorLatch = AtomicReference<CountDownLatch?>(null)

    private val listener =
        object : MediaSessionManager.MediaDataListener {
            override fun onAlbumArtChanged(drawable: Drawable?) {
                synchronized(artEvents) { artEvents.add(drawable) }
                lastArtLatch.get()?.countDown()
            }

            override fun onMediaColorsChanged(color: Int) {
                synchronized(colorEvents) { colorEvents.add(color) }
                lastColorLatch.get()?.countDown()
            }
        }

    @Before
    fun setUp() {
        assertThat(MediaControlsInComposeFlag.isEnabled).isTrue()
        MediaSessionManager.get().onAlbumArtChanged(null)
        synchronized(artEvents) { artEvents.clear() }
        synchronized(colorEvents) { colorEvents.clear() }
        // Clear any initial replay on registration, then start fresh.
        val initLatch = CountDownLatch(1)
        lastArtLatch.set(initLatch)
        MediaSessionManager.get().addListener(listener)
        initLatch.await(3, TimeUnit.SECONDS)
        lastArtLatch.set(null)
        synchronized(artEvents) { artEvents.clear() }
        synchronized(colorEvents) { colorEvents.clear() }

        whenever(mockController.playbackState).thenReturn(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                .build()
        )
        whenever(mockControllerFactory.create(any<Context>(), any<MediaSession.Token>()))
            .thenReturn(mockController)
        whenever(mockAccessibilityManager.isEnabled).thenReturn(false)

        repository =
            MediaRepositoryImpl(
                applicationContext = context,
                applicationScope = applicationScope,
                backgroundDispatcher = testDispatcher,
                systemClock = fakeSystemClock,
                secureSettings = fakeSettings,
                mediaControllerFactory = mockControllerFactory,
                deviceUnlockedInteractor = kosmos.deviceUnlockedInteractor,
                accessibilityManager = mockAccessibilityManager,
            )
    }

    @After
    fun tearDown() {
        applicationScope.cancel()
        MediaSessionManager.get().removeListener(listener)
        MediaSessionManager.get().onAlbumArtChanged(null)
        sessions.forEach { runCatching { it.release() } }
        sessions.clear()
    }

    private fun makeBitmap(color: Int = Color.RED): Bitmap {
        return Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    }

    private fun makeMediaData(
        id: Int = 1,
        bitmap: Bitmap? = makeBitmap(),
        active: Boolean = true,
        isPlaying: Boolean = true,
    ): MediaData {
        val artwork = bitmap?.let { Icon.createWithBitmap(it) }
        val session = MediaSession(context, "test_session_$id").also { sessions.add(it) }
        val clickIntent =
            PendingIntent.getActivity(
                context,
                id,
                Intent(Intent.ACTION_MAIN),
                PendingIntent.FLAG_IMMUTABLE,
            )
        return MediaData(
            userId = 0,
            app = "Test Music",
            artist = "Test Artist",
            song = "Test Track $id",
            artwork = artwork,
            clickIntent = clickIntent,
            packageName = context.packageName,
            token = session.sessionToken,
            notificationKey = "test_key_$id",
            isPlaying = isPlaying,
            instanceId = InstanceId.fakeInstanceId(id),
            active = active,
            appUid = 10000 + id,
        )
    }

    private fun awaitArt(expectedNewEvents: Int = 1, block: () -> Unit) {
        val artLatch = CountDownLatch(expectedNewEvents)
        lastArtLatch.set(artLatch)
        block()
        testDispatcher.scheduler.runCurrent()
        artLatch.await(3, TimeUnit.SECONDS)
        lastArtLatch.set(null)
    }

    @Test
    fun addActiveMedia_publishesIndependentArtworkCopyAndPrimaryColor() {
        val srcBitmap = makeBitmap(Color.rgb(32, 128, 224))
        val colorLatch = CountDownLatch(1)
        lastColorLatch.set(colorLatch)
        val data = makeMediaData(id = 10, bitmap = srcBitmap, active = true, isPlaying = true)

        awaitArt(1) { repository.addCurrentUserMediaEntry(data) }
        colorLatch.await(3, TimeUnit.SECONDS)
        lastColorLatch.set(null)

        val publishedArt = synchronized(artEvents) { artEvents.toList() }
        val publishedColors = synchronized(colorEvents) { colorEvents.toList() }
        assertThat(publishedArt).hasSize(1)
        val publishedDrawable = publishedArt.single() as? BitmapDrawable
        assertThat(publishedDrawable).isNotNull()
        assertThat(publishedDrawable!!.bitmap).isNotSameInstanceAs(srcBitmap)
        val composeBitmap =
            (repository.currentMedia.firstOrNull()?.background as? SysuiIcon.Loaded)?.drawable
                ?.let { (it as? BitmapDrawable)?.bitmap }
        assertThat(publishedDrawable.bitmap).isNotSameInstanceAs(composeBitmap)

        val expectedColor = repository.currentMedia.firstOrNull()?.colorScheme?.primary?.toArgb()
        assertThat(expectedColor).isNotNull()
        assertThat(publishedColors).contains(expectedColor)
    }

    @Test
    fun removeLastActiveMedia_clearsPublishedArtwork() {
        val data = makeMediaData(id = 20, active = true, isPlaying = true)
        awaitArt(1) { repository.addCurrentUserMediaEntry(data) }
        assertThat(synchronized(artEvents) { artEvents.toList() }).hasSize(1)
        synchronized(artEvents) { artEvents.clear() }

        awaitArt(1) { repository.removeCurrentUserMediaEntry(data.instanceId) }

        val publishedArt = synchronized(artEvents) { artEvents.toList() }
        assertThat(publishedArt).containsExactly(null)
    }

    @Test
    fun clearCurrentUserMedia_clearsPublishedArtwork() {
        val data = makeMediaData(id = 30, active = true, isPlaying = true)
        awaitArt(1) { repository.addCurrentUserMediaEntry(data) }
        assertThat(synchronized(artEvents) { artEvents.toList() }).hasSize(1)
        synchronized(artEvents) { artEvents.clear() }

        awaitArt(1) { repository.clearCurrentUserMedia() }

        val publishedArt = synchronized(artEvents) { artEvents.toList() }
        assertThat(publishedArt).containsExactly(null)
    }

    @Test
    fun inactiveMediaOnly_publishesNullArtwork() {
        val stale = BitmapDrawable(context.resources, makeBitmap(Color.BLUE))
        awaitArt(1) { MediaSessionManager.get().onAlbumArtChanged(stale) }
        synchronized(artEvents) { artEvents.clear() }

        val data = makeMediaData(id = 40, active = false, isPlaying = false)

        awaitArt(1) { repository.addCurrentUserMediaEntry(data) }

        val publishedArt = synchronized(artEvents) { artEvents.toList() }
        assertThat(publishedArt).containsExactly(null)
    }

    @Test
    fun duplicateUnchangedEntry_doesNotRepublishArtwork() {
        val bitmap = makeBitmap(Color.GREEN)
        val data = makeMediaData(id = 50, bitmap = bitmap, active = true, isPlaying = true)

        awaitArt(1) { repository.addCurrentUserMediaEntry(data) }
        assertThat(synchronized(artEvents) { artEvents.toList() }).hasSize(1)
        synchronized(artEvents) { artEvents.clear() }

        // Should NOT emit a second identical update.
        val unexpectedLatch = CountDownLatch(1)
        lastArtLatch.set(unexpectedLatch)
        repository.addCurrentUserMediaEntry(data)
        testDispatcher.scheduler.runCurrent()
        val emitted = unexpectedLatch.await(300, TimeUnit.MILLISECONDS)
        lastArtLatch.set(null)

        assertThat(emitted).isFalse()
        assertThat(synchronized(artEvents) { artEvents.toList() }).isEmpty()
    }

    @Test
    fun pausedToPlayingTransition_republishesArtwork() {
        val bitmap = makeBitmap(Color.MAGENTA)
        whenever(mockController.playbackState).thenReturn(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PAUSED, 0L, 0f)
                .build()
        )
        val paused = makeMediaData(id = 60, bitmap = bitmap, active = true, isPlaying = false)
        awaitArt(1) { repository.addCurrentUserMediaEntry(paused) }
        assertThat(synchronized(artEvents) { artEvents.toList() }).hasSize(1)
        synchronized(artEvents) { artEvents.clear() }

        whenever(mockController.playbackState).thenReturn(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                .build()
        )
        val playing = paused.copy(isPlaying = true)
        awaitArt(1) { repository.addCurrentUserMediaEntry(playing) }

        val publishedArt = synchronized(artEvents) { artEvents.toList() }
        assertThat(publishedArt).hasSize(1)
        assertThat(publishedArt.single()).isInstanceOf(BitmapDrawable::class.java)
    }

    @Test
    fun addActiveMedia_bridgesPrimaryColorToPulseAudioBridge() {
        val pulseSettings = PulseSettingsRepository(context, mock<UserTracker>(), Executor { it.run() })
        val bridge = PulseAudioBridge(context, pulseSettings)
        val renderer = bridge.renderer
        val colorArmed = AtomicBoolean(false)
        val colorLatch = CountDownLatch(1)
        val initReplayLatch = CountDownLatch(1)
        val postBridgeListener =
            object : MediaSessionManager.MediaDataListener {
                override fun onAlbumArtChanged(drawable: Drawable?) {
                    initReplayLatch.countDown()
                }

                override fun onMediaColorsChanged(color: Int) {
                    if (colorArmed.get()) {
                        colorLatch.countDown()
                    }
                }
            }
        try {
            // Register after bridge so FIFO dispatch on sharedBgHandler runs bridge first.
            // Await initReplayLatch so both initial replays complete before arming colorLatch.
            MediaSessionManager.get().addListener(postBridgeListener)
            assertThat(initReplayLatch.await(3, TimeUnit.SECONDS)).isTrue()

            val srcBitmap = makeBitmap(Color.rgb(240, 120, 40))
            val data = makeMediaData(id = 70, bitmap = srcBitmap, active = true, isPlaying = true)
            colorArmed.set(true)
            awaitArt(1) { repository.addCurrentUserMediaEntry(data) }
            assertThat(colorLatch.await(3, TimeUnit.SECONDS)).isTrue()

            val expectedColor = repository.currentMedia.firstOrNull()?.colorScheme?.primary?.toArgb()
            assertThat(expectedColor).isNotNull()
            assertThat(renderer.getMediaColor()).isEqualTo(expectedColor)
        } finally {
            MediaSessionManager.get().removeListener(postBridgeListener)
            bridge.destroy()
            pulseSettings.stopObserving()
        }
    }

    @Test
    fun pulseAudioBridgeCreatedAfterMediaPublish_replaysPrimaryColorToRenderer() {
        val srcBitmap = makeBitmap(Color.rgb(40, 180, 140))
        val colorLatch = CountDownLatch(1)
        lastColorLatch.set(colorLatch)
        val data = makeMediaData(id = 71, bitmap = srcBitmap, active = true, isPlaying = true)

        awaitArt(1) { repository.addCurrentUserMediaEntry(data) }
        assertThat(colorLatch.await(3, TimeUnit.SECONDS)).isTrue()
        lastColorLatch.set(null)

        val expectedColor = repository.currentMedia.firstOrNull()?.colorScheme?.primary?.toArgb()
        assertThat(expectedColor).isNotNull()

        val pulseSettings = PulseSettingsRepository(context, mock<UserTracker>(), Executor { it.run() })
        val bridge = PulseAudioBridge(context, pulseSettings)
        val replayFence = CountDownLatch(1)
        val fenceListener =
            object : MediaSessionManager.MediaDataListener {
                override fun onMediaColorsChanged(color: Int) {
                    replayFence.countDown()
                }
            }
        try {
            // WeakListenerManager dispatches FIFO on sharedBgHandler; once fenceListener receives
            // its replay, bridge's preceding addListener replay has already run.
            MediaSessionManager.get().addListener(fenceListener)
            assertThat(replayFence.await(3, TimeUnit.SECONDS)).isTrue()

            assertThat(bridge.renderer.getMediaColor()).isEqualTo(expectedColor)
        } finally {
            MediaSessionManager.get().removeListener(fenceListener)
            bridge.destroy()
            pulseSettings.stopObserving()
        }
    }
}
