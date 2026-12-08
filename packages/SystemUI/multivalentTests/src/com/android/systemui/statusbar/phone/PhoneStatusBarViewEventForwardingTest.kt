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

package com.android.systemui.statusbar.phone

import android.graphics.Region
import android.platform.test.annotations.DisableFlags
import android.platform.test.annotations.EnableFlags
import android.testing.TestableLooper.RunWithLooper
import android.view.DisplayCutout
import android.view.DisplayShape
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.PrivacyIndicatorBounds
import android.view.RoundedCorners
import android.view.ViewRootImpl
import android.view.WindowInsets
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.Flags
import com.android.systemui.Gefingerpoken
import com.android.systemui.SysuiTestCase
import com.android.systemui.res.R
import com.android.systemui.statusbar.core.StatusBarEventForwardingModernization
import com.android.systemui.statusbar.gesture.StatusBarLongPressGestureDetector
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
@RunWithLooper(setAsMainLooper = true)
class PhoneStatusBarViewEventForwardingTest : SysuiTestCase() {

    private lateinit var view: PhoneStatusBarView
    private lateinit var longPressGestureDetector: StatusBarLongPressGestureDetector

    @Before
    fun setUp() {
        context.ensureTestableResources()
        longPressGestureDetector = mock(StatusBarLongPressGestureDetector::class.java)
        val inflated =
            LayoutInflater.from(context)
                .inflate(R.layout.status_bar, FrameLayout(context), false) as PhoneStatusBarView
        view = spy(inflated)
        whenever(view.rootWindowInsets).thenReturn(emptyWindowInsets())
        whenever(view.viewRootImpl).thenReturn(mock(ViewRootImpl::class.java))
        view.updateTouchableRegion(Region(0, 0, 500, 100))
    }

    @Test
    @EnableFlags(StatusBarEventForwardingModernization.FLAG_NAME, Flags.FLAG_SCENE_CONTAINER)
    @DisableFlags(Flags.FLAG_SCROLL_TO_TOP_FEATURE)
    fun onTouchEvent_modernizationEnabledAndScrollToTopFlagOff_nullHandlerReturnsFalse() {
        assertThat(StatusBarEventForwardingModernization.isEnabled).isTrue()
        assertThat(Flags.scrollToTopFeature()).isFalse()

        view.setTouchEventHandler(null)
        view.setLongPressGestureDetector(longPressGestureDetector)

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 20f, 0)
        val up = MotionEvent.obtain(0L, 40L, MotionEvent.ACTION_UP, 50f, 20f, 0)
        try {
            assertThat(view.onTouchEvent(down)).isFalse()
            assertThat(view.onTouchEvent(up)).isFalse()
            verify(longPressGestureDetector, never()).handleTouch(any())
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    @Test
    @EnableFlags(StatusBarEventForwardingModernization.FLAG_NAME, Flags.FLAG_SCENE_CONTAINER)
    @DisableFlags(Flags.FLAG_SCROLL_TO_TOP_FEATURE)
    fun dispatchTouchEvent_modernizationEnabledAndNullHandler_doesNotConsumeTap() {
        view.setTouchEventHandler(null)
        view.setIsStatusBarInteractiveSupplier { true }

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 20f, 0)
        try {
            assertThat(view.dispatchTouchEvent(down)).isFalse()
        } finally {
            down.recycle()
        }
    }

    @Test
    @DisableFlags(StatusBarEventForwardingModernization.FLAG_NAME, Flags.FLAG_SCROLL_TO_TOP_FEATURE)
    fun onTouchEvent_legacyModeWithNullHandler_eatsGestureAndNotifiesLongPressDetector() {
        assertThat(StatusBarEventForwardingModernization.isEnabled).isFalse()
        assertThat(Flags.scrollToTopFeature()).isFalse()

        view.setTouchEventHandler(null)
        view.setLongPressGestureDetector(longPressGestureDetector)

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 20f, 0)
        try {
            assertThat(view.onTouchEvent(down)).isTrue()
            verify(longPressGestureDetector).handleTouch(down)
        } finally {
            down.recycle()
        }
    }

    @Test
    @EnableFlags(StatusBarEventForwardingModernization.FLAG_NAME, Flags.FLAG_SCENE_CONTAINER)
    @DisableFlags(Flags.FLAG_SCROLL_TO_TOP_FEATURE)
    fun onTouchEvent_modernizationEnabledWithExplicitHandler_delegatesWithoutLegacyLongPress() {
        var handledEvent: MotionEvent? = null
        view.setTouchEventHandler(
            object : Gefingerpoken {
                override fun onTouchEvent(ev: MotionEvent?): Boolean {
                    handledEvent = ev
                    return true
                }
            }
        )
        view.setLongPressGestureDetector(longPressGestureDetector)

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 50f, 20f, 0)
        try {
            assertThat(view.onTouchEvent(down)).isTrue()
            assertThat(handledEvent).isSameInstanceAs(down)
            verify(longPressGestureDetector, never()).handleTouch(any())
        } finally {
            down.recycle()
        }
    }

    private fun emptyWindowInsets() =
        WindowInsets(
            /* typeInsetsMap = */ arrayOf(),
            /* typeMaxInsetsMap = */ arrayOf(),
            /* typeVisibilityMap = */ booleanArrayOf(),
            /* isRound = */ false,
            /* forceConsumingTypes = */ 0,
            /* forceConsumingOpaqueCaptionBar = */ false,
            /* suppressScrimTypes = */ 0,
            /* displayCutout = */ DisplayCutout.NO_CUTOUT,
            /* roundedCorners = */ RoundedCorners.NO_ROUNDED_CORNERS,
            /* privacyIndicatorBounds = */ PrivacyIndicatorBounds(),
            /* displayShape = */ DisplayShape.NONE,
            /* compatInsetsTypes = */ 0,
            /* compatIgnoreVisibility = */ false,
            /* typeBoundingRectsMap = */ arrayOf(),
            /* typeMaxBoundingRectsMap = */ arrayOf(),
            /* frameWidth = */ 0,
            /* frameHeight = */ 0,
        )
}
