/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.content.ComponentName
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.eos.glass.ui.LocalExpressiveGlassRepository
import com.android.systemui.eos.glass.ui.LocalGlassLightTiltTracker
import com.android.systemui.eos.glass.ui.expressiveGlass
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowWindowManagerGlobal
import org.robolectric.util.ReflectionHelpers
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@SmallTest
@Config(shadows = [ModifierExpressiveGlassComposeTest.CompatShadowWindowManagerGlobal::class])
@RunWith(AndroidJUnit4::class)
class ModifierExpressiveGlassComposeTest : SysuiTestCase() {

    @Implements(
        className = "android.view.WindowManagerGlobal",
        isInAndroidSdk = false,
    )
    class CompatShadowWindowManagerGlobal : ShadowWindowManagerGlobal() {
        override fun createWindowSessionDelegate(): WindowSessionDelegate =
            object : WindowSessionDelegate() {
                override fun addToDisplay(args: Array<Any>): Any {
                    val relayoutCls = Class.forName("android.view.WindowRelayoutResult")
                    val relayout = ReflectionHelpers.callConstructor(relayoutCls)
                    val expandedArgs = arrayOf(*args, relayout)
                    super.addToDisplay(expandedArgs)
                    val resCls = Class.forName("android.view.AddWindowResult")
                    val addResult = ReflectionHelpers.callConstructor(resCls)
                    ReflectionHelpers.setField(addResult, "relayoutResult", relayout)
                    ReflectionHelpers.setField(addResult, "returnCode", 0)
                    ReflectionHelpers.setField(addResult, "appVisible", true)
                    ReflectionHelpers.setField(addResult, "inTouchMode", inTouchMode)
                    return addResult
                }
            }


    }

    private val testDispatcher = UnconfinedTestDispatcher()
    private val composeRule = createComposeRule(effectContext = testDispatcher)

    @Rule
    @JvmField
    val testChain: RuleChain = RuleChain
        .outerRule(EosSameThreadWatchdogRule())
        .around(
            TestRule { base, _ ->
                object : Statement() {
                    override fun evaluate() {
                        val app = ApplicationProvider.getApplicationContext<Context>()
                        val cn = ComponentName(app, ComponentActivity::class.java)
                        val info = app.packageManager.getActivityInfo(cn, 0).apply {
                            theme = android.R.style.Theme_DeviceDefault_NoActionBar
                        }
                        shadowOf(app.packageManager).addOrUpdateActivity(info)
                        base.evaluate()
                    }
                }
            }
        )
        .around(composeRule)

    @Test
    fun expressiveGlassModifier_solidPreservesModifier_andTiltPlusTouchDoNotRecompose() {
        val scope = TestScope(testDispatcher)
        val clock = FakeSystemClock()
        val executor = FakeExecutor(clock)
        val sysSettings = FakeSettings()
        val secSettings = FakeSettings()
        val globSettings = FakeGlobalSettings(testDispatcher)
        val wm = mock<WindowManager>()
        whenever(wm.isCrossWindowBlurEnabled).thenReturn(true)
        val battery = mock<BatteryController>()
        whenever(battery.isPowerSave).thenReturn(false)

        val repo = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = executor,
            systemSettings = sysSettings,
            secureSettings = secSettings,
            globalSettings = globSettings,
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
        val wakefulness = mock<WakefulnessLifecycle>()
        whenever(wakefulness.wakefulness).thenReturn(WakefulnessLifecycle.WAKEFULNESS_AWAKE)

        val tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = scope,
            mainExecutor = executor,
            bgHandler = Handler(Looper.getMainLooper()),
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            wakefulnessLifecycle = wakefulness,
            glassRepository = repo,
            systemClock = clock,
        )
        repo.start()
        tracker.start()
        executor.runAllReady()

        var solidComposedCount = 0
        var solidModifierSame = false
        var liquidComposedCount = 0

        try {
            composeRule.setContent {
                CompositionLocalProvider(
                    LocalExpressiveGlassRepository provides repo,
                    LocalGlassLightTiltTracker provides tracker,
                ) {
                    val baseMod = Modifier.size(120.dp)
                    val resolvedSolid = baseMod.expressiveGlass(
                        surface = GlassSurface.QS_TILES,
                        shape = RoundedCornerShape(24.dp),
                        isLightTheme = false,
                    )
                    if (!repo.spec.value.isEffectiveActive) {
                        solidModifierSame = (resolvedSolid === baseMod)
                        solidComposedCount++
                    } else {
                        liquidComposedCount++
                    }
                    Box(
                        modifier = resolvedSolid.testTag("glass_box"),
                    ) {
                        Text("Tile")
                    }
                }
            }
            composeRule.waitForIdle()
            assertThat(solidComposedCount).isEqualTo(1)
            assertThat(solidModifierSame).isTrue()

            // Switch to LIQUID (1 recomposition for material transition).
            sysSettings.putIntForUser(
                Settings.System.EOS_GLASS_MATERIAL,
                2,
                UserHandle.USER_SYSTEM,
            )
            executor.runAllReady()
            composeRule.waitForIdle()
            val afterLiquid = liquidComposedCount
            assertThat(afterLiquid).isEqualTo(1)

            // Tilt emission, click, and finger drag must cause ZERO recompositions.
            tracker.setLightDirectionForTest(Offset(0.707f, -0.707f))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("glass_box").performTouchInput { click() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("glass_box").performTouchInput {
                down(Offset(20f, 20f))
                moveBy(Offset(40f, 15f))
                up()
            }
            composeRule.waitForIdle()
            assertThat(liquidComposedCount).isEqualTo(afterLiquid)
        } finally {
            tracker.stop()
            repo.stop()
        }
    }
}
