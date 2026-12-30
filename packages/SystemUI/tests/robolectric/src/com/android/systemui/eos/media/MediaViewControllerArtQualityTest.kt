/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.testing.TestableLooper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosCompatShadowNativeSystemFonts
import com.android.systemui.eos.EosCompatShadowWindowManagerGlobal
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.media.MediaViewController
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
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
class MediaViewControllerArtQualityTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var controller: MediaViewController

    @Before
    fun setUp() {
        controller = MediaViewController(context)
    }

    @After
    fun tearDown() {
        controller.onDetachedFromWindow()
    }

    @Test
    fun computeCenterCropSrcRect_squareOnPortrait_isSymmetricAndFullHeight() {
        val rect = controller.computeCenterCropSrcRect(1000, 1000, 1440, 3120)
        assertThat(rect.top).isEqualTo(0)
        assertThat(rect.bottom).isEqualTo(1000)
        val leftMargin = rect.left
        val rightMargin = 1000 - rect.right
        assertThat(abs(leftMargin - rightMargin)).isAtMost(1)
        assertThat(rect.width()).isEqualTo(462)
    }

    @Test
    fun computeCenterCropSrcRect_wide16x9OnPortrait_isSymmetricAndFullHeight() {
        val rect = controller.computeCenterCropSrcRect(1600, 900, 1080, 2400)
        assertThat(rect.top).isEqualTo(0)
        assertThat(rect.bottom).isEqualTo(900)
        val leftMargin = rect.left
        val rightMargin = 1600 - rect.right
        assertThat(abs(leftMargin - rightMargin)).isAtMost(1)
        assertThat(rect.width()).isEqualTo(405)
    }

    @Test
    fun computeCenterCropSrcRect_tallOnSquare_isSymmetricAndFullWidth() {
        val rect = controller.computeCenterCropSrcRect(500, 2000, 1000, 1000)
        assertThat(rect.left).isEqualTo(0)
        assertThat(rect.right).isEqualTo(500)
        val topMargin = rect.top
        val bottomMargin = 2000 - rect.bottom
        assertThat(abs(topMargin - bottomMargin)).isAtMost(1)
        assertThat(rect.height()).isEqualTo(500)
    }

    @Test
    fun resizeAndCropArtwork_producesExactTargetBoundsAndPreservesCenterStrip() {
        // 100x100 source: left/right 25px red, center 50px green.
        val src = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(src)
        val paint = Paint()
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, 100f, 100f, paint)
        paint.color = Color.GREEN
        canvas.drawRect(25f, 0f, 75f, 100f, paint)

        val out = controller.resizeAndCropArtwork(src, 40, 100)
        try {
            assertThat(out.width).isEqualTo(40)
            assertThat(out.height).isEqualTo(100)
            // Cropped region is [30..70] in source, which lies strictly inside [25..75] green.
            assertThat(out.getPixel(20, 50)).isEqualTo(Color.GREEN)
            assertThat(out.getPixel(2, 50)).isEqualTo(Color.GREEN)
            assertThat(out.getPixel(37, 50)).isEqualTo(Color.GREEN)
        } finally {
            out.recycle()
            src.recycle()
        }
    }
}
