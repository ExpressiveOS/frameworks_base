/*
 * SPDX-FileCopyrightText: 2026 The ExpressiveOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.service.quicksettings.Tile
import android.testing.TestableLooper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.internal.logging.MetricsLogger
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.qs.logging.QSLogger
import com.android.systemui.qs.tiles.BypassChargingTile
import com.android.systemui.statusbar.policy.BatteryController
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.shadows.ShadowServiceManager
import vendor.expressiveos.health.ChargingControlSupportedMode
import vendor.expressiveos.health.ChargingLimitInfo
import vendor.expressiveos.health.IChargingControl

@SmallTest
@RunWith(AndroidJUnit4::class)
@TestableLooper.RunWithLooper(setAsMainLooper = true)
class BypassChargingTileTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    private lateinit var testLooper: TestableLooper
    private lateinit var host: QSHost
    private lateinit var batteryController: BatteryController

    private val createdTiles = mutableListOf<BypassChargingTile>()

    @Before
    fun setUp() {
        testLooper = TestableLooper.get(this)
        ShadowServiceManager.setServiceDeclaredOrNot(HEALTH_SERVICE, false)
        host = mock {
            on { context } doReturn mContext
            on { userContext } doReturn mContext
            on { userId } doReturn UserHandle.myUserId()
        }
        batteryController = mock {
            on { isPluggedIn } doReturn true
        }
        clearSettings()
    }

    @After
    fun tearDown() {
        createdTiles.forEach { it.destroy() }
        createdTiles.clear()
        ShadowServiceManager.setServiceDeclaredOrNot(HEALTH_SERVICE, false)
        clearSettings()
    }

    private fun registerHal(hal: FakeChargingControl) {
        ShadowServiceManager.addBinderService(HEALTH_SERVICE, IChargingControl::class.java, hal)
        ShadowServiceManager.setServiceDeclaredOrNot(HEALTH_SERVICE, true)
    }

    private fun clearSettings() {
        val cr = mContext.contentResolver
        Settings.Secure.putIntForUser(cr, KEY_CHARGE_OPTIMIZATION_MODE, 0, UserHandle.USER_CURRENT)
        Settings.Secure.putIntForUser(cr, KEY_ENABLED, 0, UserHandle.USER_CURRENT)
        Settings.Secure.putIntForUser(cr, KEY_LIMIT, 80, UserHandle.USER_CURRENT)
        Settings.Secure.putIntForUser(cr, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        Settings.Secure.putIntForUser(cr, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT)
    }

    private fun newTile(): BypassChargingTile {
        val tile = BypassChargingTile(
            host,
            mock<QsEventLogger>(),
            testLooper.looper,
            Handler(testLooper.looper),
            mock<FalsingManager>(),
            mock<MetricsLogger>(),
            mock<StatusBarStateController>(),
            mock<ActivityStarter>(),
            mock<QSLogger>(),
            batteryController,
        )
        createdTiles.add(tile)
        tile.setTileSpec(BypassChargingTile.TILE_SPEC)
        tile.initialize()
        tile.refreshState()
        testLooper.processAllMessages()
        return tile
    }

    @Test
    fun bypassOnlyHal_enablesAndDisablesChargingViaHardwareBypass() {
        val hal = FakeChargingControl(supportedMode = ChargingControlSupportedMode.BYPASS)
        registerHal(hal)

        val tile = newTile()
        assertThat(tile.isAvailable).isTrue()
        assertThat(tile.state.state).isEqualTo(Tile.STATE_INACTIVE)

        tile.click(null)
        testLooper.processAllMessages()

        assertThat(hal.chargingEnabledState).isFalse()
        assertThat(tile.state.state).isEqualTo(Tile.STATE_ACTIVE)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(1)

        tile.click(null)
        testLooper.processAllMessages()

        assertThat(hal.chargingEnabledState).isTrue()
        assertThat(tile.state.state).isEqualTo(Tile.STATE_INACTIVE)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
    }

    @Test
    fun tileAutoEnabledControl_persistsEnabledByTileAcrossTileRecreation() {
        val hal = FakeChargingControl(supportedMode = ChargingControlSupportedMode.LIMIT)
        registerHal(hal)

        val firstTile = newTile()
        firstTile.onBatteryLevelChanged(/* level= */ 68, /* pluggedIn= */ true, /* charging= */ true)
        firstTile.click(null)
        testLooper.processAllMessages()

        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(1)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(1)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(1)

        // Simulate SystemUI restart by destroying firstTile and constructing a fresh instance.
        firstTile.destroy()
        createdTiles.remove(firstTile)

        val recreatedTile = newTile()
        assertThat(recreatedTile.state.state).isEqualTo(Tile.STATE_ACTIVE)

        recreatedTile.click(null)
        testLooper.processAllMessages()

        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
        assertThat(hal.limitMax).isEqualTo(100)
        assertThat(hal.limitMin).isEqualTo(0)
    }

    @Test
    fun userEnabledLimit_tileToggleRestoresUserLimitWithoutDisablingControl() {
        val hal = FakeChargingControl(supportedMode = ChargingControlSupportedMode.LIMIT)
        registerHal(hal)
        Settings.Secure.putIntForUser(mContext.contentResolver, KEY_ENABLED, 1, UserHandle.USER_CURRENT)
        Settings.Secure.putIntForUser(mContext.contentResolver, KEY_LIMIT, 85, UserHandle.USER_CURRENT)

        val tile = newTile()
        tile.onBatteryLevelChanged(/* level= */ 62, /* pluggedIn= */ true, /* charging= */ true)
        tile.click(null)
        testLooper.processAllMessages()

        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(1)

        tile.click(null)
        testLooper.processAllMessages()

        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_ENABLED, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(1)
        assertThat(
            Settings.Secure.getIntForUser(mContext.contentResolver, KEY_BYPASS, 0, UserHandle.USER_CURRENT)
        ).isEqualTo(0)
        assertThat(hal.limitMax).isEqualTo(85)
        assertThat(hal.limitMin).isEqualTo(80)
    }

    private class FakeChargingControl(
        private val supportedMode: Int,
    ) : IChargingControl.Stub() {
        var chargingEnabledState: Boolean = true
        var limitMin: Int = 0
        var limitMax: Int = 100

        override fun getChargingEnabled(): Boolean = chargingEnabledState

        override fun setChargingEnabled(enabled: Boolean) {
            chargingEnabledState = enabled
        }

        override fun getChargingDeadline(): Long = 0L

        override fun setChargingDeadline(deadline: Long) {}

        override fun getChargingLimit(): ChargingLimitInfo =
            ChargingLimitInfo().apply {
                min = limitMin
                max = limitMax
            }

        override fun setChargingLimit(limit: ChargingLimitInfo) {
            limitMin = limit.min
            limitMax = limit.max
        }

        override fun getSupportedMode(): Int = supportedMode

        override fun getInterfaceVersion(): Int = IChargingControl.VERSION

        override fun getInterfaceHash(): String = IChargingControl.HASH
    }

    companion object {
        private val HEALTH_SERVICE = "${IChargingControl.DESCRIPTOR}/default"
        private const val KEY_CHARGE_OPTIMIZATION_MODE = Settings.Secure.CHARGE_OPTIMIZATION_MODE
        private const val KEY_ENABLED = "eos_charging_control_enabled"
        private const val KEY_LIMIT = "eos_charging_control_limit"
        private const val KEY_BYPASS = "eos_charging_control_bypass"
        private const val KEY_ENABLED_BY_TILE = "eos_charging_control_enabled_by_tile"
    }
}
