/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.HardwareBgDrawable
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.eos.glass.ui.ViewGlassBinder
import com.android.systemui.globalactions.GlobalActionsLayout
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.notification.row.NotificationBackgroundView
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class ViewGlassBinderTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = TestRule { base, desc ->
        object : Statement() {
            override fun evaluate() {
                val testThread = Thread.currentThread()
                val timedOut = AtomicBoolean(false)
                val exec = Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "test-watchdog-${desc.methodName}").apply { isDaemon = true }
                }
                val future = exec.schedule({
                    timedOut.set(true)
                    testThread.interrupt()
                }, 10_000L, TimeUnit.MILLISECONDS)
                try {
                    base.evaluate()
                    if (timedOut.get()) {
                        throw AssertionError("Test ${desc.methodName} exceeded 10_000ms budget")
                    }
                } finally {
                    future.cancel(true)
                    exec.shutdownNow()
                    Thread.interrupted()
                }
            }
        }
    }

    private data class GlassEnv(
        val clock: FakeSystemClock,
        val executor: FakeExecutor,
        val systemSettings: FakeSettings,
        val sensorManager: SensorManager,
        val repo: ExpressiveGlassRepository,
        val tracker: GlassLightTiltTracker,
    ) {
        fun stop() {
            tracker.stop()
            repo.stop()
        }
    }

    private fun createStartedEnv(material: Int): GlassEnv {
        val dispatcher = UnconfinedTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeSystemClock()
        val executor = FakeExecutor(clock)
        val systemSettings = FakeSettings()
        val secureSettings = FakeSettings()
        val globalSettings = FakeGlobalSettings(dispatcher)
        val wm = mock<WindowManager>()
        whenever(wm.isCrossWindowBlurEnabled).thenReturn(true)
        val battery = mock<BatteryController>()
        whenever(battery.isPowerSave).thenReturn(false)

        val repo = ExpressiveGlassRepository(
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
        val sensorManager = mock<SensorManager>()
        val gravity = mock<Sensor>()
        whenever(sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)).thenReturn(gravity)
        whenever(
            sensorManager.registerListener(
                any<SensorEventListener>(),
                eq(gravity),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )
        ).thenReturn(true)
        val display = mock<Display>()
        whenever(display.state).thenReturn(Display.STATE_ON)
        whenever(display.rotation).thenReturn(Surface.ROTATION_0)
        val displayTracker = mock<DisplayTracker>()
        whenever(displayTracker.defaultDisplayId).thenReturn(Display.DEFAULT_DISPLAY)
        whenever(displayTracker.getDisplay(Display.DEFAULT_DISPLAY)).thenReturn(display)

        val tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = scope,
            mainExecutor = executor,
            bgHandler = Handler(Looper.getMainLooper()),
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            glassRepository = repo,
            systemClock = clock,
        )
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_MATERIAL,
            material,
            UserHandle.USER_SYSTEM,
        )
        repo.start()
        tracker.start()
        executor.runAllReady()
        return GlassEnv(clock, executor, systemSettings, sensorManager, repo, tracker)
    }

    @Test
    fun createBackdropEffect_handlesZeroInvalidAndValidRadiiSafely() {
        assertThat(ExpressiveGlassShader.createBackdropEffect(0f)).isNull()
        assertThat(ExpressiveGlassShader.createBackdropEffect(-10f)).isNull()
        assertThat(ExpressiveGlassShader.createBackdropEffect(Float.NaN)).isNull()
        assertThat(ExpressiveGlassShader.createBackdropEffect(Float.POSITIVE_INFINITY)).isNull()

        val effect = ExpressiveGlassShader.createBackdropEffect(
            blurRadiusPx = 24f,
            saturation = 1.45f,
            baseTintColor = Color.argb(40, 255, 255, 255),
        )
        assertThat(effect).isNotNull()
    }

    @Test
    fun attachAndDetach_lifecycleDoesNotThrowWhenRepositoriesAbsent() {
        val parent = FrameLayout(mContext)
        val child = View(mContext)
        parent.addView(child, 200, 120)
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
        )
        parent.layout(0, 0, 200, 120)

        val callbackSpecs = mutableListOf<ExpressiveGlassSpec>()
        val binder = ViewGlassBinder.attach(
            targetView = child,
            surface = GlassSurface.DIALOGS,
            cornerRadiusPx = 24f,
            applyIntraWindowBackdropBlur = true,
            baseIntraBlurRadiusPx = 24,
        ) { spec ->
            callbackSpecs.add(spec)
        }
        assertThat(callbackSpecs).isEmpty()
        assertThat(binder.rimBoundsForTest).isEqualTo(Rect(0, 0, 200, 120))
        binder.invalidateGeometry()
        binder.detach()
        binder.detach()
    }

    @Test
    fun attachWithActiveRepository_appliesInsetsDrawsRimPixelsAndDetachesCleanly() {
        val env = createStartedEnv(material = 2)
        val attachedChild = object : View(mContext) {
            override fun isAttachedToWindow(): Boolean = true
        }
        attachedChild.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
        )
        attachedChild.layout(0, 0, 200, 120)

        val seenSpecs = mutableListOf<ExpressiveGlassSpec>()
        val insets = Rect(16, 12, 16, 12)
        val binder = ViewGlassBinder.attach(
            targetView = attachedChild,
            surface = GlassSurface.DIALOGS,
            cornerRadiusPx = 24f,
            applyIntraWindowBackdropBlur = false,
            baseIntraBlurRadiusPx = 0,
            contentInsetsProvider = { insets },
        ) { spec ->
            seenSpecs.add(spec)
        }

        try {
            assertThat(seenSpecs).isNotEmpty()
            assertThat(seenSpecs.last().isSurfaceActive(GlassSurface.DIALOGS)).isTrue()
            assertThat(binder.rimBoundsForTest).isEqualTo(Rect(16, 12, 184, 108))
            verify(env.sensorManager).registerListener(
                any<SensorEventListener>(),
                any<Sensor>(),
                eq(GlassLightTiltTracker.SAMPLING_PERIOD_US),
                eq(GlassLightTiltTracker.MAX_REPORT_LATENCY_US),
                any<Handler>(),
            )

            val bitmap = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            attachedChild.draw(canvas)
            val sc = shadowOf(canvas)
            assertThat(sc.roundRectPaintHistoryCount).isEqualTo(1)
            assertThat(sc.rectPaintHistoryCount).isEqualTo(0)
            val drawn = sc.getLastDrawnRoundRect()
            assertThat(Color.alpha(drawn.paint.color)).isGreaterThan(0)
            assertThat(drawn.right - drawn.left)
                .isWithin(1e-2f)
                .of(168f - drawn.paint.strokeWidth)
            assertThat(drawn.bottom - drawn.top)
                .isWithin(1e-2f)
                .of(96f - drawn.paint.strokeWidth)
            bitmap.recycle()

            binder.detach()
            env.clock.advanceTime(GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS)
            env.executor.runAllReady()
            verify(env.sensorManager).unregisterListener(any<SensorEventListener>())
        } finally {
            binder.detach()
            env.stop()
        }
    }

    @Test
    fun solidMaterial_leavesViewBinderAndNotificationBackgroundViewUntouched() {
        val env = createStartedEnv(material = 0)
        var attached = true
        val bgView = object : NotificationBackgroundView(mContext, null) {
            var lastBackdropEffect: RenderEffect? = null
            override fun isAttachedToWindow(): Boolean = attached
            override fun isShown(): Boolean = true
            override fun getWindowVisibility(): Int = View.VISIBLE
            override fun setBackdropRenderEffect(effect: RenderEffect?) {
                lastBackdropEffect = effect
                super.setBackdropRenderEffect(effect)
            }
            fun attachForTest() = super.onAttachedToWindow()
            fun detachForTest() = super.onDetachedFromWindow()
        }
        bgView.setCustomBackground(LayerDrawable(arrayOf(GradientDrawable(), GradientDrawable())))
        bgView.setRadius(24f, 24f)
        bgView.measure(
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
        )
        bgView.layout(0, 0, 240, 120)

        val child = object : View(mContext) {
            override fun isAttachedToWindow(): Boolean = true
        }
        child.measure(
            View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY),
        )
        child.layout(0, 0, 160, 80)
        val binder = ViewGlassBinder.attach(child, GlassSurface.DIALOGS, 16f)

        try {
            bgView.attachForTest()
            bgView.onVisibilityAggregated(true)
            assertThat(bgView.lastBackdropEffect).isNull()
            assertThat(bgView.clipToOutline).isFalse()
            assertThat(env.tracker.activeTokenCountForTest).isEqualTo(0)
            verify(env.sensorManager, never()).registerListener(
                any<SensorEventListener>(),
                any<Sensor>(),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )

            val bitmap = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            child.draw(canvas)
            val sc = shadowOf(canvas)
            assertThat(sc.roundRectPaintHistoryCount).isEqualTo(0)
            assertThat(sc.rectPaintHistoryCount).isEqualTo(0)
            bitmap.recycle()
        } finally {
            attached = false
            bgView.detachForTest()
            binder.detach()
            env.stop()
        }
    }

    @Test
    fun notificationBackgroundView_hiddenLeavesTiltOff_andIntraBlurToggles() {
        val env = createStartedEnv(material = 2)
        var shown = false
        val bgView = object : NotificationBackgroundView(mContext, null) {
            var lastBackdropEffect: RenderEffect? = null
            override fun isAttachedToWindow(): Boolean = true
            override fun isShown(): Boolean = shown
            override fun getWindowVisibility(): Int = if (shown) View.VISIBLE else View.GONE
            override fun setBackdropRenderEffect(effect: RenderEffect?) {
                lastBackdropEffect = effect
                super.setBackdropRenderEffect(effect)
            }
            fun attachForTest() = super.onAttachedToWindow()
            fun detachForTest() = super.onDetachedFromWindow()
        }
        bgView.setCustomBackground(LayerDrawable(arrayOf(GradientDrawable(), GradientDrawable())))
        bgView.setRadius(24f, 24f)
        bgView.setActualHeight(120)
        bgView.measure(
            View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY),
        )
        bgView.layout(0, 0, 240, 120)

        try {
            bgView.attachForTest()
            bgView.onVisibilityAggregated(false)
            assertThat(env.tracker.activeTokenCountForTest).isEqualTo(0)
            assertThat(bgView.lastBackdropEffect).isNull()
            verify(env.sensorManager, never()).registerListener(
                any<SensorEventListener>(),
                any<Sensor>(),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )

            shown = true
            bgView.onVisibilityAggregated(true)
            assertThat(env.tracker.activeTokenCountForTest).isEqualTo(0)
            assertThat(bgView.lastBackdropEffect).isNotNull()
            assertThat(bgView.clipToOutline).isTrue()

            env.systemSettings.putIntForUser(
                Settings.System.EOS_GLASS_MATERIAL,
                0,
                UserHandle.USER_SYSTEM,
            )
            env.executor.runAllReady()
            assertThat(bgView.lastBackdropEffect).isNull()
            assertThat(bgView.clipToOutline).isFalse()
        } finally {
            bgView.detachForTest()
            env.stop()
        }
    }

    @Test
    fun globalActionsLayout_solidHardwareBgTintsDirectly_andGlassWrapperUnwraps() {
        var directTintColor: Int? = null
        val hwBg = object : HardwareBgDrawable(true, true, mContext) {
            override fun setTint(tintColor: Int) {
                directTintColor = tintColor
                super.setTint(tintColor)
            }
        }
        val listContainer = LinearLayout(mContext).apply { id = android.R.id.list }
        val gaLayout = object : GlobalActionsLayout(mContext, null) {
            override fun getListView(): ViewGroup = listContainer
            override fun getSeparatedView(): ViewGroup? = null
            override fun shouldReverseListItems(): Boolean = false
            override fun getAnimationOffsetX(): Float = 0f
            override fun getAnimationOffsetY(): Float = 0f
            override fun getBackgroundDrawable(backgroundColor: Int): HardwareBgDrawable = hwBg
        }
        gaLayout.addView(listContainer)
        listContainer.background = hwBg

        // SOLID path: mGlassLayerWrapper is null, so HardwareBgDrawable gets setTint directly.
        gaLayout.updateBackground(0xFF112233.toInt())
        assertThat(directTintColor).isEqualTo(0xFF112233.toInt())

        // Glass wrapper path: wrapper identity is matched and inner HardwareBgDrawable tints.
        val wrapper = LayerDrawable(arrayOf(ColorDrawable(Color.TRANSPARENT), hwBg))
        listContainer.background = wrapper
        gaLayout.setGlassLayerWrapper(wrapper)
        gaLayout.updateBackground(0xFF445566.toInt())
        assertThat(directTintColor).isEqualTo(0xFF445566.toInt())
    }
}
