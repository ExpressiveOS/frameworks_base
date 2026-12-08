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

package com.android.systemui.scene.ui.view

import android.testing.TestableLooper
import android.testing.TestableLooper.RunWithLooper
import android.testing.ViewUtils
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.systemui.SysuiTestCase
import com.android.systemui.flags.EnableSceneContainer
import com.android.systemui.res.R
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.tuner.TunerService
import com.android.systemui.util.WallpaperDepthUtils
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock

@RunWith(AndroidJUnit4::class)
@RunWithLooper
@EnableSceneContainer
class SceneWindowRootViewBinderDepthTest : SysuiTestCase() {

    private lateinit var looper: TestableLooper
    private lateinit var windowRoot: FrameLayout
    private lateinit var depthUtils: WallpaperDepthUtils

    private class AttachCounter : View.OnAttachStateChangeListener {
        var attachCount = 0
        var detachCount = 0

        override fun onViewAttachedToWindow(v: View) {
            attachCount++
        }

        override fun onViewDetachedFromWindow(v: View) {
            detachCount++
        }
    }

    @Before
    fun setUp() {
        looper = TestableLooper.get(this)
        mDependency.injectTestDependency(TunerService::class.java, mock(TunerService::class.java))
        WallpaperDepthUtils.resetForTesting()
        depthUtils = WallpaperDepthUtils.getInstance(context, null)
        windowRoot = FrameLayout(context)
    }

    @After
    fun tearDown() {
        if (::windowRoot.isInitialized && windowRoot.isAttachedToWindow) {
            ViewUtils.detachView(windowRoot)
            looper.processAllMessages()
        }
        WallpaperDepthUtils.resetForTesting()
    }

    @Test
    fun attachedWindow_preAttachedDepthAndMediaArt_rebindAndTeardownSucceedWithoutCrash() {
        assertThat(SceneContainerFlag.isEnabled).isTrue()

        val bgCounter = AttachCounter()
        val subjectCounter = AttachCounter()
        val artCounter = AttachCounter()
        depthUtils.backgroundView.addOnAttachStateChangeListener(bgCounter)
        depthUtils.depthWallpaperView.addOnAttachStateChangeListener(subjectCounter)

        val legacyRoot = FrameLayout(context).apply { id = R.id.legacy_window_root }
        val mediaArtScrim = ImageView(context).apply { addOnAttachStateChangeListener(artCounter) }
        val sharedNotifs = FrameLayout(context)
        windowRoot.addView(legacyRoot)

        // Attach root to a live WindowManager window so onAttachedToWindow / onDetachedFromWindow
        // genuinely fire during every addView / removeView / removeAllViews call.
        ViewUtils.attachView(windowRoot)
        looper.processAllMessages()
        assertThat(windowRoot.isAttachedToWindow).isTrue()

        // Simulate pre-existing depth + mediaArt attachment on the live window (the exact
        // [BUG-8] state where background sat at index 0 and depth subject sat at index > 0).
        depthUtils.attachToLegacyShadeRoot(windowRoot)
        windowRoot.addView(mediaArtScrim)
        assertThat(depthUtils.backgroundView.isAttachedToWindow).isTrue()
        assertThat(depthUtils.depthWallpaperView.isAttachedToWindow).isTrue()
        assertThat(mediaArtScrim.isAttachedToWindow).isTrue()
        assertThat(bgCounter.attachCount).isEqualTo(1)
        assertThat(subjectCounter.attachCount).isEqualTo(1)
        assertThat(artCounter.attachCount).isEqualTo(1)

        // First SceneWindowRootViewBinder bind pass.
        val sceneContainer1 =
            FrameLayout(context).apply { id = R.id.scene_container_root_composable }
        windowRoot.addView(sceneContainer1)
        SceneWindowRootViewBinder.bindCustomSceneWindowViews(
            view = windowRoot,
            sceneContainerView = sceneContainer1,
            mediaArtView = mediaArtScrim,
            wallpaperDepthUtils = depthUtils,
        )
        (sharedNotifs.parent as? ViewGroup)?.removeView(sharedNotifs)
        windowRoot.addView(sharedNotifs)

        assertThat(windowRoot.clipChildren).isFalse()
        assertThat(windowRoot.clipToPadding).isFalse()
        assertThat(depthUtils.backgroundView.parent).isSameInstanceAs(windowRoot)
        assertThat(depthUtils.depthWallpaperView.parent).isSameInstanceAs(windowRoot)
        assertThat(mediaArtScrim.parent).isSameInstanceAs(windowRoot)
        assertThat(depthUtils.backgroundView.isAttachedToWindow).isTrue()
        assertThat(depthUtils.depthWallpaperView.isAttachedToWindow).isTrue()

        // Verify exact Z-order: background < mediaArtScrim < sceneContainer < depthSubject < notifs
        val bgIdx = windowRoot.indexOfChild(depthUtils.backgroundView)
        val artIdx = windowRoot.indexOfChild(mediaArtScrim)
        val sceneIdx = windowRoot.indexOfChild(sceneContainer1)
        val subjectIdx = windowRoot.indexOfChild(depthUtils.depthWallpaperView)
        val notifIdx = windowRoot.indexOfChild(sharedNotifs)
        assertThat(bgIdx).isEqualTo(0)
        assertThat(artIdx).isLessThan(sceneIdx)
        assertThat(subjectIdx).isEqualTo(sceneIdx + 1)
        assertThat(notifIdx).isGreaterThan(subjectIdx)

        // Confirm real window detach + re-attach callbacks executed during re-parenting.
        assertThat(subjectCounter.detachCount).isEqualTo(1)
        assertThat(subjectCounter.attachCount).isEqualTo(2)

        // Second SceneWindowRootViewBinder re-bind pass on the still-attached window.
        windowRoot.removeView(sceneContainer1)
        val sceneContainer2 =
            FrameLayout(context).apply { id = R.id.scene_container_root_composable }
        windowRoot.addView(sceneContainer2)
        SceneWindowRootViewBinder.bindCustomSceneWindowViews(
            view = windowRoot,
            sceneContainerView = sceneContainer2,
            mediaArtView = mediaArtScrim,
            wallpaperDepthUtils = depthUtils,
        )
        (sharedNotifs.parent as? ViewGroup)?.removeView(sharedNotifs)
        windowRoot.addView(sharedNotifs)

        assertThat(windowRoot.indexOfChild(depthUtils.backgroundView)).isEqualTo(0)
        assertThat(windowRoot.indexOfChild(mediaArtScrim))
            .isLessThan(windowRoot.indexOfChild(sceneContainer2))
        assertThat(windowRoot.indexOfChild(depthUtils.depthWallpaperView))
            .isEqualTo(windowRoot.indexOfChild(sceneContainer2) + 1)
        assertThat(windowRoot.indexOfChild(sharedNotifs))
            .isGreaterThan(windowRoot.indexOfChild(depthUtils.depthWallpaperView))

        // Teardown via SceneWindowRootViewBinder finally helper while windowRoot is attached.
        SceneWindowRootViewBinder.cleanupSceneWindowViews(windowRoot, depthUtils)
        assertThat(windowRoot.childCount).isEqualTo(0)
        assertThat(depthUtils.backgroundView.parent).isNull()
        assertThat(depthUtils.depthWallpaperView.parent).isNull()
        assertThat(mediaArtScrim.parent).isNull()
        assertThat(depthUtils.backgroundView.isAttachedToWindow).isFalse()
        assertThat(depthUtils.depthWallpaperView.isAttachedToWindow).isFalse()

        // Third bind pass AFTER cleanupSceneWindowViews must still re-attach singleton views cleanly.
        val sceneContainer3 =
            FrameLayout(context).apply { id = R.id.scene_container_root_composable }
        windowRoot.addView(sceneContainer3)
        SceneWindowRootViewBinder.bindCustomSceneWindowViews(
            view = windowRoot,
            sceneContainerView = sceneContainer3,
            mediaArtView = mediaArtScrim,
            wallpaperDepthUtils = depthUtils,
        )
        assertThat(depthUtils.backgroundView.parent).isSameInstanceAs(windowRoot)
        assertThat(depthUtils.depthWallpaperView.parent).isSameInstanceAs(windowRoot)
        assertThat(depthUtils.depthWallpaperView.isAttachedToWindow).isTrue()
    }

    @Test
    fun attachedWindow_directRemoveViewAndRemoveAllViews_neverCorruptsChildIndices() {
        val subjectCounter = AttachCounter()
        depthUtils.depthWallpaperView.addOnAttachStateChangeListener(subjectCounter)

        ViewUtils.attachView(windowRoot)
        looper.processAllMessages()
        assertThat(windowRoot.isAttachedToWindow).isTrue()

        val mediaArtScrim = ImageView(context)
        val sceneContainer =
            FrameLayout(context).apply { id = R.id.scene_container_root_composable }
        val sharedNotifs = FrameLayout(context)

        windowRoot.addView(sceneContainer)
        SceneWindowRootViewBinder.bindCustomSceneWindowViews(
            view = windowRoot,
            sceneContainerView = sceneContainer,
            mediaArtView = mediaArtScrim,
            wallpaperDepthUtils = depthUtils,
        )
        windowRoot.addView(sharedNotifs)
        assertThat(subjectCounter.attachCount).isEqualTo(1)

        // Directly call raw ViewGroup.removeView(depthWallpaperView) while backgroundView sits at
        // index 0 on the attached window: onDetachedFromWindow() must NOT re-entrantly mutate
        // windowRoot or leave depthWallpaperView.parent non-null.
        windowRoot.removeView(depthUtils.depthWallpaperView)
        assertThat(depthUtils.depthWallpaperView.parent).isNull()
        assertThat(depthUtils.depthWallpaperView.isAttachedToWindow).isFalse()
        assertThat(subjectCounter.detachCount).isEqualTo(1)
        assertThat(depthUtils.backgroundView.parent).isSameInstanceAs(windowRoot)
        assertThat(mediaArtScrim.parent).isSameInstanceAs(windowRoot)
        assertThat(sceneContainer.parent).isSameInstanceAs(windowRoot)
        assertThat(sharedNotifs.parent).isSameInstanceAs(windowRoot)

        // Re-bind and exercise raw ViewGroup.removeAllViews() directly on the attached window.
        SceneWindowRootViewBinder.bindCustomSceneWindowViews(
            view = windowRoot,
            sceneContainerView = sceneContainer,
            mediaArtView = mediaArtScrim,
            wallpaperDepthUtils = depthUtils,
        )
        assertThat(depthUtils.depthWallpaperView.parent).isSameInstanceAs(windowRoot)

        windowRoot.removeAllViews()
        assertThat(windowRoot.childCount).isEqualTo(0)
        assertThat(depthUtils.backgroundView.parent).isNull()
        assertThat(depthUtils.depthWallpaperView.parent).isNull()
        assertThat(mediaArtScrim.parent).isNull()
        assertThat(sceneContainer.parent).isNull()
        assertThat(sharedNotifs.parent).isNull()
    }

    @Test
    fun unattachedParentThenAttachToWindow_dispatchesAttachOncePerChildWithoutMutation() {
        assertThat(windowRoot.isAttachedToWindow).isFalse()

        val mediaArtScrim = ImageView(context)
        val sceneContainer =
            FrameLayout(context).apply { id = R.id.scene_container_root_composable }
        val trailingSibling = FrameLayout(context)

        val bgCounter = AttachCounter().also {
            depthUtils.backgroundView.addOnAttachStateChangeListener(it)
        }
        val artCounter = AttachCounter().also {
            mediaArtScrim.addOnAttachStateChangeListener(it)
        }
        val sceneCounter = AttachCounter().also {
            sceneContainer.addOnAttachStateChangeListener(it)
        }
        val subjectCounter = AttachCounter().also {
            depthUtils.depthWallpaperView.addOnAttachStateChangeListener(it)
        }
        val siblingCounter = AttachCounter().also {
            trailingSibling.addOnAttachStateChangeListener(it)
        }

        windowRoot.addView(sceneContainer)
        SceneWindowRootViewBinder.bindCustomSceneWindowViews(
            view = windowRoot,
            sceneContainerView = sceneContainer,
            mediaArtView = mediaArtScrim,
            wallpaperDepthUtils = depthUtils,
        )
        windowRoot.addView(trailingSibling)

        // Now attach the populated unattached ViewGroup to a live Window.
        ViewUtils.attachView(windowRoot)
        looper.processAllMessages()

        assertThat(windowRoot.isAttachedToWindow).isTrue()
        assertThat(bgCounter.attachCount).isEqualTo(1)
        assertThat(artCounter.attachCount).isEqualTo(1)
        assertThat(sceneCounter.attachCount).isEqualTo(1)
        assertThat(subjectCounter.attachCount).isEqualTo(1)
        assertThat(siblingCounter.attachCount).isEqualTo(1)
        assertThat(trailingSibling.isAttachedToWindow).isTrue()
    }

    @Test
    fun cachedSingletonViewReparenting_onAttachedWindow_detachesCleanlyBeforeReattach() {
        ViewUtils.attachView(windowRoot)
        looper.processAllMessages()
        assertThat(windowRoot.isAttachedToWindow).isTrue()

        val branchAHost = FrameLayout(context)
        val branchBHost = FrameLayout(context)
        windowRoot.addView(branchAHost)
        windowRoot.addView(branchBHost)

        val cachedSingletonView = View(context)
        val counter = AttachCounter().also {
            cachedSingletonView.addOnAttachStateChangeListener(it)
        }

        branchAHost.addView(cachedSingletonView)
        assertThat(cachedSingletonView.isAttachedToWindow).isTrue()
        assertThat(counter.attachCount).isEqualTo(1)

        // Simulate Compose if/else recomposition where branchBHost's AndroidView factory executes
        // before branchAHost disposes its old AndroidViewHolder.
        (cachedSingletonView.parent as? ViewGroup)?.removeView(cachedSingletonView)
        branchBHost.addView(cachedSingletonView)

        assertThat(cachedSingletonView.parent).isSameInstanceAs(branchBHost)
        assertThat(cachedSingletonView.isAttachedToWindow).isTrue()
        assertThat(branchAHost.childCount).isEqualTo(0)
        assertThat(counter.detachCount).isEqualTo(1)
        assertThat(counter.attachCount).isEqualTo(2)
    }
}
