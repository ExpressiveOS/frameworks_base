/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.util.DisplayMetrics
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLegacyBitmap
import org.robolectric.shadows.ShadowWindowManagerGlobal
import org.robolectric.util.ReflectionHelpers

/**
 * Shared Robolectric compatibility shadows for Compose WindowManagerGlobal and 6-arg Bitmap
 * ColorSpace allocation on SDK 37 host tests.
 */
@Implements(Bitmap::class)
class EosCompatShadowBitmap : ShadowLegacyBitmap() {
    companion object {
        @JvmStatic
        @Implementation(minSdk = Build.VERSION_CODES.O)
        fun createBitmap(
            display: DisplayMetrics?,
            width: Int,
            height: Int,
            config: Bitmap.Config,
            hasAlpha: Boolean,
            colorSpace: ColorSpace,
        ): Bitmap = Bitmap.createBitmap(display, width, height, config, hasAlpha)
    }
}

@Implements(
    className = "android.view.WindowManagerGlobal",
    isInAndroidSdk = false,
)
class EosCompatShadowWindowManagerGlobal : ShadowWindowManagerGlobal() {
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

fun eosComposeActivityThemeRule(): TestRule =
    TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val cn = ComponentName(app, ComponentActivity::class.java)
                val info = app.packageManager.getActivityInfo(cn, 0).apply {
                    theme = android.R.style.Theme_DeviceDefault_NoActionBar
                }
                shadowOf(app.packageManager).addOrUpdateActivity(info)
                base.evaluate()
            }
        }
    }
