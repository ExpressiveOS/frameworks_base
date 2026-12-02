/*
 * Copyright (C) 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.keyguard.ui.binder

import android.app.ActivityThread
import android.os.VibrationEffect
import android.os.Vibrator
import com.android.systemui.Flags
import kotlin.time.Duration.Companion.milliseconds

object KeyguardBottomAreaVibrations {

    val ShakeAnimationDuration =
        if (Flags.msdlFeedback()) {
            285.milliseconds
        } else {
            300.milliseconds
        }
    val ShakeAnimationCycles =
        if (Flags.msdlFeedback()) {
            3f
        } else {
            5f
        }

    private const val SmallVibrationScale = 0.3f
    private const val BigVibrationScale = 0.6f

    @Volatile
    private var cachedPrimitivesSupported: Boolean? = null

    val areAllPrimitivesSupported: Boolean
        get() {
            cachedPrimitivesSupported?.let { return it }
            val app = ActivityThread.currentApplication() ?: return false
            val vibrator = app.getSystemService(Vibrator::class.java)
            val supported =
                vibrator?.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                    VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
                ) ?: false
            cachedPrimitivesSupported = supported
            return supported
        }

    val ShakeAlt = VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
    val Shake =
        VibrationEffect.startComposition()
            .apply {
                val vibrationDelayMs =
                    (ShakeAnimationDuration.inWholeMilliseconds / (ShakeAnimationCycles * 2))
                        .toInt()

                val vibrationCount = ShakeAnimationCycles.toInt() * 2
                repeat(vibrationCount) {
                    addPrimitive(
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                        SmallVibrationScale,
                        vibrationDelayMs,
                    )
                }
            }
            .compose()

    val ActivatedAlt = VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
    val Activated =
        VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, BigVibrationScale, 0)
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.1f, 0)
            .compose()

    val DeactivatedAlt = VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
    val Deactivated =
        VibrationEffect.startComposition()
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, BigVibrationScale, 0)
            .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.1f, 0)
            .compose()
}
