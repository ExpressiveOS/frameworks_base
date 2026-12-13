/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.internal.util.ScreenshotHelper
import com.android.systemui.LauncherProxyService
import com.android.systemui.SysuiTestCase
import com.android.systemui.assist.AssistManager
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.shared.recents.ILauncherProxy
import com.android.systemui.statusbar.CommandQueue
import com.android.systemui.statusbar.policy.FlashlightController
import com.google.common.truth.Truth.assertThat
import dagger.Lazy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@SmallTest
@RunWith(AndroidJUnit4::class)
class PieActionExecutorTest : SysuiTestCase() {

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

    private lateinit var mainHandler: Handler
    private lateinit var commandQueue: CommandQueue
    private lateinit var flashlightController: FlashlightController
    private lateinit var activityStarter: ActivityStarter
    private lateinit var assistManager: AssistManager
    private lateinit var launcherProxyService: LauncherProxyService
    private lateinit var screenshotHelper: ScreenshotHelper
    private val injectedKeyCodes = mutableListOf<Int>()
    private var pendingFrameTask: Runnable? = null
    private lateinit var executor: PieActionExecutor

    @Before
    fun setUp() {
        mainHandler = Handler(Looper.getMainLooper())
        commandQueue = mock()
        flashlightController = mock()
        activityStarter = mock()
        assistManager = mock()
        launcherProxyService = mock()
        screenshotHelper = mock()
        injectedKeyCodes.clear()
        pendingFrameTask = null

        executor = PieActionExecutor(
            context = mContext,
            mainHandler = mainHandler,
            commandQueue = commandQueue,
            flashlightController = flashlightController,
            activityStarter = activityStarter,
            assistManager = Lazy { assistManager },
            launcherProxyService = launcherProxyService,
        )
        executor.keyInjector = { keyCode -> injectedKeyCodes.add(keyCode) }
        executor.framePost = { task -> pendingFrameTask = task }
        executor.screenshotHelperOverrideForTest = screenshotHelper
    }

    @Test
    fun notificationsAndQs_useCommandQueueDirectly() {
        executor.execute(PieActionId.NOTIFICATIONS)
        verify(commandQueue).animateExpandNotificationsPanel()

        executor.execute(PieActionId.QS)
        verify(commandQueue).animateExpandSettingsPanel(isNull())
    }

    @Test
    fun recents_usesCommandQueueWhenProxyPresent_andFallsBackToAppSwitchWhenNull() {
        whenever(launcherProxyService.proxy).thenReturn(null)
        executor.execute(PieActionId.RECENTS)
        verify(commandQueue, never()).toggleRecentApps()
        assertThat(injectedKeyCodes).containsExactly(KeyEvent.KEYCODE_APP_SWITCH)

        injectedKeyCodes.clear()
        val proxy: ILauncherProxy = mock()
        whenever(launcherProxyService.proxy).thenReturn(proxy)
        executor.execute(PieActionId.RECENTS)
        verify(commandQueue).toggleRecentApps()
        assertThat(injectedKeyCodes).isEmpty()
    }

    @Test
    fun screenshot_postsAfterNextFrameBeforeCapturing() {
        executor.execute(PieActionId.SCREENSHOT)
        verify(screenshotHelper, never()).takeScreenshot(any(), any(), any(), any())
        assertThat(pendingFrameTask).isNotNull()

        pendingFrameTask?.run()
        verify(screenshotHelper).takeScreenshot(
            eq(WindowManager.TAKE_SCREENSHOT_FULLSCREEN),
            eq(WindowManager.ScreenshotSource.SCREENSHOT_OTHER),
            eq(mainHandler),
            isNull(),
        )
    }
}
