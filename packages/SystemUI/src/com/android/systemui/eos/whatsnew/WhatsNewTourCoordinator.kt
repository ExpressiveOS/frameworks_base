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
    @Nullable private val telecomManager: TelecomManager?,
    private val buildVersionProvider: () -> String,
    private val inCallProvider: () -> Boolean,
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
        @Nullable telecomManager: TelecomManager?,
    ) : this(
        context = context,
        mainExecutor = mainExecutor,
        deviceProvisionedController = deviceProvisionedController,
        keyguardStateController = keyguardStateController,
        wakefulnessLifecycle = wakefulnessLifecycle,
        userTracker = userTracker,
        secureSettings = secureSettings,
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
        activityStarter = { intent, userHandle ->
            context.startActivityAsUser(intent, userHandle)
        },
    )

    companion object {
        private const val TAG = "WhatsNewTourCoordinator"
        private const val PROP_EOS_BUILD_VERSION = "ro.expressiveos.build.version"
        private const val IN_CALL_RETRY_POLL_MS = 2_000L
        private const val MAX_IN_CALL_POLL_ATTEMPTS = 900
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

    private val telephonyManager: TelephonyManager? by lazy {
        runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull()
    }

    private val callStateCallback =
        object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                if (isStarted && state == TelephonyManager.CALL_STATE_IDLE) {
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
    }

    override fun onDeviceProvisionedChanged() {
        if (!isStarted) return
        observeUser(userTracker.userId)
        evaluateLaunch()
    }

    override fun onUserSetupChanged() {
        if (!isStarted) return
        val userId = userTracker.userId
        if (userId in cleanInstallUsers && deviceProvisionedController.isUserSetup(userId)) {
            persistCleanInstallMode(userId)
        } else {
            observeUser(userId)
        }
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
        val mode = resolveInstallMode(userId)
        val launched = userId in launchedThisBootUsers
        pw.println(
            "WhatsNewTourCoordinator: latestRev=${WhatsNewTourContract.LATEST_CATALOG_REV} " +
                "userId=$userId seenRev=$seenRev mode=$mode launchedThisBoot=$launched"
        )
    }

    private fun observeUser(userId: Int) {
        val persistedClean = readPersistedInstallMode(userId) ==
            WhatsNewTourContract.MODE_CLEAN_INSTALL
        if (persistedClean) {
            cleanInstallUsers.add(userId)
        }
        val firstObservation = observedUsers.add(userId)
        val setupDone = deviceProvisionedController.isUserSetup(userId)
        if (!setupDone && (firstObservation || userId !in cleanInstallUsers)) {
            cleanInstallUsers.add(userId)
            persistCleanInstallMode(userId)
        } else if (!setupDone) {
            persistCleanInstallMode(userId)
        }
    }

    private fun persistCleanInstallMode(userId: Int) {
        runCatching {
            secureSettings.putStringForUser(
                Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE,
                WhatsNewTourContract.MODE_CLEAN_INSTALL,
                userId,
            )
        }
    }

    private fun readPersistedInstallMode(userId: Int): String? =
        runCatching {
            secureSettings.getStringForUser(Settings.Secure.EOS_WHATS_NEW_INSTALL_MODE, userId)
        }.getOrNull()

    private fun readSeenRev(userId: Int): Int =
        runCatching {
            secureSettings.getIntForUser(Settings.Secure.EOS_WHATS_NEW_SEEN_REV, 0, userId)
        }.getOrDefault(0)

    private fun resolveInstallMode(userId: Int): String {
        return if (
            userId in cleanInstallUsers ||
            readPersistedInstallMode(userId) == WhatsNewTourContract.MODE_CLEAN_INSTALL
        ) {
            WhatsNewTourContract.MODE_CLEAN_INSTALL
        } else {
            WhatsNewTourContract.MODE_UPDATE
        }
    }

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
            userId !in launchedThisBootUsers &&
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
            userId !in launchedThisBootUsers &&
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

        launchedThisBootUsers.add(userId)
        val mode = resolveInstallMode(userId)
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

        try {
            activityStarter(intent, UserHandle.of(userId))
        } catch (e: ActivityNotFoundException) {
            launchedThisBootUsers.remove(userId)
            Log.w(TAG, "WhatsNewTourActivity not found for user $userId", e)
        } catch (e: SecurityException) {
            launchedThisBootUsers.remove(userId)
            Log.w(TAG, "SecurityException starting WhatsNewTourActivity for user $userId", e)
        } catch (t: Throwable) {
            launchedThisBootUsers.remove(userId)
            Log.w(TAG, "Failed to launch WhatsNewTourActivity for user $userId", t)
        }
    }

    private fun scheduleCallDeferralWatch() {
        if (!telephonyCallbackRegistered) {
            telephonyCallbackRegistered = runCatching {
                val tm = telephonyManager
                if (tm != null) {
                    tm.registerTelephonyCallback(mainExecutor, callStateCallback)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        }
        if (cancelPendingCallPoll == null && inCallPollAttempts < MAX_IN_CALL_POLL_ATTEMPTS) {
            inCallPollAttempts++
            cancelPendingCallPoll = mainExecutor.executeDelayed(
                {
                    cancelPendingCallPoll = null
                    evaluateLaunch()
                },
                IN_CALL_RETRY_POLL_MS,
            )
        }
    }

    private fun cancelCallDeferralWatch() {
        cancelPendingCallPoll?.run()
        cancelPendingCallPoll = null
        inCallPollAttempts = 0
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
