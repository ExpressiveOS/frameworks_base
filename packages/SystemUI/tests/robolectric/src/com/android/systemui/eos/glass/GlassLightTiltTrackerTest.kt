/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.settings.DisplayTracker
import com.android.systemui.settings.FakeUserFileManager
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.FakeConfigurationController
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.math.hypot
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class GlassLightTiltTrackerTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var testDispatcher: TestDispatcher
    private lateinit var testScope: TestScope
    private lateinit var fakeClock: FakeSystemClock
    private lateinit var fakeExecutor: FakeExecutor
    private lateinit var bgHandler: Handler
    private lateinit var systemSettings: FakeSettings
    private lateinit var secureSettings: FakeSettings
    private lateinit var globalSettings: FakeGlobalSettings
    private lateinit var windowManager: WindowManager
    private lateinit var configurationController: FakeConfigurationController
    private lateinit var userTracker: FakeUserTracker
    private lateinit var batteryController: BatteryController
    private lateinit var sensorManager: SensorManager
    private lateinit var gravitySensor: Sensor
    private lateinit var displayTracker: DisplayTracker
    private lateinit var display: Display
    private lateinit var wakefulnessLifecycle: WakefulnessLifecycle
    private val wakefulnessObservers = mutableListOf<WakefulnessLifecycle.Observer>()
    private var currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE
    private lateinit var repository: ExpressiveGlassRepository
    private lateinit var qsThemeRepository: EosQsThemeRepository
    private lateinit var tracker: GlassLightTiltTracker

    private var displayState = Display.STATE_ON
    private var displayRotation = Surface.ROTATION_0
    private var powerSave = false

    @Before
    fun setUp() {
        testDispatcher = UnconfinedTestDispatcher()
        testScope = TestScope(testDispatcher)
        fakeClock = FakeSystemClock()
        fakeExecutor = FakeExecutor(fakeClock)
        bgHandler = Handler(Looper.getMainLooper())
        systemSettings = FakeSettings()
        secureSettings = FakeSettings()
        globalSettings = FakeGlobalSettings(testDispatcher)
        windowManager = mock()
        whenever(windowManager.isCrossWindowBlurEnabled).thenReturn(true)
        configurationController = FakeConfigurationController()
        userTracker = FakeUserTracker()
        batteryController = mock()
        powerSave = false
        whenever(batteryController.isPowerSave).thenAnswer { powerSave }

        sensorManager = mock()
        gravitySensor = mock()
        whenever(sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)).thenReturn(gravitySensor)
        whenever(
            sensorManager.registerListener(
                any<SensorEventListener>(),
                eq(gravitySensor),
                any<Int>(),
                any<Int>(),
                any<Handler>(),
            )
        ).thenReturn(true)

        display = mock()
        displayState = Display.STATE_ON
        displayRotation = Surface.ROTATION_0
        whenever(display.state).thenAnswer { displayState }
        whenever(display.rotation).thenAnswer { displayRotation }
        displayTracker = mock()
        whenever(displayTracker.defaultDisplayId).thenReturn(Display.DEFAULT_DISPLAY)
        whenever(displayTracker.getDisplay(Display.DEFAULT_DISPLAY)).thenReturn(display)

        wakefulnessObservers.clear()
        currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE
        wakefulnessLifecycle = mock()
        whenever(wakefulnessLifecycle.wakefulness).thenAnswer { currentWakefulness }
        whenever(wakefulnessLifecycle.addObserver(any())).thenAnswer { inv ->
            wakefulnessObservers.add(inv.getArgument(0))
            Unit
        }
        whenever(wakefulnessLifecycle.removeObserver(any())).thenAnswer { inv ->
            wakefulnessObservers.remove(inv.getArgument(0) as WakefulnessLifecycle.Observer)
            Unit
        }

        repository = ExpressiveGlassRepository(
            context = mContext,
            mainExecutor = fakeExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            globalSettings = globalSettings,
            windowManager = windowManager,
            configurationController = configurationController,
            userTracker = userTracker,
            batteryController = batteryController,
        )
        qsThemeRepository = EosQsThemeRepository(
            context = mContext,
            mainExecutor = fakeExecutor,
            backgroundExecutor = fakeExecutor,
            systemSettings = systemSettings,
            secureSettings = secureSettings,
            userTracker = userTracker,
            userFileManager = FakeUserFileManager(),
        )
        tracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = testScope,
            mainExecutor = fakeExecutor,
            bgHandler = bgHandler,
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            wakefulnessLifecycle = wakefulnessLifecycle,
            glassRepository = repository,
            qsThemeRepository = qsThemeRepository,
            systemClock = fakeClock,
        )
    }

    @After
    fun tearDown() {
        tracker.stop()
        qsThemeRepository.stop()
        repository.stop()
    }

    @Test
    fun sensorLifecycle_registersOnlyWhenSurfaceShownAndActive() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        tracker.start()
        fakeExecutor.runAllReady()

        verify(sensorManager, never()).registerListener(
            any<SensorEventListener>(),
            any<Sensor>(),
            any<Int>(),
            any<Int>(),
            any<Handler>(),
        )

        val tokenA = Any()
        val tokenB = Any()
        tracker.onSurfaceShown(tokenA)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )

        tracker.onSurfaceShown(tokenB)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            any<Int>(),
            any<Int>(),
            any<Handler>(),
        )

        tracker.onSurfaceHidden(tokenA)
        fakeClock.advanceTime(1_500L)
        fakeExecutor.runAllReady()
        verify(sensorManager, never()).unregisterListener(any<SensorEventListener>())

        tracker.onSurfaceHidden(tokenB)
        fakeClock.advanceTime(500L)
        fakeExecutor.runAllReady()
        verify(sensorManager, never()).unregisterListener(any<SensorEventListener>())

        val tokenC = Any()
        tracker.onSurfaceShown(tokenC)
        fakeClock.advanceTime(1_500L)
        fakeExecutor.runAllReady()
        verify(sensorManager, never()).unregisterListener(any<SensorEventListener>())
    }

    @Test
    fun sensorLifecycle_unregistersImmediatelyOnScreenOffAndBatterySaverAndAfterIdleTimeout() {
        val displayCaptor = argumentCaptor<DisplayTracker.Callback>()
        val batteryCaptor = argumentCaptor<BatteryController.BatteryStateChangeCallback>()
        val sensorCaptor = argumentCaptor<SensorEventListener>()

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        verify(batteryController).addCallback(batteryCaptor.capture())
        tracker.start()
        verify(displayTracker).addDisplayChangeCallback(displayCaptor.capture(), any())

        val token = Any()
        tracker.onSurfaceShown(token)
        fakeExecutor.runAllReady()
        verify(sensorManager).registerListener(
            sensorCaptor.capture(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )

        displayState = Display.STATE_OFF
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).unregisterListener(sensorCaptor.firstValue)

        displayState = Display.STATE_ON
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(2)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )

        powerSave = true
        batteryCaptor.firstValue.onPowerSaveChanged(true)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(2)).unregisterListener(any<SensorEventListener>())

        powerSave = false
        batteryCaptor.firstValue.onPowerSaveChanged(false)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(3)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )

        tracker.onSurfaceHidden(token)
        fakeClock.advanceTime(999L)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(2)).unregisterListener(any<SensorEventListener>())

        fakeClock.advanceTime(1L)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(3)).unregisterListener(any<SensorEventListener>())
    }

    @Test
    fun sensorLifecycle_negativeGatesPreventRegistrationAndTiltDisableUnregistersImmediately() {
        val displayCaptor = argumentCaptor<DisplayTracker.Callback>()
        val token = Any()

        // 1. SOLID leaves sensor unregistered even when token is shown.
        repository.start()
        tracker.start()
        verify(displayTracker).addDisplayChangeCallback(displayCaptor.capture(), any())
        tracker.onSurfaceShown(token)
        fakeExecutor.runAllReady()

        // 2. LIQUID with tiltEnabled=0 leaves sensor unregistered.
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_TILT_ENABLED,
            0,
            UserHandle.USER_SYSTEM,
        )
        fakeExecutor.runAllReady()

        // 3. Animations disabled leaves sensor unregistered.
        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_TILT_ENABLED,
            1,
            UserHandle.USER_SYSTEM,
        )
        globalSettings.putFloat(Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        fakeExecutor.runAllReady()

        // 4. Display off leaves sensor unregistered even after animations return.
        displayState = Display.STATE_OFF
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        globalSettings.putFloat(Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        fakeExecutor.runAllReady()
        verify(sensorManager, never()).registerListener(
            any<SensorEventListener>(),
            any<Sensor>(),
            any<Int>(),
            any<Int>(),
            any<Handler>(),
        )

        // Turning display on registers once, and disabling tilt immediately unregisters.
        displayState = Display.STATE_ON
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )

        systemSettings.putIntForUser(
            Settings.System.EOS_GLASS_TILT_ENABLED,
            0,
            UserHandle.USER_SYSTEM,
        )
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).unregisterListener(any<SensorEventListener>())
    }

    @Test
    fun sensorEmission_dispatchesCoalescedUiListenersStrictlyOnMainThreadFromBgHandlerThread() {
        val bgThread = HandlerThread("TiltBgSensorTest").apply { start() }
        val realBgHandler = Handler(bgThread.looper)
        val bgClock = FakeSystemClock()
        val mainHandler = Handler(Looper.getMainLooper())
        val mainHandlerExecutor = object : DelayableExecutor {
            override fun execute(command: Runnable) {
                mainHandler.post(command)
            }

            override fun executeDelayed(
                r: Runnable,
                delay: Long,
                unit: TimeUnit,
            ): Runnable {
                mainHandler.postDelayed(r, unit.toMillis(delay))
                return Runnable { mainHandler.removeCallbacks(r) }
            }

            override fun executeAtTime(
                r: Runnable,
                uptimeMillis: Long,
                unit: TimeUnit,
            ): Runnable {
                mainHandler.postAtTime(r, unit.toMillis(uptimeMillis))
                return Runnable { mainHandler.removeCallbacks(r) }
            }
        }
        val threadedTracker = GlassLightTiltTracker(
            context = mContext,
            applicationScope = testScope,
            mainExecutor = mainHandlerExecutor,
            bgHandler = realBgHandler,
            sensorManager = sensorManager,
            displayTracker = displayTracker,
            wakefulnessLifecycle = wakefulnessLifecycle,
            glassRepository = repository,
            qsThemeRepository = qsThemeRepository,
            systemClock = bgClock,
        )
        try {
            val sensorCaptor = argumentCaptor<SensorEventListener>()
            val mainThreadFlags = mutableListOf<Boolean>()
            val floatDirections = mutableListOf<Offset>()
            val offsetDirections = mutableListOf<Offset>()

            systemSettings.putIntForUser(
                Settings.System.EOS_GLASS_MATERIAL,
                2,
                UserHandle.USER_SYSTEM,
            )
            repository.start()
            threadedTracker.start()
            fakeExecutor.runAllReady()

            val floatListener = GlassLightTiltTracker.TiltFloatListener { lx, ly ->
                mainThreadFlags.add(Looper.getMainLooper().isCurrentThread)
                floatDirections.add(Offset(lx, ly))
            }
            val offsetListener = Consumer<Offset> { offset ->
                mainThreadFlags.add(Looper.getMainLooper().isCurrentThread)
                offsetDirections.add(offset)
            }
            threadedTracker.addTiltFloatListener(floatListener)
            threadedTracker.addTiltListener(offsetListener)
            mainThreadFlags.clear()
            floatDirections.clear()
            offsetDirections.clear()

            val token = Any()
            threadedTracker.onSurfaceShown(token)
            shadowOf(Looper.getMainLooper()).idle()
            verify(sensorManager).registerListener(
                sensorCaptor.capture(),
                eq(gravitySensor),
                eq(50_000),
                eq(100_000),
                eq(realBgHandler),
            )
            val sensorListener = sensorCaptor.firstValue

            val bgDone = CountDownLatch(1)
            realBgHandler.post {
                val e1 = mockGravityEvent(-8f, 0f, 0f)
                val e2 = mockGravityEvent(0f, 9.81f, 0f)
                val e3 = mockGravityEvent(8f, 4f, 0f)
                bgClock.advanceTime(50L)
                sensorListener.onSensorChanged(e1)
                bgClock.advanceTime(50L)
                sensorListener.onSensorChanged(e2)
                bgClock.advanceTime(50L)
                sensorListener.onSensorChanged(e3)
                bgDone.countDown()
            }
            assertThat(bgDone.await(3, TimeUnit.SECONDS)).isTrue()

            // Before draining Main Looper, UI listeners must NOT have been called off-thread.
            assertThat(floatDirections).isEmpty()
            assertThat(offsetDirections).isEmpty()

            shadowOf(Looper.getMainLooper()).idle()
            assertThat(mainThreadFlags).isNotEmpty()
            assertThat(mainThreadFlags.all { it }).isTrue()
            // Burst of 3 emissions before main drain must coalesce to a single UI callback.
            assertThat(floatDirections).hasSize(1)
            assertThat(offsetDirections).hasSize(1)
            assertThat(floatDirections.single()).isEqualTo(threadedTracker.lightDirection.value)
        } finally {
            threadedTracker.stop()
            bgThread.quitSafely()
        }
    }

    @Test
    fun wakefulnessGoingToSleep_unregistersImmediatelyWithoutDisplayStateEvent() {
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        tracker.start()

        val token = Any()
        tracker.onSurfaceShown(token)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )

        // Display state stays ON, yet WakefulnessLifecycle sleep must immediately unregister.
        currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_GOING_TO_SLEEP
        wakefulnessObservers.toList().forEach { it.onStartedGoingToSleep() }
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).unregisterListener(any<SensorEventListener>())

        val secondToken = Any()
        tracker.onSurfaceShown(secondToken)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(),
            any<Sensor>(),
            any<Int>(),
            any<Int>(),
            any<Handler>(),
        )

        currentWakefulness = WakefulnessLifecycle.WAKEFULNESS_WAKING
        wakefulnessObservers.toList().forEach { it.onStartedWakingUp() }
        fakeExecutor.runAllReady()
        verify(sensorManager, times(2)).registerListener(
            any<SensorEventListener>(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )
    }

    @Test
    fun tiltProjection_rotatesCorrectlyAcrossAllFourDisplayRotations() {
        val displayCaptor = argumentCaptor<DisplayTracker.Callback>()
        val sensorCaptor = argumentCaptor<SensorEventListener>()

        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        tracker.start()
        verify(displayTracker).addDisplayChangeCallback(displayCaptor.capture(), any())

        val token = Any()
        tracker.onSurfaceShown(token)
        fakeExecutor.runAllReady()
        verify(sensorManager).registerListener(
            sensorCaptor.capture(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )
        val listener = sensorCaptor.firstValue

        fun feedAsymmetricGravity() {
            // Device sky gravity (-8, +4, 0) maps to 4 distinct quadrants across rotations.
            val event = mockGravityEvent(-8.0f, 4.0f, 0f)
            repeat(20) {
                fakeClock.advanceTime(50L)
                listener.onSensorChanged(event)
            }
        }

        // ROTATION_0: ux = -8, uy = -4 -> (-0.8944, -0.4472).
        displayRotation = Surface.ROTATION_0
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        feedAsymmetricGravity()
        val r0 = tracker.lightDirection.value
        assertThat(hypot(r0.x, r0.y)).isWithin(1e-3f).of(1f)
        assertThat(r0.x).isWithin(0.08f).of(-0.8944f)
        assertThat(r0.y).isWithin(0.08f).of(-0.4472f)

        // ROTATION_90: ux = -4, uy = +8 -> (-0.4472, +0.8944).
        displayRotation = Surface.ROTATION_90
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        feedAsymmetricGravity()
        val r90 = tracker.lightDirection.value
        assertThat(r90.x).isWithin(0.08f).of(-0.4472f)
        assertThat(r90.y).isWithin(0.08f).of(0.8944f)

        // ROTATION_180: ux = +8, uy = +4 -> (+0.8944, +0.4472).
        displayRotation = Surface.ROTATION_180
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        feedAsymmetricGravity()
        val r180 = tracker.lightDirection.value
        assertThat(r180.x).isWithin(0.08f).of(0.8944f)
        assertThat(r180.y).isWithin(0.08f).of(0.4472f)

        // ROTATION_270: ux = +4, uy = -8 -> (+0.4472, -0.8944).
        displayRotation = Surface.ROTATION_270
        displayCaptor.firstValue.onDisplayChanged(Display.DEFAULT_DISPLAY)
        fakeExecutor.runAllReady()
        feedAsymmetricGravity()
        val r270 = tracker.lightDirection.value
        assertThat(r270.x).isWithin(0.08f).of(0.4472f)
        assertThat(r270.y).isWithin(0.08f).of(-0.8944f)
    }

    @Test
    fun tiltFilter_enforcesLowPassSmoothingAndDeadband() {
        val sensorCaptor = argumentCaptor<SensorEventListener>()
        systemSettings.putIntForUser(Settings.System.EOS_GLASS_MATERIAL, 2, UserHandle.USER_SYSTEM)
        repository.start()
        tracker.start()

        val token = Any()
        tracker.onSurfaceShown(token)
        fakeExecutor.runAllReady()
        verify(sensorManager).registerListener(
            sensorCaptor.capture(),
            eq(gravitySensor),
            eq(50_000),
            eq(100_000),
            eq(bgHandler),
        )
        val listener = sensorCaptor.firstValue
        val initial = tracker.lightDirection.value

        val upright = mockGravityEvent(0f, 9.81f, 0f)
        repeat(15) {
            fakeClock.advanceTime(50L)
            listener.onSensorChanged(upright)
        }
        val settled = tracker.lightDirection.value
        assertThat(settled).isNotEqualTo(initial)

        // Sub-threshold jitter (< 0.015 rad) is suppressed.
        fakeClock.advanceTime(50L)
        listener.onSensorChanged(mockGravityEvent(-0.04f, 9.81f, 0f))
        assertThat(tracker.lightDirection.value).isEqualTo(settled)

        // Step tilt emits immediately (>= 32ms) while smoothed by low-pass filter (tau=80ms).
        val tiltedLeft = mockGravityEvent(-7.0f, 7.0f, 0f)
        fakeClock.advanceTime(50L)
        listener.onSensorChanged(tiltedLeft)
        val afterFirstEmit = tracker.lightDirection.value
        assertThat(afterFirstEmit).isNotEqualTo(settled)
        assertThat(afterFirstEmit.x).isIn(Range.closed(-0.55f, -0.05f))

        // Follow-up tilt within < 32ms of previous emission is throttled.
        val hardLeft = mockGravityEvent(-9.5f, 1.0f, 0f)
        fakeClock.advanceTime(10L)
        listener.onSensorChanged(hardLeft)
        assertThat(tracker.lightDirection.value).isEqualTo(afterFirstEmit)

        // Once >= 32ms elapses since emission, next tilt emits cleanly.
        fakeClock.advanceTime(32L)
        listener.onSensorChanged(hardLeft)
        assertThat(tracker.lightDirection.value).isNotEqualTo(afterFirstEmit)
    }

    @Test
    fun qsLiquidGlassUnderSolidMaterial_registersOnlyWhileRuntimeGatesPass() {
        repository.start()
        qsThemeRepository.start()
        tracker.start()
        fakeExecutor.runAllReady()

        val token = Any()
        tracker.onSurfaceShown(token)
        verify(sensorManager, never()).registerListener(
            any<SensorEventListener>(), any<Sensor>(), any<Int>(), any<Int>(), any<Handler>(),
        )

        qsThemeRepository.selectPreset(EosQsPreset.LIQUID_GLASS)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).registerListener(
            any<SensorEventListener>(), any<Sensor>(), any<Int>(), any<Int>(), any<Handler>(),
        )

        powerSave = true
        repository.onPowerSaveChanged(true)
        fakeExecutor.runAllReady()
        verify(sensorManager, times(1)).unregisterListener(any<SensorEventListener>())
    }

    private fun mockGravityEvent(gx: Float, gy: Float, gz: Float): SensorEvent {
        val ctor = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
        ctor.isAccessible = true
        val event = ctor.newInstance(3)
        event.values[0] = gx
        event.values[1] = gy
        event.values[2] = gz
        return event
    }
}
