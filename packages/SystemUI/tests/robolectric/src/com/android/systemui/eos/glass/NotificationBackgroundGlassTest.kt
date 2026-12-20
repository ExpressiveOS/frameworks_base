/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import android.view.View
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.notification.row.NotificationBackgroundView
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class NotificationBackgroundGlassTest : SysuiTestCase() {

    @get:Rule(order = 1)
    val watchdog = EosSameThreadWatchdogRule(10_000L)

    private lateinit var executor: FakeExecutor
    private lateinit var systemSettings: FakeSettings
    private lateinit var repository: ExpressiveGlassRepository

    private open class TestNotificationBackgroundView(context: android.content.Context) :
        NotificationBackgroundView(context, null) {
        var lastBackdropEffect: RenderEffect? = null
        private var attached = true

        override fun isAttachedToWindow(): Boolean = attached

        override fun isShown(): Boolean = true

        override fun getWindowVisibility(): Int = View.VISIBLE

        override fun setBackdropRenderEffect(effect: RenderEffect?) {
            lastBackdropEffect = effect
            super.setBackdropRenderEffect(effect)
        }

        fun attachForTest() = super.onAttachedToWindow()

        fun detachForTest() {
            attached = false
            super.onDetachedFromWindow()
        }
    }

    @Before
    fun setUp() {
        val dispatcher = UnconfinedTestDispatcher()
        val clock = FakeSystemClock()
        executor = FakeExecutor(clock)
        systemSettings = FakeSettings()
        val secureSettings = FakeSettings()
        val globalSettings = FakeGlobalSettings(dispatcher)
        val wm = mock<WindowManager>()
        whenever(wm.isCrossWindowBlurEnabled).thenReturn(true)
        val battery = mock<BatteryController>()
        whenever(battery.isPowerSave).thenReturn(false)

        repository = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = executor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            globalSettings = globalSettings,
            windowManager = wm,
            configurationController = FakeConfigurationController(),
            userTracker = FakeUserTracker(),
            batteryController = battery,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_MATERIAL,
            2,
            UserHandle.USER_SYSTEM,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_RIM_WIDTH,
            6,
            UserHandle.USER_SYSTEM,
        )
        repository.start()
        executor.runAllReady()
    }

    @After
    fun tearDown() {
        repository.stop()
    }

    @Test
    fun collapsedGroupChildZeroAlphaAndClippedHeight_suppressIntraBlurAndGlassRim() {
        val bgView = TestNotificationBackgroundView(mContext)
        bgView.setCustomBackground(LayerDrawable(arrayOf(GradientDrawable(), GradientDrawable())))
        bgView.setRadius(4f, 4f)
        bgView.setActualHeight(140)
        bgView.measure(
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(140, View.MeasureSpec.EXACTLY),
        )
        bgView.layout(0, 0, 320, 140)

        try {
            bgView.attachForTest()
            bgView.onVisibilityAggregated(true)
            assertThat(bgView.lastBackdropEffect).isNotNull()
            assertThat(bgView.shouldDrawNotificationGlassForTest()).isTrue()

            // Collapsed notification-group child row sets drawableAlpha = 0 -> zero blur & zero rim.
            bgView.setDrawableAlpha(0)
            assertThat(bgView.shouldDrawNotificationGlassForTest()).isFalse()
            assertThat(bgView.lastBackdropEffect).isNull()
            assertThat(bgView.clipToOutline).isFalse()

            val collapsedBmp = Bitmap.createBitmap(320, 140, Bitmap.Config.ARGB_8888)
            val collapsedCanvas = Canvas(collapsedBmp)
            bgView.draw(collapsedCanvas)
            assertThat(shadowOf(collapsedCanvas).roundRectPaintHistoryCount).isEqualTo(0)
            collapsedBmp.recycle()

            // Expanding group restores alpha > 0 -> intra-backdrop blur & rim return cleanly.
            bgView.setDrawableAlpha(255)
            assertThat(bgView.lastBackdropEffect).isNotNull()
            val density = mContext.resources.displayMetrics.density
            val outline = android.graphics.Outline()
            bgView.outlineProvider.getOutline(bgView, outline)
            assertThat(outline.radius).isAtLeast(6f * density - 1e-3f)
            // Base GradientDrawable layer 0 must also use the >= 6dp floored corner radii while
            // glass is active so mBackground, blur outline, and glass rim match 1:1.
            val baseGradient = bgView.baseBackgroundLayer as GradientDrawable
            assertThat(baseGradient.cornerRadii).isNotNull()
            assertThat(baseGradient.cornerRadii!![0]).isAtLeast(6f * density - 1e-3f)
            val expandedBmp = Bitmap.createBitmap(320, 140, Bitmap.Config.ARGB_8888)
            val expandedCanvas = Canvas(expandedBmp)
            bgView.draw(expandedCanvas)
            val sc = shadowOf(expandedCanvas)
            assertThat(sc.roundRectPaintHistoryCount).isEqualTo(1)
            val rimRoundRect = sc.getLastDrawnRoundRect()
            assertThat(rimRoundRect.paint.style).isEqualTo(Paint.Style.STROKE)
            // Positive 4px corner radius must floor to >= 6dp * density for stacked inner corners.
            assertThat(rimRoundRect.rx).isAtLeast(6f * density - 1e-3f)
            assertThat(bgView.lastGlassRimWidthPxForTest).isAtMost(3.5f * density + 1e-3f)
            expandedBmp.recycle()

            // Mid-fade group expand/collapse (0 < drawableAlpha < 255) draws cleanly via alpha layer.
            bgView.setDrawableAlpha(128)
            assertThat(bgView.shouldDrawNotificationGlassForTest()).isTrue()
            var saveLayerAlphaCalled = false
            val fadeBmp = Bitmap.createBitmap(320, 140, Bitmap.Config.ARGB_8888)
            val fadeCanvas = object : Canvas(fadeBmp) {
                override fun saveLayerAlpha(
                    left: Float,
                    top: Float,
                    right: Float,
                    bottom: Float,
                    alpha: Int,
                ): Int {
                    if (alpha == 128) saveLayerAlphaCalled = true
                    return super.saveLayerAlpha(left, top, right, bottom, alpha)
                }
            }
            bgView.draw(fadeCanvas)
            assertThat(saveLayerAlphaCalled).isTrue()
            fadeBmp.recycle()

            // Sub-threshold visible height (actualHeight <= 2) also suppresses blur and rim.
            bgView.setActualHeight(2)
            assertThat(bgView.shouldDrawNotificationGlassForTest()).isFalse()
            assertThat(bgView.lastBackdropEffect).isNull()
            val tinyBmp = Bitmap.createBitmap(320, 140, Bitmap.Config.ARGB_8888)
            val tinyCanvas = Canvas(tinyBmp)
            bgView.draw(tinyCanvas)
            assertThat(shadowOf(tinyCanvas).roundRectPaintHistoryCount).isEqualTo(0)
            tinyBmp.recycle()

            // Restoring height and switching material back to SOLID restores raw 4px corner radii.
            bgView.setActualHeight(140)
            bgView.setDrawableAlpha(255)
            systemSettings.putIntForUser(
                Settings.System.EOS_GLASS_MATERIAL,
                0,
                UserHandle.USER_SYSTEM,
            )
            executor.runAllReady()
            assertThat((bgView.baseBackgroundLayer as GradientDrawable).cornerRadii!![0])
                .isWithin(1e-3f)
                .of(4f)
        } finally {
            bgView.detachForTest()
        }
    }
}
