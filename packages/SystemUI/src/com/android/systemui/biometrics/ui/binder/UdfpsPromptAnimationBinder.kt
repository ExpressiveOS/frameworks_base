/*
 * Copyright (C) 2025 ExpressiveOS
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

package com.android.systemui.biometrics.ui.binder

import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.systemui.biometrics.ui.viewmodel.PromptViewModel
import com.android.systemui.lifecycle.repeatWhenAttached
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

private const val TAG = "UdfpsPromptAnimationBinder"
private const val UDFPS_ANIMATIONS_PACKAGE = "org.expressiveos.udfps.animations"

/** Lets the caller forward raw touch events to drive animation start/stop immediately. */
interface UdfpsPromptAnimationController {
    fun onTouchEvent(event: MotionEvent)
}

object UdfpsPromptAnimationBinder {

    @JvmStatic
    fun bind(animView: ImageView, viewModel: PromptViewModel): UdfpsPromptAnimationController? {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            animView.visibility = View.INVISIBLE
            return null
        }
        val appContext = animView.context.applicationContext
        val styleIdx = Settings.System.getIntForUser(
            appContext.contentResolver,
            Settings.System.UDFPS_ANIM_STYLE,
            0,
            UserHandle.USER_CURRENT,
        )
        if (styleIdx <= 0) {
            animView.visibility = View.INVISIBLE
            return null
        }

        animView.visibility = View.INVISIBLE
        var anim: AnimationDrawable? = null
        var isAuthenticatedOrError = false
        var isPendingStart = false

        fun startAnim() {
            if (!ValueAnimator.areAnimatorsEnabled()) return
            val drawable = anim
            if (drawable == null) {
                isPendingStart = true
                return
            }
            isPendingStart = false
            animView.visibility = View.VISIBLE
            drawable.stop()
            drawable.selectDrawable(0)
            drawable.start()
        }

        fun stopAnim() {
            isPendingStart = false
            anim?.let { drawable ->
                drawable.stop()
                drawable.selectDrawable(0)
            }
            animView.visibility = View.INVISIBLE
        }

        animView.repeatWhenAttached {
            val bgDrawable = withContext(Dispatchers.IO) {
                getBgDrawable(appContext, styleIdx)
            }
            val loadedAnim = bgDrawable as? AnimationDrawable
            if (loadedAnim == null) {
                isPendingStart = false
                animView.setImageDrawable(null)
                animView.visibility = View.INVISIBLE
                return@repeatWhenAttached
            }

            anim = loadedAnim
            animView.setImageDrawable(loadedAnim)
            if (isPendingStart && !isAuthenticatedOrError) {
                startAnim()
            } else {
                animView.visibility = View.INVISIBLE
            }

            lifecycle.addObserver(
                object : DefaultLifecycleObserver {
                    override fun onStop(owner: LifecycleOwner) {
                        stopAnim()
                    }
                }
            )

            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val shouldStop =
                    combine(viewModel.showingError, viewModel.isAuthenticated) { showingError, authState ->
                            showingError || authState.isAuthenticated
                        }
                        .distinctUntilChanged()

                launch {
                    shouldStop.collect { stop ->
                        isAuthenticatedOrError = stop
                        if (stop) stopAnim()
                    }
                }
            }

            stopAnim()
        }

        return object : UdfpsPromptAnimationController {
            override fun onTouchEvent(event: MotionEvent) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (!isAuthenticatedOrError) startAnim()
                    }
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> stopAnim()
                }
            }
        }
    }

    private fun getBgDrawable(context: Context, styleIdx: Int): Drawable? {
        if (styleIdx <= 0) return null
        val apkResources: Resources
        try {
            apkResources = context.packageManager
                .getResourcesForApplication(UDFPS_ANIMATIONS_PACKAGE)
        } catch (e: PackageManager.NameNotFoundException) {
            Log.e(TAG, "Failed to load package resources", e)
            return null
        }
        val res = apkResources.getIdentifier(
            "udfps_animation_styles", "array", UDFPS_ANIMATIONS_PACKAGE
        )
        if (res == 0) return null
        val styleNames = apkResources.getStringArray(res)
        if (styleIdx >= styleNames.size) return null
        val drawableName = styleNames[styleIdx]
        return try {
            val resId = apkResources.getIdentifier(
                drawableName, "drawable", UDFPS_ANIMATIONS_PACKAGE
            )
            if (resId == 0) null else apkResources.getDrawable(resId, null)
        } catch (e: Resources.NotFoundException) {
            Log.w(TAG, "Drawable resource not found: $drawableName", e)
            null
        }
    }
}
