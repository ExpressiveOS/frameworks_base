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
import com.android.systemui.util.settings.FakeGlobalSettings
import com.android.systemui.util.settings.FakeSettings
import com.android.systemui.util.time.FakeSystemClock
import com.google.common.truth.Truth.assertThat
import java.io.PrintWriter
import java.io.StringWriter
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
    private lateinit var globalSettings: FakeGlobalSettings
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
    private var deviceUpgrading = true
    private var buildVersion = "ExpressiveOS-17.0-20261213-kodiak-2.0"
    private var throwOnStart: RuntimeException? = null

    private var activeCoordinator: WhatsNewTourCoordinator? = null

    @Before
    fun setUp() {
        clock = FakeSystemClock()
        executor = FakeExecutor(clock)
        secureSettings = FakeSettings()
        globalSettings = FakeGlobalSettings(UnconfinedTestDispatcher())
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 7)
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
        deviceUpgrading = true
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
            globalSettings = globalSettings,
            telecomManager = null,
            buildVersionProvider = { buildVersion },
            inCallProvider = { inCall },
            isDeviceUpgradingProvider = { deviceUpgrading },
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
        deviceUpgrading = false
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
        deviceUpgrading = false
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

    @Test
    fun backupRestoredSeenRevWithStaleCleanInstall_clearsPersistedInstallMode() {
        secureSettings.putIntForUser(
            Settings.Secure.EOS_WHATS_NEW_SEEN_REV,
            WhatsNewTourContract.LATEST_CATALOG_REV,
            0,
        )
        secureSettings.putStringForUser(
            Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE,
            WhatsNewTourContract.MODE_CLEAN_INSTALL,
            0,
        )

        val coordinator = createCoordinator()
        coordinator.start()
        advanceTime(1_000L)

        assertThat(launchedTours).isEmpty()
        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEmpty()

        // Even if a stale clean_install string exists when seen_rev > 0, resolveInstallMode
        // always returns update and clears the stale clean_install marker.
        secureSettings.putStringForUser(
            Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE,
            WhatsNewTourContract.MODE_CLEAN_INSTALL,
            0,
        )
        assertThat(coordinator.resolveInstallMode(userId = 0, seenRev = 1))
            .isEqualTo(WhatsNewTourContract.MODE_UPDATE)
        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEmpty()
    }

    @Test
    fun bootCountGuard_suppressesDuplicateLaunchAcrossSystemUiProcessRestart_andRelaunchesOnNextBoot() {
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 12)
        val first = createCoordinator()
        first.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(launchedTours).hasSize(1)
        assertThat(
            secureSettings.getIntForUser(Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT, -1, 0)
        ).isEqualTo(12)
        first.stop()

        // Simulated SystemUI crash/restart on the SAME boot (BOOT_COUNT == 12) must NOT relaunch.
        val restartedSameBoot = createCoordinator()
        restartedSameBoot.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS + 2_000L)
        assertThat(launchedTours).hasSize(1)
        restartedSameBoot.stop()

        // Next device reboot (BOOT_COUNT == 13) while tour still incomplete (seen_rev == 0)
        // DOES relaunch and updates EOS_WHATS_NEW_LAST_BOOT_COUNT to 13.
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 13)
        val nextBoot = createCoordinator()
        nextBoot.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)
        assertThat(launchedTours).hasSize(2)
        assertThat(
            secureSettings.getIntForUser(Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT, -1, 0)
        ).isEqualTo(13)
    }

    @Test
    fun preProvisionedCleanFlashVsOtaUpgrade_usesIsDeviceUpgradingAndPersistsDurably() {
        // Case 1: Minimal/provisioned clean flash (setupDone == true, seenRev == 0, seenBuild == null,
        // isDeviceUpgrading == false) classifies and persists clean_install.
        deviceUpgrading = false
        val cleanCoord = createCoordinator()
        cleanCoord.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)
        assertThat(launchedTours).hasSize(1)
        assertThat(launchedTours.single().intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)
        cleanCoord.stop()

        // Case 2: OTA upgrade (isDeviceUpgrading == true) persists "update" immediately at boot
        // even while locked, so a reboot before first unlock (where isDeviceUpgrading flips false)
        // still launches in "update" mode.
        launchedTours.clear()
        secureSettings = FakeSettings()
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 20)
        keyguardShowing = true
        deviceUpgrading = true

        val otaFirstBoot = createCoordinator()
        otaFirstBoot.start()
        executor.runAllReady()
        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEqualTo(WhatsNewTourContract.MODE_UPDATE)
        assertThat(launchedTours).isEmpty()
        otaFirstBoot.stop()

        // Reboot before unlocking -> BOOT_COUNT=21, isDeviceUpgrading=false, then unlock.
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 21)
        deviceUpgrading = false
        keyguardShowing = false
        val otaSecondBoot = createCoordinator()
        otaSecondBoot.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(launchedTours).hasSize(1)
        assertThat(launchedTours.single().intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_UPDATE)
    }

    @Test
    fun activeCallPolling_backsOffFrom2sTo10sTo30s() {
        assertThat(WhatsNewTourCoordinator.pollDelayMsForAttempt(0)).isEqualTo(2_000L)
        assertThat(WhatsNewTourCoordinator.pollDelayMsForAttempt(1)).isEqualTo(10_000L)
        assertThat(WhatsNewTourCoordinator.pollDelayMsForAttempt(2)).isEqualTo(30_000L)
        assertThat(WhatsNewTourCoordinator.pollDelayMsForAttempt(15)).isEqualTo(30_000L)

        var callChecks = 0
        inCall = true
        val coordinator = WhatsNewTourCoordinator(
            context = mContext,
            mainExecutor = executor,
            deviceProvisionedController = deviceProvisionedController,
            keyguardStateController = keyguardStateController,
            wakefulnessLifecycle = wakefulnessLifecycle,
            userTracker = userTracker,
            secureSettings = secureSettings,
            globalSettings = globalSettings,
            telecomManager = null,
            buildVersionProvider = { buildVersion },
            inCallProvider = {
                callChecks++
                inCall
            },
            isDeviceUpgradingProvider = { true },
            activityStarter = { intent, user ->
                launchedTours.add(LaunchedTour(intent, user))
            },
        ).also { activeCoordinator = it }

        coordinator.start()
        assertThat(callChecks).isEqualTo(1)

        // Attempt 0 fires at +2s (not +1.9s).
        advanceTime(1_900L)
        assertThat(callChecks).isEqualTo(1)
        advanceTime(100L)
        assertThat(callChecks).isEqualTo(2)

        // Attempt 1 backs off to +10s (does not wake at +2s).
        advanceTime(9_900L)
        assertThat(callChecks).isEqualTo(2)
        advanceTime(100L)
        assertThat(callChecks).isEqualTo(3)

        // Attempt 2+ backs off to +30s; hanging up before +30s launches after that poll + settle.
        advanceTime(29_900L)
        assertThat(callChecks).isEqualTo(3)
        inCall = false
        advanceTime(100L)
        assertThat(callChecks).isEqualTo(4)
        assertThat(launchedTours).isEmpty()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)
        assertThat(launchedTours).hasSize(1)
    }

    @Test
    fun bootCountIncrementAfterEarlyLaunch_doesNotRelaunchInSameProcessAndRestampsBootCount() {
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 4)
        val first = createCoordinator()
        first.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(launchedTours).hasSize(1)
        assertThat(
            secureSettings.getIntForUser(Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT, -1, 0)
        ).isEqualTo(4)

        // ActivityManagerService.finishBooting() bumps BOOT_COUNT from 4 -> 5 after SystemUI.start().
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 5)
        executor.runAllReady()

        // Subsequent lock -> unlock -> wake in the same SystemUI process must NOT relaunch.
        keyguardShowing = true
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        keyguardShowing = false
        keyguardCallbacks.toList().forEach { it.onKeyguardShowingChanged() }
        wakeObservers.toList().forEach { it.onFinishedWakingUp() }
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS + 1_000L)
        assertThat(launchedTours).hasSize(1)

        // BOOT_COUNT observer must have re-stamped EOS_WHATS_NEW_LAST_BOOT_COUNT = 5 so a later
        // SystemUI crash/restart within boot 5 also skips duplicate launching.
        assertThat(
            secureSettings.getIntForUser(Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT, -1, 0)
        ).isEqualTo(5)
        first.stop()

        val restartedInBoot5 = createCoordinator()
        restartedInBoot5.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS + 1_000L)
        assertThat(launchedTours).hasSize(1)
    }

    @Test
    fun dump_isStrictlyReadOnly_andUpgradeBootPreclassifiesSecondaryUsers() {
        // 1. dump() must report mode=update when seen_rev > 0 WITHOUT mutating SecureSettings.
        keyguardShowing = true
        val coordinator = createCoordinator()
        coordinator.start()
        executor.runAllReady()

        // Inject stale state directly without running evaluateLaunch(), then call dump().
        secureSettings.putIntForUser(Settings.Secure.EOS_WHATS_NEW_SEEN_REV, 1, 0)
        secureSettings.putStringForUser(
            Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE,
            WhatsNewTourContract.MODE_CLEAN_INSTALL,
            0,
        )
        val sw = StringWriter()
        coordinator.dump(PrintWriter(sw), emptyArray())
        assertThat(sw.toString()).contains("seenRev=1 mode=update")
        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEqualTo(WhatsNewTourContract.MODE_CLEAN_INSTALL)
        coordinator.stop()

        // 2. OTA upgrade boot pre-classifies all existing users (0 and secondary user 10) as
        // "update" and never misclassifies transient !isUserSetup during upgrade boot as clean_install.
        launchedTours.clear()
        secureSettings = FakeSettings()
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 30)
        deviceUpgrading = true
        keyguardShowing = true
        userSetupByUser[0] = false // transient uninitialized DeviceProvisionedController at boot
        userSetupByUser[10] = true
        userTracker.set(
            listOf(UserInfo(0, "Owner", 0), UserInfo(10, "Secondary", 0)),
            0,
        )

        val otaBoot = createCoordinator()
        otaBoot.start()
        executor.runAllReady()

        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 0)
        ).isEqualTo(WhatsNewTourContract.MODE_UPDATE)
        assertThat(
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, 10)
        ).isEqualTo(WhatsNewTourContract.MODE_UPDATE)
        otaBoot.stop()

        // Subsequent boot (deviceUpgrading = false): switching to secondary user 10 launches "update".
        globalSettings.putInt(Settings.Global.BOOT_COUNT, 31)
        deviceUpgrading = false
        keyguardShowing = false
        userSetupByUser[0] = true
        userTracker.set(
            listOf(UserInfo(0, "Owner", 0), UserInfo(10, "Secondary", 0)),
            1,
        )
        val laterBoot = createCoordinator()
        laterBoot.start()
        advanceTime(WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS)

        assertThat(launchedTours).hasSize(1)
        assertThat(launchedTours.single().user).isEqualTo(UserHandle.of(10))
        assertThat(launchedTours.single().intent.getStringExtra(WhatsNewTourContract.EXTRA_TOUR_MODE))
            .isEqualTo(WhatsNewTourContract.MODE_UPDATE)
    }
}
