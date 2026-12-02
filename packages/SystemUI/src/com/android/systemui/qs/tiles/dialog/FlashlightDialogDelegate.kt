/*
 * Copyright (C) 2025 Neoteric OS
             (C) 2024-2025 The Clover Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.qs.tiles.dialog

import android.content.Context
import android.os.Bundle
import android.os.UserHandle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.widget.FrameLayout
import android.view.ContextThemeWrapper
import android.view.Gravity
import kotlin.math.roundToInt
import androidx.annotation.MainThread
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.res.R
import com.android.systemui.statusbar.phone.SystemUIDialog
import com.android.systemui.statusbar.policy.FlashlightController
import com.android.systemui.util.concurrency.DelayableExecutor
import com.google.android.material.slider.Slider
import javax.inject.Inject
import android.view.View

class FlashlightDialogDelegate @Inject constructor(
    private val context: Context,
    private val systemUIDialogFactory: SystemUIDialog.Factory,
    @Main private val mainExecutor: DelayableExecutor,
    @Background private val backgroundExecutor: DelayableExecutor,
    private val flashlightController: FlashlightController
) : SystemUIDialog.Delegate {

    private lateinit var slider: Slider

    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val flashlightMoveHaptic: VibrationEffect =
        VibrationEffect.get(VibrationEffect.EFFECT_TICK)

    override fun createDialog(): SystemUIDialog = systemUIDialogFactory.create(this)

    override fun beforeCreate(dialog: SystemUIDialog, savedInstanceState: Bundle?) {
        dialog.setTitle(R.string.flashlight_strength_title)
        
        val density = dialog.context.resources.displayMetrics.density
        val padH = (24f * density).roundToInt()
        val padV = (16f * density).roundToInt()
        val container = FrameLayout(dialog.context).apply {
            setPadding(padH, padV, padH, padV)
        }

        val themedContext = ContextThemeWrapper(dialog.context,
                com.google.android.material.R.style.Theme_Material3_DynamicColors_DayNight)
        slider = Slider(themedContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        container.addView(slider)
        dialog.setView(container)
        dialog.setPositiveButton(R.string.quick_settings_done, null, true)
        dialog.setNeutralButton(
            if (flashlightController.isEnabled())
                R.string.flashlight_strength_turn_off
            else
                R.string.flashlight_strength_turn_on,
            { _, _ ->
                val newState = !flashlightController.isEnabled()
                flashlightController.setFlashlight(newState)
                dialog.getButton(SystemUIDialog.BUTTON_NEUTRAL)?.text =
                    if (newState)
                        dialog.context.getString(R.string.flashlight_strength_turn_off)
                    else
                        dialog.context.getString(R.string.flashlight_strength_turn_on)
            },
            false
        )
    }

    override fun onCreate(dialog: SystemUIDialog, savedInstanceState: Bundle?) {
        val maxLevel = flashlightController.getMaxLevel()
        val numLevels = maxLevel.coerceAtLeast(1)
        val currentPercent = flashlightController.getCurrentPercent()

        if (numLevels <= 1) {
            slider.isEnabled = false
            slider.valueFrom = 0f
            slider.valueTo = 1f
            slider.stepSize = 1f
            slider.value = if (flashlightController.isEnabled()) 1f else 0f
            slider.visibility = View.GONE
            return
        }

        val hapticsEnabled =
            Settings.System.getIntForUser(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1,
                UserHandle.USER_CURRENT,
            ) != 0

        slider.visibility = View.VISIBLE
        slider.isEnabled = true
        slider.valueFrom = 1f
        slider.valueTo = numLevels.toFloat()
        slider.stepSize = 1f
        slider.setTickVisible(numLevels <= 10)
        slider.value = ((currentPercent * numLevels).roundToInt()).coerceIn(1, numLevels).toFloat()
        slider.setLabelFormatter { value ->
            ((value / numLevels) * 100).roundToInt().coerceIn(0, 100).toString() + "%" }

        var lastLevel = -1
        slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                val level = value.toInt()
                if (level != lastLevel) {
                    if (hapticsEnabled) {
                        vibrateForLevel(level, numLevels)
                    }
                    lastLevel = level
                }
                updateFlashlightStrength(level, maxLevel)
            }
        }
    }

    private fun vibrateForLevel(level: Int, maxLevel: Int) {

        val v = vibrator ?: return
        if (!v.hasVibrator()) return

        val safeMax = maxLevel.coerceAtLeast(1)
        val safeLevel = level.coerceIn(1, safeMax)
        val denom = (safeMax - 1).coerceAtLeast(1)
        val t = ((safeLevel - 1).toFloat() / denom).coerceIn(0f, 1f)
        val minScale = 0.12f
        val scale = (minScale + (1.0f - minScale) * t).coerceIn(0f, 1f)

        val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
        val primitive = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        if (v.areAllPrimitivesSupported(primitive)) {
            val effect = VibrationEffect.startComposition()
                .addPrimitive(primitive, scale)
                .compose()
            v.vibrate(effect, attrs)
        } else {
            // Fallback
            v.vibrate(flashlightMoveHaptic, attrs)
        }
    }

    @MainThread
    private fun updateFlashlightStrength(level: Int, maxLevel: Int) {
        flashlightController.setFlashlightStrengthLevel(
            level.coerceIn(1, maxLevel.coerceAtLeast(1))
        )
    }
}
