/*
 * Copyright (C) 2026 ExpressiveOS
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

package com.android.systemui.eos.media

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.session.PlaybackState
import android.os.UserHandle
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.systemui.SysuiTestCase
import com.android.systemui.media.MediaSessionManager
import com.android.systemui.media.MediaViewController
import com.android.systemui.statusbar.StatusBarState
import com.android.systemui.util.ScrimUtils
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
class MediaViewControllerFloatingCoverTest : SysuiTestCase() {

    private lateinit var controller: MediaViewController

    @Before
    fun setUp() {
        Settings.System.putIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_ENABLED,
            1,
            UserHandle.USER_CURRENT,
        )
        Settings.System.putIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_STYLE,
            MediaViewController.STYLE_FLOATING_CARD,
            UserHandle.USER_CURRENT,
        )
        ScrimUtils.get().onDozingChanged(false)
        ScrimUtils.get().setPulsing(false)
        ScrimUtils.get().setQsVisible(false)
        ScrimUtils.get().setBarState(StatusBarState.KEYGUARD)
        ScrimUtils.get().setKeyguardShowing(true)
        ScrimUtils.get().setExpandedFraction(0f)
        MediaSessionManager.get().onPlaybackStateChanged(PlaybackState.STATE_NONE)
        MediaSessionManager.get().onAlbumArtChanged(null)
        controller = MediaViewController(context)
        ShadowLooper.runUiThreadTasks()
    }

    @After
    fun tearDown() {
        controller.onDetachedFromWindow()
    }

    @Test
    fun floatingStyle_enablesFloatingCoverAndTogglesWithFallbackBitmap() {
        val artwork = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        assertThat(controller.floatingCoverEnabled.value).isTrue()
        assertThat(controller.floatingCoverExpanded.value).isFalse()

        controller.toggleFloatingCover(artwork)
        ShadowLooper.runUiThreadTasks()

        assertThat(controller.floatingCoverExpanded.value).isTrue()
        assertThat(controller.floatingCoverArtwork.value).isSameInstanceAs(artwork)
        assertThat(controller.isExpandedMusicOpen()).isTrue()

        controller.toggleFloatingCover(artwork)
        ShadowLooper.runUiThreadTasks()

        assertThat(controller.floatingCoverExpanded.value).isFalse()
        assertThat(controller.isExpandedMusicOpen()).isFalse()
    }

    @Test
    fun floatingStyle_autoExpandsWhenPlayingOnLockscreenAndRespectsUserCollapse() {
        val artwork = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        controller.onAlbumArtChanged(BitmapDrawable(context.resources, artwork))
        controller.onPlaybackStateChanged(PlaybackState.STATE_PLAYING)
        ShadowLooper.runUiThreadTasks()

        assertThat(controller.floatingCoverExpanded.value).isTrue()
        assertThat(controller.isExpandedMusicOpen()).isTrue()

        // User taps cover to collapse: stays collapsed until screen off or manual re-expand.
        controller.collapseFloatingCover(byUser = true)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()

        controller.onPlaybackStateChanged(PlaybackState.STATE_PLAYING)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()

        // Screen off -> wake resets user collapse and auto-shows again.
        controller.onScreenTurnedOff()
        controller.onStartedWakingUp()
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isTrue()
    }

    @Test
    fun floatingCover_collapsesOnBouncerKeyguardDismissAndDozing() {
        val artwork = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        controller.onAlbumArtChanged(BitmapDrawable(context.resources, artwork))
        ShadowLooper.runUiThreadTasks()

        controller.expandFloatingCover()
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isTrue()

        controller.onPrimaryBouncerShowingChanged(true)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()

        controller.expandFloatingCover()
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isTrue()

        controller.onDozingChanged(true)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()

        controller.expandFloatingCover()
        ShadowLooper.runUiThreadTasks()
        controller.onKeyguardGoingAwayChanged(true)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()
    }

    @Test
    fun floatingCover_staysAvailableWhenPausedAndClearsWhenStopped() {
        val artwork = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        controller.onAlbumArtChanged(BitmapDrawable(context.resources, artwork))
        ShadowLooper.runUiThreadTasks()

        controller.toggleFloatingCover()
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isTrue()

        controller.onPlaybackStateChanged(PlaybackState.STATE_PAUSED)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isTrue()
        assertThat(controller.floatingCoverArtwork.value).isNotNull()

        controller.onPlaybackStateChanged(PlaybackState.STATE_STOPPED)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()
        assertThat(controller.floatingCoverArtwork.value).isNull()
    }

    @Test
    fun floatingPlayerTransportControls_delegateToActiveMediaController() {
        val actions = mutableListOf<String>()
        val transport =
            object : MediaViewController.FloatingMediaTransport {
                override fun play() {
                    actions += "play"
                }
                override fun pause() {
                    actions += "pause"
                }
                override fun skipToPrevious() {
                    actions += "prev"
                }
                override fun skipToNext() {
                    actions += "next"
                }
                override fun seekTo(positionMs: Long) {
                    actions += "seek:$positionMs"
                }
            }

        controller.updateFloatingPlayerStateInternal(
            MediaViewController.FloatingPlayerState(
                title = "On The Ground",
                artist = "ROSÉ",
                isPlaying = true,
                durationMs = 168_000L,
                positionMs = 10_000L,
                canShowSeekbar = true,
                canSeek = true,
            ),
            transport,
        )

        controller.playPauseFloatingMedia()
        controller.skipPreviousFloatingMedia()
        controller.skipNextFloatingMedia()
        controller.seekFloatingMediaTo(45_000L)

        assertThat(actions).containsExactly("pause", "prev", "next", "seek:45000").inOrder()
        assertThat(controller.floatingPlayerState.value?.positionMs).isEqualTo(45_000L)

        // When paused, playPauseFloatingMedia dispatches play().
        controller.updateFloatingPlayerStateInternal(
            controller.floatingPlayerState.value!!.copy(isPlaying = false),
            transport,
        )
        controller.playPauseFloatingMedia()
        assertThat(actions.last()).isEqualTo("play")
    }

    @Test
    fun fullscreenStyle_doesNotEnableFloatingCover() {
        controller.onDetachedFromWindow()
        Settings.System.putIntForUser(
            context.contentResolver,
            Settings.System.LS_MEDIA_ART_STYLE,
            MediaViewController.STYLE_FULLSCREEN,
            UserHandle.USER_CURRENT,
        )
        controller = MediaViewController(context)

        val artwork = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        assertThat(controller.floatingCoverEnabled.value).isFalse()

        controller.toggleFloatingCover(artwork)
        ShadowLooper.runUiThreadTasks()
        assertThat(controller.floatingCoverExpanded.value).isFalse()
        assertThat(controller.isExpandedMusicOpen()).isFalse()
    }
}
