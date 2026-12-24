/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.aod

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.testing.TestableLooper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.Dependency
import com.android.systemui.SysuiTestCase
import com.android.systemui.clocks.AODStyle
import com.android.systemui.clocks.ClockStyle
import com.android.systemui.eos.EosCompatShadowNativeSystemFonts
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R
import com.android.systemui.tuner.TunerService
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@SmallTest
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(
    shadows = [
        EosCompatShadowWindowManagerGlobal::class,
        EosCompatShadowNativeSystemFonts::class,
    ]
)
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class AODStyleTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var testLooper: TestableLooper
    private lateinit var tempImageFile: File
    private lateinit var fakeTunerService: FakeTunerService
    private lateinit var fakeStatusBarStateController: StatusBarStateController
    private val stateListeners = LinkedHashSet<StatusBarStateController.StateListener>()
    private var dozingState = false

    private class FakeTunerService(context: Context) : TunerService(context) {
        private val values = LinkedHashMap<String, String?>()
        private val tunables = LinkedHashMap<Tunable, Set<String>>()

        fun putInitial(key: String, value: String?) {
            values[key] = value
        }

        override fun clearAll() {
            values.clear()
        }

        override fun destroy() {
            tunables.clear()
        }

        override fun getValue(setting: String): String? = values[setting]

        override fun getValue(setting: String, def: Int): Int =
            parseInteger(values[setting], def)

        override fun getValue(setting: String, def: String?): String? =
            values[setting] ?: def

        override fun setValue(setting: String, value: String?) {
            values[setting] = value
            for ((tunable, keys) in tunables.entries.toList()) {
                if (setting in keys) {
                    tunable.onTuningChanged(setting, value)
                }
            }
        }

        override fun setValue(setting: String, value: Int) {
            setValue(setting, value.toString())
        }

        override fun addTunable(tunable: Tunable, vararg keys: String) {
            val keySet = LinkedHashSet<String>()
            keys.forEach(keySet::add)
            tunables[tunable] = keySet
            for (key in keySet) {
                tunable.onTuningChanged(key, values[key])
            }
        }

        override fun removeTunable(tunable: Tunable) {
            tunables.remove(tunable)
        }

        override fun setTunerEnabled(enabled: Boolean) {}

        override fun isTunerEnabled(): Boolean = true

        override fun showResetRequest(onDisabled: Runnable?) {}
    }

    @Before
    fun setUp() {
        testLooper = TestableLooper.get(this)
        mDependency.injectTestDependency(Dependency.BG_LOOPER, testLooper.looper)

        tempImageFile = File.createTempFile("aod_avatar_test_", ".png")
        writeTestPng(tempImageFile)

        fakeTunerService = FakeTunerService(mContext)

        fakeStatusBarStateController = mock<StatusBarStateController>()
        whenever(fakeStatusBarStateController.isDozing).thenAnswer { dozingState }
        doAnswer { invocation ->
            stateListeners.add(invocation.getArgument(0))
            Unit
        }.whenever(fakeStatusBarStateController).addCallback(any())
        doAnswer { invocation ->
            stateListeners.remove(invocation.getArgument(0))
            Unit
        }.whenever(fakeStatusBarStateController).removeCallback(any())

        mDependency.injectTestDependency(TunerService::class.java, fakeTunerService)
        mDependency.injectTestDependency(
            StatusBarStateController::class.java,
            fakeStatusBarStateController,
        )
    }

    @After
    fun tearDown() {
        runCatching { tempImageFile.delete() }
    }

    private fun writeTestPng(file: File) {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.MAGENTA)
        FileOutputStream(file).use { out ->
            assertThat(bmp.compress(Bitmap.CompressFormat.PNG, 100, out)).isTrue()
        }
        bmp.recycle()
    }

    private fun setDozing(dozing: Boolean) {
        dozingState = dozing
        for (listener in stateListeners.toList()) {
            listener.onDozingChanged(dozing)
        }
    }

    private fun drainBackgroundDecode() {
        for (i in 0 until 5) {
            Thread.sleep(20)
            testLooper.processAllMessages()
        }
    }

    @Test
    fun defaultClockStyleZero_withAodImageEnabledAndDozing_showsAodImageAndCollapsesWhenAwake() {
        fakeTunerService.putInitial(ClockStyle.CLOCK_STYLE_KEY, "0")
        fakeTunerService.putInitial("system:custom_aod_image_uri", tempImageFile.absolutePath)
        fakeTunerService.putInitial("system:custom_aod_image_enabled", "1")
        dozingState = false

        val activityController = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = activityController.get()
            val aodStyle = LayoutInflater.from(mContext)
                .inflate(R.layout.keyguard_aod_style, null, false) as AODStyle
            activity.setContentView(aodStyle)
            drainBackgroundDecode()

            val imageView = aodStyle.findViewById<ImageView>(R.id.custom_aod_image_view)

            // Regular awake lockscreen: outer AODStyle must collapse to GONE so its top margin
            // never displaces the default Pixel lockscreen clock.
            assertThat(aodStyle.visibility).isEqualTo(View.GONE)
            assertThat(imageView.visibility).isEqualTo(View.GONE)

            // Enter AOD (dozing = true) while still using the default Pixel clock (clock_style == 0).
            setDozing(true)
            drainBackgroundDecode()

            assertThat(aodStyle.visibility).isEqualTo(View.VISIBLE)
            assertThat(imageView.visibility).isEqualTo(View.VISIBLE)
            assertThat(imageView.drawable).isNotNull()

            // Waking back up collapses both views to GONE again.
            setDozing(false)
            testLooper.processAllMessages()
            assertThat(aodStyle.visibility).isEqualTo(View.GONE)
            assertThat(imageView.visibility).isEqualTo(View.GONE)
        } finally {
            activityController.destroy()
            testLooper.processAllMessages()
        }
    }

    @Test
    fun customAodImageDisabled_keepsOuterContainerAndImageGoneEvenWhileDozing() {
        fakeTunerService.putInitial(ClockStyle.CLOCK_STYLE_KEY, "0")
        fakeTunerService.putInitial("system:custom_aod_image_uri", tempImageFile.absolutePath)
        fakeTunerService.putInitial("system:custom_aod_image_enabled", "0")
        dozingState = true

        val activityController = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = activityController.get()
            val aodStyle = LayoutInflater.from(mContext)
                .inflate(R.layout.keyguard_aod_style, null, false) as AODStyle
            activity.setContentView(aodStyle)
            drainBackgroundDecode()

            val imageView = aodStyle.findViewById<ImageView>(R.id.custom_aod_image_view)
            assertThat(aodStyle.visibility).isEqualTo(View.GONE)
            assertThat(imageView.visibility).isEqualTo(View.GONE)
        } finally {
            activityController.destroy()
            testLooper.processAllMessages()
        }
    }

    @Test
    fun actionUserUnlocked_reloadsPreviouslyUnreadableAodAvatar() {
        val delayedFile = File(tempImageFile.parentFile, "aod_delayed_${System.nanoTime()}.png")
        try {
            fakeTunerService.putInitial(ClockStyle.CLOCK_STYLE_KEY, "0")
            fakeTunerService.putInitial("system:custom_aod_image_uri", delayedFile.absolutePath)
            fakeTunerService.putInitial("system:custom_aod_image_enabled", "1")
            dozingState = true

            val activityController = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = activityController.get()
                val aodStyle = LayoutInflater.from(mContext)
                    .inflate(R.layout.keyguard_aod_style, null, false) as AODStyle
                activity.setContentView(aodStyle)
                drainBackgroundDecode()

                val imageView = aodStyle.findViewById<ImageView>(R.id.custom_aod_image_view)
                assertThat(aodStyle.visibility).isEqualTo(View.GONE)
                assertThat(imageView.visibility).isEqualTo(View.GONE)

                // Simulate CE storage becoming readable on ACTION_USER_UNLOCKED.
                writeTestPng(delayedFile)
                activity.sendBroadcast(
                    Intent(Intent.ACTION_USER_UNLOCKED).setPackage(activity.packageName)
                )
                drainBackgroundDecode()

                assertThat(aodStyle.visibility).isEqualTo(View.VISIBLE)
                assertThat(imageView.visibility).isEqualTo(View.VISIBLE)
                assertThat(imageView.drawable).isNotNull()
            } finally {
                activityController.destroy()
                testLooper.processAllMessages()
            }
        } finally {
            runCatching { delayedFile.delete() }
        }
    }

    @Test
    fun failedDecode_doesNotRetryOnEveryDozeChange_untilUserUnlockedOrUriChanged() {
        val brokenFile = File(tempImageFile.parentFile, "aod_broken_${System.nanoTime()}.png")
        try {
            FileOutputStream(brokenFile).use { it.write(byteArrayOf(0x01, 0x02, 0x03)) }
            fakeTunerService.putInitial(ClockStyle.CLOCK_STYLE_KEY, "0")
            fakeTunerService.putInitial("system:custom_aod_image_uri", brokenFile.absolutePath)
            fakeTunerService.putInitial("system:custom_aod_image_enabled", "1")
            dozingState = true

            val activityController = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = activityController.get()
                val aodStyle = LayoutInflater.from(mContext)
                    .inflate(R.layout.keyguard_aod_style, null, false) as AODStyle
                activity.setContentView(aodStyle)
                drainBackgroundDecode()

                val imageView = aodStyle.findViewById<ImageView>(R.id.custom_aod_image_view)
                assertThat(aodStyle.visibility).isEqualTo(View.GONE)
                assertThat(imageView.visibility).isEqualTo(View.GONE)

                // Replace the file contents in-place without firing a URI change or unlock event:
                // toggling doze off -> on must NOT repeatedly retry decoding failedPath.
                writeTestPng(brokenFile)
                setDozing(false)
                testLooper.processAllMessages()
                setDozing(true)
                drainBackgroundDecode()

                assertThat(aodStyle.visibility).isEqualTo(View.GONE)
                assertThat(imageView.visibility).isEqualTo(View.GONE)

                // Updating the URI tuning value clears failedPath and loads the avatar.
                fakeTunerService.setValue("system:custom_aod_image_uri", tempImageFile.absolutePath)
                drainBackgroundDecode()

                assertThat(aodStyle.visibility).isEqualTo(View.VISIBLE)
                assertThat(imageView.visibility).isEqualTo(View.VISIBLE)
                assertThat(imageView.drawable).isNotNull()
            } finally {
                activityController.destroy()
                testLooper.processAllMessages()
            }
        } finally {
            runCatching { brokenFile.delete() }
        }
    }
}
