/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.whatsnew

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.UserInfo
import android.os.UserHandle
import android.provider.Settings
import android.testing.TestableLooper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.settings.FakeUserTracker
import com.android.systemui.statusbar.policy.DeviceProvisionedController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.concurrency.FakeExecutor
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import java.io.PrintWriter
import java.io.StringWriter
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class WhatsNewTourCoordinatorTest : SysuiTestCase() {

    @get:Rule(order = 1)
    val watchdog = EosSameThreadWatchdogRule(10_000L)

    private data class LaunchedTour(val intent: Intent, val user: UserHandle)

    private lateinit var clock: FakeSystemClock
    private lateinit var executor: FakeExecutor
    private lateinit var secureSettings: FakeSettings
    private lateinit var userTracker: FakeUserTracker
    private lateinit var deviceProvisionedController: DeviceProvisionedController
    private lateinit var keyguardStateController: KeyguardStateController
    private lateinit var wakefulnessLifecycle: WakefulnessLifecycle

    private val provisionedListeners =
        mutableSetOf<DeviceProvisionedController.DeviceProvisionedListener>()
    private val keyguardCallbacks = mutableSetOf<KeyguardStateController.Callback>()
    private val wakeObservers = mutableSetOf<WakefulnessLifecycle.Observer>()
    private val launchedTours = mutableListOf<LaunchedTour>()

    private var deviceProvisioned = true
    private val userSetupByUser = mutableMapOf(0 to true, 10 to true)
    private var keyguardShowing = false
    private var keyguardOccluded = false
    private var wakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE
    private var inCall = false
    private var buildVersion = "ExpressiveOS-17.0-20261213-kodiak-2.0"
    private var throwOnStart: RuntimeException? = null

    private var activeCoordinator: WhatsNewTourCoordinator? = null

    @Before
    fun setUp() {
        clock = FakeSystemClock()
        executor = FakeExecutor(clock)
        secureSettings = FakeSettings()
        userTracker = FakeUserTracker()
        userTracker.set(listOf(UserInfo(0, "Owner", 0)), 0)

        provisionedListeners.clear()
        keyguardCallbacks.clear()
        wakeObservers.clear()
        launchedTours.clear()

        deviceProvisioned = true
        userSetupByUser.clear()
        userSetupByUser[0] = true
        userSetupByUser[10] = true
        keyguardShowing = false
        keyguardOccluded = false
        wakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE
        inCall = false
        buildVersion = "ExpressiveOS-17.0-20261213-kodiak-2.0"
        throwOnStart = null

        deviceProvisionedController = mock()
        whenever(deviceProvisionedController.isDeviceProvisioned).thenAnswer { deviceProvisioned }
        whenever(deviceProvisionedController.isUserSetup(any())).thenAnswer { inv ->
            userSetupByUser[inv.getArgument<Int>(0)] ?: false
        }
        whenever(deviceProvisionedController.addCallback(any())).thenAnswer { inv ->
            provisionedListeners.add(inv.getArgument(0))
            Unit
        }
        whenever(deviceProvisionedController.removeCallback(any())).thenAnswer { inv ->
            provisionedListeners.remove(inv.getArgument(0))
            Unit
        }

        keyguardStateController = mock()
        whenever(keyguardStateController.isShowing).thenAnswer { keyguardShowing }
        whenever(keyguardStateController.isOccluded).thenAnswer { keyguardOccluded }
        whenever(keyguardStateController.addCallback(any())).thenAnswer { inv ->
            keyguardCallbacks.add(inv.getArgument(0))
            Unit
        }
        whenever(keyguardStateController.removeCallback(any())).thenAnswer { inv ->
            keyguardCallbacks.remove(inv.getArgument(0))
            Unit
        }

        wakefulnessLifecycle = mock()
        whenever(wakefulnessLifecycle.wakefulness).thenAnswer { wakefulness }
        whenever(wakefulnessLifecycle.addObserver(any())).thenAnswer { inv ->
            wakeObservers.add(inv.getArgument(0))
            Unit
        }
        whenever(wakefulnessLifecycle.removeObserver(any())).thenAnswer { inv ->
            wakeObservers.remove(inv.getArgument(0))
            Unit
        }
    }

    @After
    fun tearDown() {
        activeCoordinator?.stop()
        activeCoordinator = null
    }

    private fun advanceTime(ms: Long) {
        clock.advanceTime(ms)
        executor.runAllReady()
    }

    private fun createCoordinator(): WhatsNewTourCoordinator {
        return WhatsNewTourCoordinator(
            context = mContext,
            mainExecutor = executor,
            deviceProvisionedController = deviceProvisionedController,
            keyguardStateController = keyguardStateController,
            wakefulnessLifecycle = wakefulnessLifecycle,
            userTracker = userTracker,
            secureSettings = secureSettings,
            telecomManager = null,
            buildVersionProvider = { buildVersion },
            inCallProvider = { inCall },
            activityStarter = { intent, user ->
                throwOnStart?.let { throw it }
                launchedTours.add(LaunchedTour(intent, user))
            },
        ).also { activeCoordinator = it }
    }

    @Test
    fun upgradeFirstUnlock_launchesUpdateModeAfterSettleAndGuardsOncePerBoot() {
        keyguardShowing = true
        val coordinator = createCoordinator()
        coordinator.start()
        executor.runAllReady()

        advanceTime(2_000L)
        assertThat(launchedTours).isEmpty()

        // First unlock on upgraded device (seenRev=0, userSetup=true at boot).
        keyguardShowing = false
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }

        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS - 1L)
        assertThat(launchedTours).isEmpty()

        advanceTime(1L)
        assertThat(launchedTours).hasSize(1)
        val launched = launchedTours.single()
        assertThat(launched.user).isEqualTo(UserHandle.of(0))
        assertThat(launched.intent.component?.packageName)
            .isEqualTo(WhatsNewTourContract.SETTINGS_PACKAGE)
        assertThat(launched.intent.component?.className)
            .isEqualTo(WhatsNewTourContract.TOUR_ACTIVITY_CLASS)
        val expectedFlags =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        assertThat(launched.intent.flags and expectedFlags).isEqualTo(expectedFlags)
        assertThat(launched.intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_UPDATE)
        assertThat(launched.intent.getIntExtra(WhatsNewTourContract.EXTRA_FROM_REV, -1))
            .isEqualTo(0)
        assertThat(launched.intent.getStringExtra(WhatsNewTourContract.EXTRA_BUILD_VERSION))
            .isEqualTo(buildVersion)

        // Subsequent lock -> unlock on same boot does not relaunch even before user dismisses tour.
        keyguardShowing = true
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        keyguardShowing = false
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        advanceTime(2_000L)
        assertThat(launchedTours).hasSize(1)

        val sw = StringWriter()
        coordinator.dump(PrintWriter(sw), emptyArray())
        assertThat(sw.toString()).contains(
            "WhatsNewTourCoordinator: latestRev=1 userId=0 seenRev=0 mode=update launchedThisBoot=true"
        )
    }

    @Test
    fun cleanInstallZeroToOneSetupTransition_persistsCleanInstallModeAndRecoversAcrossRestart() {
        deviceProvisioned = false
        userSetupByUser[0] = false
        keyguardShowing = false

        val coordinator = createCoordinator()
        coordinator.start()
        executor.runAllReady()

        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)
        advanceTime(2_000L)
        assertThat(launchedTours).isEmpty()

        // Setup Wizard finishes (0 -> 1), then SystemUI restarts before settle completes.
        deviceProvisioned = true
        userSetupByUser[0] = true
        provisionedListeners.toList().forEach {
            it.onDeviceProvisionedChanged()
            it.onUserSetupChanged()
        }
        advanceTime(200L)
        assertThat(launchedTours).isEmpty()
        coordinator.stop()

        // Restarted SystemUI sees isUserSetup(0)==true but recovers persisted clean_install mode.
        val restarted = createCoordinator()
        restarted.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(launchedTours).hasSize(1)
        val launched = launchedTours.single()
        assertThat(launched.user).isEqualTo(UserHandle.of(0))
        assertThat(launched.intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)
        assertThat(launched.intent.getIntExtra(WhatsNewTourContract.EXTRA_FROM_REV, -1))
            .isEqualTo(0)
    }

    @Test
    fun hotfixWithSeenRevEqualLatestCatalogRev_suppressesLaunch() {
        secureSettings.putIntForUser(
            Settings.Secure.EOS_WHATS_NEW_SEEN_REV,
            WhatsNewTourContract.LATEST_CATALOG_REV,
            0,
        )
        val coordinator = createCoordinator()
        coordinator.start()
        advanceTime(5_000L)
        assertThat(launchedTours).isEmpty()
    }

    @Test
    fun keyguardOccludedUnprovisionedOrMidSettleSleep_suppressesAndCancelsPendingLaunch() {
        // Start occluded (e.g. lockscreen camera or emergency dialer).
        keyguardShowing = false
        keyguardOccluded = true
        val coordinator = createCoordinator()
        coordinator.start()
        advanceTime(2_000L)
        assertThat(launchedTours).isEmpty()

        // Un-occlude -> settle timer starts, but device starts going to sleep at 300ms -> cancel!
        keyguardOccluded = false
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        advanceTime(300L)
        assertThat(launchedTours).isEmpty()

        wakefulness = WakefulnessLifecycle.WAKEFULNESS_GOING_TO_SLEEP
        wakeObservers.toList().forEach { it.onStartedGoingToSleep() }
        advanceTime(2_000L)
        assertThat(launchedTours).isEmpty()

        // Wake back up while deviceProvisioned=false -> still suppressed.
        deviceProvisioned = false
        wakefulness = WakefulnessLifecycle.WAKEFULNESS_AWAKE
        wakeObservers.toList().forEach { it.onFinishedWakingUp() }
        advanceTime(2_000L)
        assertThat(launchedTours).isEmpty()

        // Device provisioned -> launches cleanly after 600ms settle.
        deviceProvisioned = true
        provisionedListeners.toList().forEach { it.onDeviceProvisionedChanged() }
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)
        assertThat(launchedTours).hasSize(1)
    }

    @Test
    fun activeCallAtUnlock_defersLaunchUntilCallEndsOnUnlockedScreen() {
        inCall = true
        val coordinator = createCoordinator()
        coordinator.start()

        advanceTime(1_500L)
        assertThat(launchedTours).isEmpty()

        // User hangs up call on already-unlocked screen (no keyguard/wakefulness transition).
        inCall = false
        advanceTime(2_000L)
        assertThat(launchedTours).isEmpty()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)
        assertThat(launchedTours).hasSize(1)
        assertThat(launchedTours.single().intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_UPDATE)
    }

    @Test
    fun secondaryUserIsolationAndMissingActivitySafety_doNotCrashOrLeakAcrossUsers() {
        // User 0 already saw rev 1; secondary user 10 is brand new (userSetup=false).
        secureSettings.putIntForUser(
            Settings.Secure.EOS_WHATS_NEW_SEEN_REV,
            WhatsNewTourContract.LATEST_CATALOG_REV,
            0,
        )
        userSetupByUser[10] = false

        val coordinator = createCoordinator()
        coordinator.start()
        advanceTime(1_000L)
        assertThat(launchedTours).isEmpty()

        // Switch to secondary user 10 while user 10 setup is still running.
        userTracker.set(
            listOf(UserInfo(0, "Owner", 0), UserInfo(10, "Secondary", 0)),
            1,
        )
        executor.runAllReady()
        advanceTime(1_000L)
        assertThat(launchedTours).isEmpty()
        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 10)
        ).isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)

        // First launch attempt throws ActivityNotFoundException -> must not crash and must retry.
        throwOnStart = ActivityNotFoundException("Settings tour activity not installed yet")
        userSetupByUser[10] = true
        provisionedListeners.toList().forEach { it.onUserSetupChanged() }
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)
        assertThat(launchedTours).isEmpty()

        // Once activity becomes available and user unlocks again, user 10 launches clean_install.
        throwOnStart = null
        keyguardShowing = true
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        keyguardShowing = false
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(launchedTours).hasSize(1)
        val launched10 = launchedTours.single()
        assertThat(launched10.user).isEqualTo(UserHandle.of(10))
        assertThat(launched10.intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)
    }
}
