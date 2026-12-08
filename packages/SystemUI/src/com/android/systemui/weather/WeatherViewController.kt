/*
 * Copyright (C) 2025 the AxionAOSP Project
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
package com.android.systemui.weather

import android.content.Context
import android.database.ContentObserver
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.net.Uri
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView

import com.android.internal.util.android.OmniJawsClient

import com.android.systemui.Dependency
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.res.R

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class WeatherViewController(
    private val context: Context,
    private val weatherIcon: ImageView,
    private val weatherTemp: TextView,
    private val weatherInfoView: View,
    private val isCustomClock: Boolean = false,
) : OmniJawsClient.OmniJawsObserver {

    private var weatherInfo: OmniJawsClient.WeatherInfo? = null
    private var scope: CoroutineScope? = null

    private var mDozing = false
    private var isObserving = false
    private val statusBarStateController: StatusBarStateController = Dependency.get(StatusBarStateController::class.java)
    private val bgHandler: Handler = Handler(Dependency.get(Dependency.BG_LOOPER))

    private val statusBarStateListener = object : StatusBarStateController.StateListener {
        override fun onStateChanged(newState: Int) {}

        override fun onDozingChanged(dozing: Boolean) {
            mDozing = dozing
            weatherTemp.isSelected = !dozing
            updateIconTint()
        }
    }

    private val weatherSettingsFlow = MutableStateFlow(
        WeatherSettings(
            weatherEnabled = false,
            showWeatherLocation = false,
            showWeatherText = true,
            showWindInfo = false,
            showHumidityInfo = false,
            customClockWeather = true,
            customClockEnabled = false,
        )
    )

    private val refreshSettingsRunnable = Runnable {
        weatherSettingsFlow.value = getWeatherSettings()
    }

    private val settingsObserver = object : ContentObserver(bgHandler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            weatherSettingsFlow.value = getWeatherSettings()
        }
    }

    fun init() {
        if (isObserving) return
        val activeScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        scope = activeScope

        val resolver = context.contentResolver
        try {
            resolver.registerContentObserver(
                Settings.System.getUriFor(LOCKSCREEN_WEATHER_ENABLED),
                false, settingsObserver, UserHandle.USER_ALL
            )
            resolver.registerContentObserver(
                Settings.System.getUriFor(LOCKSCREEN_WEATHER_LOCATION),
                false, settingsObserver, UserHandle.USER_ALL
            )
            resolver.registerContentObserver(
                Settings.System.getUriFor(LOCKSCREEN_WEATHER_TEXT),
                false, settingsObserver, UserHandle.USER_ALL
            )
            resolver.registerContentObserver(
                Settings.System.getUriFor(LOCKSCREEN_WEATHER_WIND_INFO),
                false, settingsObserver, UserHandle.USER_ALL
            )
            resolver.registerContentObserver(
                Settings.System.getUriFor(LOCKSCREEN_WEATHER_HUMIDITY_INFO),
                false, settingsObserver, UserHandle.USER_ALL
            )
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(CUSTOM_CLOCK_WEATHER),
                false, settingsObserver, UserHandle.USER_ALL
            )
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_STYLE),
                false, settingsObserver, UserHandle.USER_ALL
            )
            isObserving = true
        } catch (_: Exception) {
            isObserving = false
        }

        bgHandler.post(refreshSettingsRunnable)
        activeScope.launch {
            weatherSettingsFlow.collectLatest { applyWeatherSettings(it) }
        }
        statusBarStateController.addCallback(statusBarStateListener)
        statusBarStateListener.onDozingChanged(statusBarStateController.isDozing())
    }

    private fun getConditionText(condition: String): String {
        val locale = context.resources.configuration.locales[0]
        val isEnglish = locale.language.startsWith("en", ignoreCase = true)

        if (!isEnglish) {
            for ((key, value) in WEATHER_CONDITIONS) {
                if (condition.contains(key)) {
                    return context.resources.getString(value)
                }
            }
        }
        return condition.split(" ").joinToString(" ") { it.replaceFirstChar { char -> char.uppercaseChar() } }
    }

    private fun getWeatherSettings() = WeatherSettings(
        weatherEnabled = getSystemSetting(LOCKSCREEN_WEATHER_ENABLED),
        showWeatherLocation = getSystemSetting(LOCKSCREEN_WEATHER_LOCATION),
        showWeatherText = getSystemSetting(LOCKSCREEN_WEATHER_TEXT, defaultValue = 1),
        showWindInfo = getSystemSetting(LOCKSCREEN_WEATHER_WIND_INFO),
        showHumidityInfo = getSystemSetting(LOCKSCREEN_WEATHER_HUMIDITY_INFO),
        customClockWeather = getSecureSetting(CUSTOM_CLOCK_WEATHER, defaultValue = 1),
        customClockEnabled =
            getSecureSetting(Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_STYLE, defaultValue = 0),
    )

    private fun getSystemSetting(setting: String, defaultValue: Int = 0) =
        Settings.System.getIntForUser(context.contentResolver, setting, defaultValue, UserHandle.USER_CURRENT) != 0

    private fun getSecureSetting(setting: String, defaultValue: Int = 0) =
        Settings.Secure.getIntForUser(context.contentResolver, setting, defaultValue, UserHandle.USER_CURRENT) != 0

    private fun applyWeatherSettings(settings: WeatherSettings) {
        if (!settings.weatherEnabled) {
            hideAllViews()
            OmniJawsClient.get().removeObserver(context, this@WeatherViewController)
        } else {
            OmniJawsClient.get().addObserver(context, this@WeatherViewController)
            updateWeather()
            showAllViews()
        }
    }

    override fun weatherUpdated() = updateWeather()

    private fun updateIconTint() {
        if (mDozing) {
            val matrix = ColorMatrix()
            matrix.setSaturation(0f)
            weatherIcon.colorFilter = ColorMatrixColorFilter(matrix)
        } else {
            weatherIcon.colorFilter = null
        }
    }

    private var weatherFetchJob: Job? = null

    private fun updateWeather() {
        val settings = weatherSettingsFlow.value

        if (!settings.weatherEnabled) {
            weatherFetchJob?.cancel()
            hideAllViews()
            return
        }

        val shouldShow =
            if (isCustomClock) {
                settings.customClockEnabled && settings.customClockWeather
            } else {
                !settings.customClockEnabled || !settings.customClockWeather
            }
        if (!shouldShow) {
            weatherFetchJob?.cancel()
            hideAllViews()
            return
        }

        val activeScope = scope ?: return
        weatherFetchJob?.cancel()
        weatherFetchJob = activeScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val client = OmniJawsClient.get()
                    client.queryWeather(context)
                    val info = client.weatherInfo
                    val icon = info?.let {
                        client.getWeatherConditionImage(context, it.conditionCode)
                    }
                    Pair(info, icon)
                } catch (e: Exception) {
                    Log.w("WeatherViewController", "Failed to query weather", e)
                    null
                }
            }
            if (!isActive) return@launch
            result?.first?.let { info ->
                weatherInfo = info
                weatherIcon.setImageDrawable(result.second)
                updateIconTint()
                weatherTemp.text = buildWeatherText(info)
                weatherTemp.isSelected = !mDozing
            }
            applyElementVisibility(weatherSettingsFlow.value)
        }
    }

    private fun hideAllViews() {
        weatherTemp.isSelected = false
        listOf(weatherInfoView, weatherIcon, weatherTemp).forEach {
            it.visibility = View.GONE
        }
    }

    private fun showAllViews() {
        scope?.launch {
            applyElementVisibility(weatherSettingsFlow.value)
        }
    }

    private fun applyElementVisibility(settings: WeatherSettings) {
        val show =
            settings.weatherEnabled &&
                if (isCustomClock) {
                    settings.customClockEnabled && settings.customClockWeather
                } else {
                    !settings.customClockEnabled || !settings.customClockWeather
                }
        val visibility = if (show) View.VISIBLE else View.GONE
        weatherInfoView.visibility = visibility
        weatherIcon.visibility = visibility
        weatherTemp.visibility = visibility
        if (!show) {
            weatherTemp.isSelected = false
        }
    }

    private fun buildWeatherText(info: OmniJawsClient.WeatherInfo): String {
        val settings = weatherSettingsFlow.value
        val conditionText = getConditionText(info.condition.lowercase())

        val locationText = if (settings.showWeatherLocation) " • ${info.city}" else ""
        val conditionDisplay = if (settings.showWeatherText) " • $conditionText" else ""
        val windDisplay = if (settings.showWindInfo) " • ${info.windSpeed} ${info.windUnits} ${info.pinWheel}" else ""
        val humidityDisplay = if (settings.showHumidityInfo) " • ${info.humidity}" else ""

        return "${info.temp}${info.tempUnits}$locationText$conditionDisplay$windDisplay$humidityDisplay"
    }

    override fun weatherError(errorReason: Int) {
        if (errorReason == OmniJawsClient.EXTRA_ERROR_DISABLED) {
            weatherInfo = null
            weatherIcon.setImageDrawable(null)
            weatherTemp.text = ""
            hideAllViews()
        }
    }

    fun removeObserver() {
        if (isObserving) {
            try {
                context.contentResolver.unregisterContentObserver(settingsObserver)
            } catch (_: Exception) {
            }
            isObserving = false
        }
        bgHandler.removeCallbacks(refreshSettingsRunnable)
        scope?.cancel()
        scope = null
        OmniJawsClient.get().removeObserver(context, this)
        statusBarStateController.removeCallback(statusBarStateListener)
    }

    data class WeatherSettings(
        val weatherEnabled: Boolean,
        val showWeatherLocation: Boolean,
        val showWeatherText: Boolean,
        val showWindInfo: Boolean,
        val showHumidityInfo: Boolean,
        val customClockWeather: Boolean,
        val customClockEnabled: Boolean = false,
    )

    companion object {
        private const val LOCKSCREEN_WEATHER_ENABLED = "lockscreen_weather_enabled"
        private const val LOCKSCREEN_WEATHER_LOCATION = "lockscreen_weather_location"
        private const val LOCKSCREEN_WEATHER_TEXT = "lockscreen_weather_text"
        private const val LOCKSCREEN_WEATHER_WIND_INFO = "lockscreen_weather_wind_info"
        private const val LOCKSCREEN_WEATHER_HUMIDITY_INFO = "lockscreen_weather_humidity_info"
        const val CUSTOM_CLOCK_WEATHER = "custom_clock_weather"

        private val WEATHER_CONDITIONS = mapOf(
            "clouds" to R.string.weather_condition_clouds,
            "rain" to R.string.weather_condition_rain,
            "clear" to R.string.weather_condition_clear,
            "storm" to R.string.weather_condition_storm,
            "snow" to R.string.weather_condition_snow,
            "wind" to R.string.weather_condition_wind,
            "mist" to R.string.weather_condition_mist
        )
    }
}
