/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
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
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader
import com.android.systemui.eos.glass.ui.ViewGlassBinder
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserTracker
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
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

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
        // Calling detach twice is idempotent.
        binder.detach()
    }

    @Test
    fun attachWithActiveRepository_appliesInsetsRegistersTiltAndDetachesCleanly() {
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

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repo.start()
        tracker.start()
        executor.runAllReady()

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
            onSpecChanged = { spec -> seenSpecs.add(spec) },
            contentInsetsProvider = { insets },
        )

        try {
            assertThat(seenSpecs).isNotEmpty()
            assertThat(seenSpecs.last().isSurfaceActive(GlassSurface.DIALOGS)).isTrue()
            assertThat(binder.rimBoundsForTest).isEqualTo(Rect(16, 12, 184, 108))
            verify(sensorManager).registerListener(
                any<SensorEventListener>(),
                eq(gravity),
                eq(GlassLightTiltTracker.SAMPLING_PERIOD_US),
                eq(GlassLightTiltTracker.MAX_REPORT_LATENCY_US),
                any<Handler>(),
            )

            val bitmap = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            attachedChild.draw(canvas)
            bitmap.recycle()

            binder.detach()
            clock.advanceTime(GlassLightTiltTracker.IDLE_UNREGISTER_DELAY_MS)
            executor.runAllReady()
            verify(sensorManager).unregisterListener(any<SensorEventListener>())
        } finally {
            binder.detach()
            tracker.stop()
            repo.stop()
        }
    }
}
