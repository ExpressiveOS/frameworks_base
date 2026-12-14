/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.whatsnew

import android.annotation.Nullable
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Build
import android.os.SystemProperties
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.keyguard.WakefulnessLifecycle
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.policy.DeviceProvisionedController
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.util.concurrency.DelayableExecutor
import com.android.systemui.util.settings.GlobalSettings
import com.android.systemui.util.settings.SecureSettings
import java.io.PrintWriter
import javax.inject.Inject

/**
 * Launches the ExpressiveOS What's New onboarding tour after first unlock following a clean flash
 * or an OTA update bumping [WhatsNewTourContract.LATEST_CATALOG_REV].
 */
@SysUISingleton
class WhatsNewTourCoordinator @VisibleForTesting constructor(
    @Application private val context: Context,
    @Main private val mainExecutor: DelayableExecutor,
    private val deviceProvisionedController: DeviceProvisionedController,
    private val keyguardStateController: KeyguardStateController,
    private val wakefulnessLifecycle: WakefulnessLifecycle,
    private val userTracker: UserTracker,
    private val secureSettings: SecureSettings,
    private val globalSettings: GlobalSettings,
    @Nullable private val telecomManager: TelecomManager?,
    private val buildVersionProvider: () -> String,
    private val inCallProvider: () -> Boolean,
    private val isDeviceUpgradingProvider: () -> Boolean = {
        try {
            context.packageManager.isDeviceUpgrading
        } catch (_: Throwable) {
            false
        }
    },
    private val existingUserIdsProvider: () -> Collection<Int> = {
        val ids = LinkedHashSet<Int>()
        try {
            userTracker.userProfiles.forEach { ids.add(it.id) }
        } catch (_: Throwable) {}
        try {
            context.getSystemService(UserManager::class.java)
                ?.aliveUsers
                ?.forEach { ids.add(it.id) }
        } catch (_: Throwable) {}
        ids
    },
    private val activityStarter: (Intent, UserHandle) -> Unit,
) : CoreStartable,
    DeviceProvisionedController.DeviceProvisionedListener,
    KeyguardStateController.Callback,
    WakefulnessLifecycle.Observer {

    @Inject
    constructor(
        @Application context: Context,
        @Main mainExecutor: DelayableExecutor,
        deviceProvisionedController: DeviceProvisionedController,
        keyguardStateController: KeyguardStateController,
        wakefulnessLifecycle: WakefulnessLifecycle,
        userTracker: UserTracker,
        secureSettings: SecureSettings,
        globalSettings: GlobalSettings,
        @Nullable telecomManager: TelecomManager?,
    ) : this(
        context = context,
        mainExecutor = mainExecutor,
        deviceProvisionedController = deviceProvisionedController,
        keyguardStateController = keyguardStateController,
        wakefulnessLifecycle = wakefulnessLifecycle,
        userTracker = userTracker,
        secureSettings = secureSettings,
        globalSettings = globalSettings,
        telecomManager = telecomManager,
        buildVersionProvider = {
            SystemProperties.get(PROP_EOS_BUILD_VERSION, Build.DISPLAY)
        },
        inCallProvider = {
            try {
                telecomManager?.isInCall == true
            } catch (_: Throwable) {
                false
            }
        },
        isDeviceUpgradingProvider = {
            try {
                context.packageManager.isDeviceUpgrading
            } catch (_: Throwable) {
                false
            }
        },
        activityStarter = { intent, userHandle ->
            context.startActivityAsUser(intent, userHandle)
        },
    )

    companion object {
        private const val TAG = "WhatsNewTourCoordinator"
        private const val PROP_EOS_BUILD_VERSION = "ro.expressiveos.build.version"
        private const val IN_CALL_POLL_STEP_0_MS = 2_000L
        private const val IN_CALL_POLL_STEP_1_MS = 10_000L
        private const val IN_CALL_POLL_STEP_STEADY_MS = 30_000L
        private const val MAX_IN_CALL_POLL_ATTEMPTS = 900

        @VisibleForTesting
        internal fun pollDelayMsForAttempt(attemptIndexZeroBased: Int): Long =
            when (attemptIndexZeroBased) {
                0 -> IN_CALL_POLL_STEP_0_MS
                1 -> IN_CALL_POLL_STEP_1_MS
                else -> IN_CALL_POLL_STEP_STEADY_MS
            }
    }

    private val observedUsers: MutableSet<Int> = LinkedHashSet()
    private val cleanInstallUsers: MutableSet<Int> = LinkedHashSet()
    private val launchedThisBootUsers: MutableSet<Int> = LinkedHashSet()

    private var isStarted: Boolean = false
    private var cancelPendingLaunch: Runnable? = null
    private var pendingLaunchUserId: Int = UserHandle.USER_NULL
    private var cancelPendingCallPoll: Runnable? = null
    private var inCallPollAttempts: Int = 0
    private var telephonyCallbackRegistered: Boolean = false
    private var sawActiveTelephonyCallState: Boolean = false

    private val telephonyManager: TelephonyManager? by lazy {
        runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull()
    }

    private val callStateCallback =
        object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                if (!isStarted) return
                if (state != TelephonyManager.CALL_STATE_IDLE) {
                    sawActiveTelephonyCallState = true
                } else if (sawActiveTelephonyCallState) {
                    sawActiveTelephonyCallState = false
                    evaluateLaunch()
                }
            }
        }

    private val seenRevObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            mainExecutor.execute {
                if (isStarted) {
                    evaluateLaunch()
                }
            }
        }
    }

    private val bootCountObserver = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            mainExecutor.execute {
                restampLaunchedUsersForCurrentBoot()
            }
        }
    }

    private val userTrackerCallback = object : UserTracker.Callback {
        override fun onUserChanged(newUser: Int, userContext: Context) {
            if (!isStarted) return
            cancelPendingLaunchRunnable()
            cancelCallDeferralWatch()
            observeUser(newUser)
            evaluateLaunch()
        }
    }

    override fun start() {
        if (isStarted) return
        isStarted = true

        preclassifyExistingUsersOnUpgradeBoot()
        observeUser(userTracker.userId)
        deviceProvisionedController.addCallback(this)
        keyguardStateController.addCallback(this)
        wakefulnessLifecycle.addObserver(this)
        userTracker.addCallback(userTrackerCallback, mainExecutor)
        secureSettings.registerContentObserverForUserAsync(
            Settings.Secure.EOS_WHATS_NEW_SEEN_REV,
            seenRevObserver,
            UserHandle.USER_ALL,
        )
        globalSettings.registerContentObserverAsync(
            Settings.Global.BOOT_COUNT,
            bootCountObserver,
        )

        evaluateLaunch()
    }

    @VisibleForTesting
    fun stop() {
        if (!isStarted) return
        isStarted = false
        cancelPendingLaunchRunnable()
        cancelCallDeferralWatch()
        deviceProvisionedController.removeCallback(this)
        keyguardStateController.removeCallback(this)
        wakefulnessLifecycle.removeObserver(this)
        userTracker.removeCallback(userTrackerCallback)
        secureSettings.unregisterContentObserverAsync(seenRevObserver)
        globalSettings.unregisterContentObserverAsync(bootCountObserver)
    }

    override fun onDeviceProvisionedChanged() {
        if (!isStarted) return
        observeUser(userTracker.userId)
        evaluateLaunch()
    }

    override fun onUserSetupChanged() {
        if (!isStarted) return
        observeUser(userTracker.userId)
        evaluateLaunch()
    }

    override fun onUserSwitched() {
        if (!isStarted) return
        val userId = userTracker.userId
        observeUser(userId)
        evaluateLaunch()
    }

    override fun onKeyguardShowingChanged() {
        if (isStarted) evaluateLaunch()
    }

    override fun onUnlockedChanged() {
        if (isStarted) evaluateLaunch()
    }

    override fun onKeyguardFadingAwayChanged() {
        if (isStarted) evaluateLaunch()
    }

    override fun onStartedWakingUp() {
        if (isStarted) evaluateLaunch()
    }

    override fun onFinishedWakingUp() {
        if (isStarted) evaluateLaunch()
    }

    override fun onStartedGoingToSleep() {
        if (isStarted) evaluateLaunch()
    }

    override fun onFinishedGoingToSleep() {
        if (isStarted) evaluateLaunch()
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        val userId = userTracker.userId
        val seenRev = readSeenRev(userId)
        val mode = peekInstallModeForDump(userId, seenRev)
        val launched = hasLaunchedThisBoot(userId)
        pw.println(
            "WhatsNewTourCoordinator: latestRev=${WhatsNewTourContract.LATEST_CATALOG_REV} " +
                "userId=$userId seenRev=$seenRev mode=$mode launchedThisBoot=$launched"
        )
    }

    private fun preclassifyExistingUsersOnUpgradeBoot() {
        if (!isDeviceUpgradingSafe()) return
        val candidateIds = LinkedHashSet<Int>()
        candidateIds.add(userTracker.userId)
        runCatching { userTracker.userProfiles.forEach { candidateIds.add(it.id) } }
        runCatching { existingUserIdsProvider().forEach { candidateIds.add(it) } }
        for (uid in candidateIds) {
            if (uid < 0) continue
            val seenRev = readSeenRev(uid)
            if (seenRev < WhatsNewTourContract.LATEST_CATALOG_REV) {
                val persisted = readPersistedInstallMode(uid)
                if (persisted.isNullOrEmpty()) {
                    writePersistedInstallModeIfChanged(
                        uid,
                        persisted,
                        WhatsNewTourContract.MODE_UPDATE,
                    )
                }
            }
        }
    }

    private fun restampLaunchedUsersForCurrentBoot() {
        if (!isStarted || launchedThisBootUsers.isEmpty()) return
        val currentBootCount = readCurrentBootCount()
        if (currentBootCount <= 0) return
        for (uid in launchedThisBootUsers) {
            val lastBoot = runCatching {
                secureSettings.getIntForUser(
                    Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT,
                    -1,
                    uid,
                )
            }.getOrDefault(-1)
            if (lastBoot != currentBootCount) {
                runCatching {
                    secureSettings.putIntForUser(
                        Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT,
                        currentBootCount,
                        uid,
                    )
                }
            }
        }
    }

    private fun observeUser(userId: Int) {
        val seenRev = readSeenRev(userId)
        val persisted = readPersistedInstallMode(userId)
        if (seenRev >= WhatsNewTourContract.LATEST_CATALOG_REV) {
            cleanInstallUsers.remove(userId)
            if (!persisted.isNullOrEmpty()) {
                writePersistedInstallModeIfChanged(userId, persisted, "")
            }
            observedUsers.add(userId)
            return
        }
        if (seenRev > 0) {
            cleanInstallUsers.remove(userId)
            if (persisted == WhatsNewTourContract.MODE_CLEAN_INSTALL) {
                writePersistedInstallModeIfChanged(userId, persisted, "")
            }
            observedUsers.add(userId)
            return
        }

        val firstObservation = observedUsers.add(userId)
        val setupDone = deviceProvisionedController.isUserSetup(userId)
        val upgrading = isDeviceUpgradingSafe()
        if (!setupDone && !upgrading) {
            cleanInstallUsers.add(userId)
            writePersistedInstallModeIfChanged(
                userId,
                persisted,
                WhatsNewTourContract.MODE_CLEAN_INSTALL,
            )
            return
        }
        if (persisted == WhatsNewTourContract.MODE_CLEAN_INSTALL) {
            cleanInstallUsers.add(userId)
            return
        }
        if (userId in cleanInstallUsers) {
            writePersistedInstallModeIfChanged(
                userId,
                persisted,
                WhatsNewTourContract.MODE_CLEAN_INSTALL,
            )
            return
        }
        if (persisted.isNullOrEmpty() && (firstObservation || upgrading)) {
            if (upgrading) {
                writePersistedInstallModeIfChanged(
                    userId,
                    persisted,
                    WhatsNewTourContract.MODE_UPDATE,
                )
            } else if (setupDone && readSeenBuild(userId).isNullOrEmpty()) {
                cleanInstallUsers.add(userId)
                writePersistedInstallModeIfChanged(
                    userId,
                    persisted,
                    WhatsNewTourContract.MODE_CLEAN_INSTALL,
                )
            }
        }
    }

    private fun writePersistedInstallModeIfChanged(
        userId: Int,
        currentPersisted: String?,
        nextValue: String,
    ) {
        if (currentPersisted == nextValue) return
        runCatching {
            secureSettings.putStringForUser(
                Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE,
                nextValue,
                userId,
            )
        }
    }

    private fun readPersistedInstallMode(userId: Int): String? =
        runCatching {
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, userId)
        }.getOrNull()

    private fun readSeenBuild(userId: Int): String? =
        runCatching {
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_SEEN_BUILD, userId)
        }.getOrNull()

    private fun readSeenRev(userId: Int): Int =
        runCatching {
            secureSettings.getIntForUser(Settings.Secure.EOS_WHATS_NEW_SEEN_REV, 0, userId)
        }.getOrDefault(0)

    private fun readCurrentBootCount(): Int =
        runCatching {
            globalSettings.getInt(Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)

    private fun hasLaunchedThisBoot(userId: Int): Boolean {
        if (userId in launchedThisBootUsers) return true
        val currentBootCount = readCurrentBootCount()
        if (currentBootCount > 0) {
            val lastBoot = runCatching {
                secureSettings.getIntForUser(
                    Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT,
                    -1,
                    userId,
                )
            }.getOrDefault(-1)
            return lastBoot == currentBootCount
        }
        return false
    }

    @VisibleForTesting
    internal fun peekInstallModeForDump(userId: Int, seenRev: Int = readSeenRev(userId)): String {
        if (seenRev > 0) {
            return WhatsNewTourContract.MODE_UPDATE
        }
        val persisted = readPersistedInstallMode(userId)
        return if (
            userId in cleanInstallUsers ||
            persisted == WhatsNewTourContract.MODE_CLEAN_INSTALL
        ) {
            WhatsNewTourContract.MODE_CLEAN_INSTALL
        } else {
            WhatsNewTourContract.MODE_UPDATE
        }
    }

    @VisibleForTesting
    internal fun resolveInstallMode(userId: Int, seenRev: Int = readSeenRev(userId)): String {
        val persisted = readPersistedInstallMode(userId)
        if (seenRev > 0) {
            cleanInstallUsers.remove(userId)
            if (persisted == WhatsNewTourContract.MODE_CLEAN_INSTALL) {
                writePersistedInstallModeIfChanged(userId, persisted, "")
            }
            return WhatsNewTourContract.MODE_UPDATE
        }
        return if (
            userId in cleanInstallUsers ||
            persisted == WhatsNewTourContract.MODE_CLEAN_INSTALL
        ) {
            WhatsNewTourContract.MODE_CLEAN_INSTALL
        } else {
            WhatsNewTourContract.MODE_UPDATE
        }
    }

    private fun isDeviceUpgradingSafe(): Boolean =
        runCatching { isDeviceUpgradingProvider() }.getOrDefault(false)

    private fun isDeviceAwake(): Boolean {
        val w = wakefulnessLifecycle.wakefulness
        return w == WakefulnessLifecycle.WAKEFULNESS_AWAKE ||
            w == WakefulnessLifecycle.WAKEFULNESS_WAKING
    }

    private fun isInCallSafe(): Boolean =
        runCatching { inCallProvider() }.getOrDefault(false)

    private fun evaluateLaunch() {
        if (!isStarted) {
            cancelPendingLaunchRunnable()
            cancelCallDeferralWatch()
            return
        }
        val userId = userTracker.userId
        observeUser(userId)

        val nonCallGatesReady =
            !hasLaunchedThisBoot(userId) &&
                deviceProvisionedController.isDeviceProvisioned &&
                deviceProvisionedController.isUserSetup(userId) &&
                !keyguardStateController.isShowing &&
                !keyguardStateController.isOccluded &&
                isDeviceAwake() &&
                readSeenRev(userId) < WhatsNewTourContract.LATEST_CATALOG_REV

        if (!nonCallGatesReady) {
            cancelPendingLaunchRunnable()
            cancelCallDeferralWatch()
            return
        }

        if (isInCallSafe()) {
            cancelPendingLaunchRunnable()
            scheduleCallDeferralWatch()
            return
        }

        cancelCallDeferralWatch()
        if (cancelPendingLaunch != null && pendingLaunchUserId == userId) {
            return
        }
        cancelPendingLaunchRunnable()
        pendingLaunchUserId = userId
        cancelPendingLaunch = mainExecutor.executeDelayed(
            {
                cancelPendingLaunch = null
                pendingLaunchUserId = UserHandle.USER_NULL
                onSettleTimerFired(userId)
            },
            WhatsNewTourContract.LAUNCH_SETTLE_DELAY_MS,
        )
    }

    private fun onSettleTimerFired(scheduledUserId: Int) {
        if (!isStarted) return
        val userId = userTracker.userId
        if (userId != scheduledUserId) {
            evaluateLaunch()
            return
        }
        val seenRev = readSeenRev(userId)
        val readyExceptCall =
            !hasLaunchedThisBoot(userId) &&
                deviceProvisionedController.isDeviceProvisioned &&
                deviceProvisionedController.isUserSetup(userId) &&
                !keyguardStateController.isShowing &&
                !keyguardStateController.isOccluded &&
                isDeviceAwake() &&
                seenRev < WhatsNewTourContract.LATEST_CATALOG_REV
        if (!readyExceptCall) {
            cancelCallDeferralWatch()
            return
        }
        if (isInCallSafe()) {
            scheduleCallDeferralWatch()
            return
        }

        val mode = resolveInstallMode(userId, seenRev)
        val buildVersion = runCatching { buildVersionProvider() }
            .getOrDefault("")
            .ifBlank { Build.DISPLAY.orEmpty() }
        val intent = Intent()
            .setClassName(
                WhatsNewTourContract.SETTINGS_PACKAGE,
                WhatsNewTourContract.TOUR_ACTIVITY_CLASS,
            )
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            .putExtra(WhatsNewTourContract.EXTRA_TOUR_MODE, mode)
            .putExtra(WhatsNewTourContract.EXTRA_FROM_REV, seenRev)
            .putExtra(WhatsNewTourContract.EXTRA_BUILD_VERSION, buildVersion)

        val currentBootCount = readCurrentBootCount()
        try {
            activityStarter(intent, UserHandle.of(userId))
            launchedThisBootUsers.add(userId)
            if (currentBootCount > 0) {
                runCatching {
                    secureSettings.putIntForUser(
                        Settings.Secure.EOS_WHATS_NEW_LAST_BOOT_COUNT,
                        currentBootCount,
                        userId,
                    )
                }
            }
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "WhatsNewTourActivity not found for user $userId", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException starting WhatsNewTourActivity for user $userId", e)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to launch WhatsNewTourActivity for user $userId", t)
        }
    }

    private fun scheduleCallDeferralWatch() {
        if (!telephonyCallbackRegistered) {
            val tm = telephonyManager
            if (tm != null) {
                telephonyCallbackRegistered = true
                sawActiveTelephonyCallState = false
                try {
                    tm.registerTelephonyCallback(mainExecutor, callStateCallback)
                } catch (_: Throwable) {
                    telephonyCallbackRegistered = false
                }
            }
        }
        if (cancelPendingCallPoll == null && inCallPollAttempts < MAX_IN_CALL_POLL_ATTEMPTS) {
            val delayMs = pollDelayMsForAttempt(inCallPollAttempts)
            inCallPollAttempts++
            cancelPendingCallPoll = mainExecutor.executeDelayed(
                {
                    cancelPendingCallPoll = null
                    evaluateLaunch()
                },
                delayMs,
            )
        }
    }

    private fun cancelCallDeferralWatch() {
        cancelPendingCallPoll?.run()
        cancelPendingCallPoll = null
        inCallPollAttempts = 0
        sawActiveTelephonyCallState = false
        if (telephonyCallbackRegistered) {
            runCatching { telephonyManager?.unregisterTelephonyCallback(callStateCallback) }
            telephonyCallbackRegistered = false
        }
    }

    private fun cancelPendingLaunchRunnable() {
        cancelPendingLaunch?.run()
        cancelPendingLaunch = null
        pendingLaunchUserId = UserHandle.USER_NULL
    }
}
