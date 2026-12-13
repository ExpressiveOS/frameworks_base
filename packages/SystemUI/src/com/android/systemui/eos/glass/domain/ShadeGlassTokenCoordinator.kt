/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.glass.domain

import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository
import com.android.systemui.eos.glass.model.GlassSurface
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.qs.panels.data.repository.EosQsThemeRepository
import com.android.systemui.power.domain.interactor.PowerInteractor
import com.android.systemui.shade.domain.interactor.ShadeInteractor
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.notification.domain.interactor.ActiveNotificationsInteractor
import com.android.systemui.statusbar.notification.domain.interactor.HeadsUpNotificationInteractor
import java.io.PrintWriter
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Owns the single shared [GlassLightTiltTracker] visibility token for Shade, QS, Lockscreen, and
 * Heads-Up Notification Glass surfaces so collapsed notification rows keep zero sensors active.
 */
@SysUISingleton
class ShadeGlassTokenCoordinator @Inject constructor(
    @Application private val applicationScope: CoroutineScope,
    private val glassRepository: ExpressiveGlassRepository,
    private val qsThemeRepository: EosQsThemeRepository,
    private val tiltTracker: GlassLightTiltTracker,
    private val shadeInteractor: ShadeInteractor,
    private val keyguardInteractor: KeyguardInteractor,
    private val powerInteractor: PowerInteractor,
    private val activeNotificationsInteractor: ActiveNotificationsInteractor,
    private val headsUpInteractor: HeadsUpNotificationInteractor,
    private val lockscreenUserManager: NotificationLockscreenUserManager,
) : CoreStartable {

    private val shadeToken = Any()
    private val lockscreenNotifsAllowed = MutableStateFlow(true)
    private var collectorJob: Job? = null
    private var tokenHeld = false
    private val lockscreenNotifListener =
        NotificationLockscreenUserManager.NotificationStateChangedListener {
        lockscreenNotifsAllowed.value =
            runCatching { lockscreenUserManager.shouldShowLockscreenNotifications() }
                .getOrDefault(true)
    }

    override fun start() {
        if (collectorJob != null) return
        lockscreenNotifsAllowed.value =
            runCatching { lockscreenUserManager.shouldShowLockscreenNotifications() }
                .getOrDefault(true)
        lockscreenUserManager.addNotificationStateChangedListener(lockscreenNotifListener)
        val envFlow = combine(
            glassRepository.spec,
            powerInteractor.isAwake,
            shadeInteractor.isAnyExpanded,
            qsThemeRepository.qsRequestsGlass,
        ) { spec, awake, expanded, qsGlass ->
            QuadEnv(spec, awake, expanded, qsGlass)
        }
        val notifFlow = combine(
            keyguardInteractor.isKeyguardVisible,
            activeNotificationsInteractor.areAnyNotificationsPresent,
            headsUpInteractor.hasPinnedRows,
        ) { keyguardVisible, hasNotifs, hasPinned ->
            Triple(keyguardVisible, hasNotifs, hasPinned)
        }
        collectorJob = applicationScope.launch {
            combine(
                envFlow,
                notifFlow,
                lockscreenNotifsAllowed,
            ) { env, notif, allowLockscreen ->
                val (keyguardVisible, hasNotifs, hasPinned) = notif
                val spec = env.spec
                val runtimeGlassAllowed =
                    spec.windowBlurAllowed &&
                        !spec.batterySaverActive &&
                        !spec.pureBlackDarkActive &&
                        !spec.highContrastActive
                val notifGlass = spec.isSurfaceActive(GlassSurface.SHADE_NOTIFICATIONS)
                // Respect global QS_TILES surface opt-out unless QS Studio explicitly
                // selected LIQUID_GLASS / QsFillStyle.GLASS (still gated at runtime).
                val tileGlass = spec.isSurfaceActive(GlassSurface.QS_TILES) ||
                    (env.qsRequestsGlass && runtimeGlassAllowed)
                val lockscreenVisible = keyguardVisible && allowLockscreen && hasNotifs
                val visible = env.isExpanded || (notifGlass && (lockscreenVisible || hasPinned))
                env.awake && spec.tiltEnabled && (notifGlass || tileGlass) && visible
            }.distinctUntilChanged().collect { shouldHold ->
                if (shouldHold && !tokenHeld) {
                    tokenHeld = true
                    tiltTracker.onSurfaceShown(shadeToken)
                } else if (!shouldHold && tokenHeld) {
                    tokenHeld = false
                    tiltTracker.onSurfaceHidden(shadeToken)
                }
            }
        }
    }

    fun stop() {
        collectorJob?.cancel()
        collectorJob = null
        runCatching {
            lockscreenUserManager.removeNotificationStateChangedListener(lockscreenNotifListener)
        }
        if (tokenHeld) {
            tokenHeld = false
            tiltTracker.onSurfaceHidden(shadeToken)
        }
    }

    override fun dump(pw: PrintWriter, args: Array<out String>) {
        pw.println("ShadeGlassTokenCoordinator: tokenHeld=$tokenHeld")
    }

    private data class QuadEnv(
        val spec: com.android.systemui.eos.glass.model.ExpressiveGlassSpec,
        val awake: Boolean,
        val isExpanded: Boolean,
        val qsRequestsGlass: Boolean,
    )
}
