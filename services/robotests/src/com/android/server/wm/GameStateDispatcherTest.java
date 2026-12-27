/*
 * SPDX-FileCopyrightText: 2026 The ExpressiveOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.os.BatteryManager;
import android.os.UserHandle;
import android.provider.Settings;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.junit.runner.RunWith;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowBatteryManager;
import org.robolectric.shadows.ShadowServiceManager;

import java.util.concurrent.TimeUnit;

import vendor.expressiveos.health.ChargingControlSupportedMode;
import vendor.expressiveos.health.ChargingLimitInfo;
import vendor.expressiveos.health.IChargingControl;

@RunWith(AndroidJUnit4.class)
public class GameStateDispatcherTest {

    private static final String HEALTH_SERVICE = IChargingControl.DESCRIPTOR + "/default";
    private static final String KEY_BYPASS_CHARGE_ENABLED = "bypass_charge_enabled";
    private static final String KEY_CHARGE_OPTIMIZATION_MODE =
            Settings.Secure.CHARGE_OPTIMIZATION_MODE;
    private static final String KEY_EOS_ENABLED = "eos_charging_control_enabled";
    private static final String KEY_EOS_LIMIT = "eos_charging_control_limit";
    private static final String KEY_EOS_BYPASS = "eos_charging_control_bypass";

    @Rule
    public final Timeout mPerTestTimeout = new Timeout(30, TimeUnit.SECONDS);

    private Context mContext;
    private ShadowBatteryManager mShadowBatteryManager;

    @Before
    public void setUp() {
        mContext = ApplicationProvider.getApplicationContext();
        ShadowServiceManager.setServiceDeclaredOrNot(HEALTH_SERVICE, false);
        BatteryManager bm = mContext.getSystemService(BatteryManager.class);
        mShadowBatteryManager = Shadows.shadowOf(bm);
        mShadowBatteryManager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 65);
        clearSettings();
    }

    @After
    public void tearDown() {
        ShadowServiceManager.setServiceDeclaredOrNot(HEALTH_SERVICE, false);
        clearSettings();
    }

    private static void registerHal(FakeChargingControl hal) {
        ShadowServiceManager.addBinderService(HEALTH_SERVICE, IChargingControl.class, hal);
        ShadowServiceManager.setServiceDeclaredOrNot(HEALTH_SERVICE, true);
    }

    private void clearSettings() {
        Settings.System.putIntForUser(mContext.getContentResolver(),
                KEY_BYPASS_CHARGE_ENABLED, 1, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_CHARGE_OPTIMIZATION_MODE, 0, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_ENABLED, 0, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_LIMIT, 80, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_BYPASS, 0, UserHandle.USER_CURRENT);
    }

    @Test
    public void switchBetweenGames_preservesOriginalPreGameChargeLimit() {
        FakeChargingControl hal = new FakeChargingControl(ChargingControlSupportedMode.LIMIT);
        hal.limitMin = 75;
        hal.limitMax = 80;
        registerHal(hal);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_ENABLED, 1, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_LIMIT, 80, UserHandle.USER_CURRENT);

        GameStateDispatcher dispatcher = new GameStateDispatcher(mContext);
        mShadowBatteryManager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 62);
        dispatcher.dispatchGameState(true, "com.example.gamea");
        assertThat(hal.limitMax).isEqualTo(62);

        // Switching straight to Game B must not overwrite saved pre-game limit (80) with 62.
        mShadowBatteryManager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 61);
        dispatcher.dispatchGameState(true, "com.example.gameb");

        dispatcher.dispatchGameState(false, null);
        assertThat(hal.limitMax).isEqualTo(80);
        assertThat(hal.limitMin).isEqualTo(75);
    }

    @Test
    public void manualBypassEnabledMidGame_gameExitDoesNotDisableManualBypass() {
        FakeChargingControl hal = new FakeChargingControl(ChargingControlSupportedMode.LIMIT);
        registerHal(hal);
        GameStateDispatcher dispatcher = new GameStateDispatcher(mContext);

        mShadowBatteryManager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 70);
        dispatcher.dispatchGameState(true, "com.example.gamea");
        assertThat(hal.limitMax).isEqualTo(70);

        // User enables Bypass Charging manually via QS tile mid-game.
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_ENABLED, 1, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_BYPASS, 1, UserHandle.USER_CURRENT);
        int writesBeforeExit = hal.setLimitCalls;

        dispatcher.dispatchGameState(false, null);
        assertThat(hal.setLimitCalls).isEqualTo(writesBeforeExit);
        assertThat(hal.limitMax).isEqualTo(70);
    }

    @Test
    public void manualLimitEnabledMidGame_gameExitRestoresCurrentSettingsLimit() {
        FakeChargingControl hal = new FakeChargingControl(ChargingControlSupportedMode.LIMIT);
        registerHal(hal);
        GameStateDispatcher dispatcher = new GameStateDispatcher(mContext);

        mShadowBatteryManager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 65);
        dispatcher.dispatchGameState(true, "com.example.gamea");
        assertThat(hal.limitMax).isEqualTo(65);

        // User turns on Charging Control Limit 85% in Settings mid-game.
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_ENABLED, 1, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_LIMIT, 85, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_EOS_BYPASS, 0, UserHandle.USER_CURRENT);

        dispatcher.dispatchGameState(false, null);
        assertThat(hal.limitMax).isEqualTo(85);
        assertThat(hal.limitMin).isEqualTo(80);
    }

    @Test
    public void stockChargingOptimizationActive_gameBypassYieldsWithoutClobberingHal() {
        FakeChargingControl hal = new FakeChargingControl(ChargingControlSupportedMode.LIMIT);
        hal.limitMin = 75;
        hal.limitMax = 80;
        registerHal(hal);
        Settings.Secure.putIntForUser(mContext.getContentResolver(),
                KEY_CHARGE_OPTIMIZATION_MODE, 1, UserHandle.USER_CURRENT);

        GameStateDispatcher dispatcher = new GameStateDispatcher(mContext);
        dispatcher.dispatchGameState(true, "com.example.gamea");
        dispatcher.dispatchGameState(false, null);

        assertThat(hal.setLimitCalls).isEqualTo(0);
        assertThat(hal.limitMax).isEqualTo(80);
    }

    @Test
    public void batteryAt100Percent_clampsBypassHoldLevelTo99() {
        FakeChargingControl hal = new FakeChargingControl(ChargingControlSupportedMode.LIMIT);
        registerHal(hal);
        mShadowBatteryManager.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 100);

        GameStateDispatcher dispatcher = new GameStateDispatcher(mContext);
        dispatcher.dispatchGameState(true, "com.example.gamea");

        assertThat(hal.limitMax).isEqualTo(99);
        assertThat(hal.limitMin).isEqualTo(94);
    }

    @Test
    public void hardwareBypassHal_usesSetChargingEnabledOnGameEnterAndExit() {
        FakeChargingControl hal = new FakeChargingControl(ChargingControlSupportedMode.BYPASS);
        registerHal(hal);

        GameStateDispatcher dispatcher = new GameStateDispatcher(mContext);
        dispatcher.dispatchGameState(true, "com.example.gamea");
        assertThat(hal.chargingEnabled).isFalse();

        dispatcher.dispatchGameState(false, null);
        assertThat(hal.chargingEnabled).isTrue();
    }

    private static final class FakeChargingControl extends IChargingControl.Stub {
        private final int mSupportedMode;
        boolean chargingEnabled = true;
        int limitMin = 0;
        int limitMax = 100;
        int setLimitCalls = 0;

        FakeChargingControl(int supportedMode) {
            mSupportedMode = supportedMode;
        }

        @Override
        public boolean getChargingEnabled() {
            return chargingEnabled;
        }

        @Override
        public void setChargingEnabled(boolean enabled) {
            chargingEnabled = enabled;
        }

        @Override
        public long getChargingDeadline() {
            return 0L;
        }

        @Override
        public void setChargingDeadline(long deadline) {}

        @Override
        public ChargingLimitInfo getChargingLimit() {
            ChargingLimitInfo info = new ChargingLimitInfo();
            info.min = limitMin;
            info.max = limitMax;
            return info;
        }

        @Override
        public void setChargingLimit(ChargingLimitInfo limit) {
            if (limit.min < 0 || limit.min >= limit.max || limit.max > 100) {
                throw new IllegalArgumentException("Invalid range " + limit.min + ".." + limit.max);
            }
            limitMin = limit.min;
            limitMax = limit.max;
            setLimitCalls++;
        }

        @Override
        public int getSupportedMode() {
            return mSupportedMode;
        }

        @Override
        public int getInterfaceVersion() {
            return IChargingControl.VERSION;
        }

        @Override
        public String getInterfaceHash() {
            return IChargingControl.HASH;
        }
    }

}
