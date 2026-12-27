/*
 * Copyright (C) 2022-2025 The LineageOS Project
 * Copyright (C) 2026 ExpressiveOS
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

package com.android.systemui.qs.tiles;

import android.content.ContentResolver;
import android.content.Intent;
import android.database.ContentObserver;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.util.Log;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.internal.logging.nano.MetricsProto.MetricsEvent;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.qs.QSTile.Icon;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.policy.BatteryController;

import vendor.expressiveos.health.ChargingControlSupportedMode;
import vendor.expressiveos.health.ChargingLimitInfo;
import vendor.expressiveos.health.IChargingControl;

import javax.inject.Inject;

/**
 * Quick Settings tile for toggling battery bypass charging via {@link IChargingControl}.
 *
 * <p>Gates {@link #isAvailable()} strictly on non-blocking {@link ServiceManager#isDeclared(String)}
 * with zero Binder IPC on the main thread so devices without {@code eos_health} (such as Pixel 11)
 * hide the tile cleanly. Synchronizes state 1:1 with Settings' Charging Control
 * {@link Settings.Secure} keys and enforces mutual exclusion with stock Pixel 80% Charging
 * Optimization ({@link Settings.Secure#CHARGE_OPTIMIZATION_MODE}).
 *
 * <p>Adapted from LineageOS {@code ChargingControlController} / {@code Limit} HAL patterns.
 */
public class BypassChargingTile extends QSTileImpl<BooleanState>
        implements BatteryController.BatteryStateChangeCallback {

    public static final String TILE_SPEC = "bypass_charging";

    private static final String HEALTH_SERVICE = IChargingControl.DESCRIPTOR + "/default";

    // Shared 1:1 with Settings ChargingControlHal (packages/apps/Settings).
    private static final String KEY_CHARGE_OPTIMIZATION_MODE =
            Settings.Secure.CHARGE_OPTIMIZATION_MODE;
    private static final String KEY_ENABLED = "eos_charging_control_enabled";
    private static final String KEY_LIMIT = "eos_charging_control_limit";
    private static final String KEY_BYPASS = "eos_charging_control_bypass";
    private static final String KEY_ENABLED_BY_TILE = "eos_charging_control_enabled_by_tile";

    private static final int MIN_LIMIT_PERCENT = 50;
    private static final int MAX_LIMIT_PERCENT = 95;
    private static final int DEFAULT_LIMIT_PERCENT = 80;
    private static final int LIMIT_STEP = 5;
    private static final int LIMIT_HYSTERESIS = 5;
    private static final int MIN_BYPASS_LEVEL_PERCENT = 20;
    private static final int MAX_BYPASS_LEVEL_PERCENT = 99;
    private static final int DEFAULT_START_PERCENT = 0;
    private static final int DEFAULT_STOP_PERCENT = 100;

    private final BatteryController mBatteryController;
    private final Icon mIcon = ResourceIcon.get(R.drawable.ic_qs_bypass_charging);
    private final boolean mHalDeclared;

    private volatile IChargingControl mChargingControl;
    private volatile int mSupportedMode;
    private volatile int mBatteryLevel = DEFAULT_LIMIT_PERCENT;
    private volatile boolean mPluggedIn;

    private boolean mSettingsObserverRegistered;

    private final ContentObserver mSettingsObserver;

    private final IBinder.DeathRecipient mDeathRecipient = () -> {
        synchronized (BypassChargingTile.this) {
            mChargingControl = null;
            mSupportedMode = 0;
        }
        refreshState();
    };

    @Inject
    public BypassChargingTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger,
            BatteryController batteryController) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mBatteryController = batteryController;
        mHalDeclared = isServiceDeclaredSafe();
        mSettingsObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                reconcileWithStockOptimization();
                if (!isBypassSettingEnabled() && isEnabledByTileSetting()) {
                    Settings.Secure.putIntForUser(
                            mContext.getContentResolver(),
                            KEY_ENABLED_BY_TILE,
                            0,
                            UserHandle.USER_CURRENT);
                }
                refreshState();
            }
        };
        if (mBatteryController != null) {
            mBatteryController.observe(getLifecycle(), this);
        }
    }

    private static boolean isServiceDeclaredSafe() {
        try {
            return ServiceManager.isDeclared(HEALTH_SERVICE);
        } catch (RuntimeException e) {
            Log.w("BypassChargingTile", "Failed to check declaration for " + HEALTH_SERVICE, e);
            return false;
        }
    }

    @Override
    protected void handleDestroy() {
        setSettingsObserverRegistered(false);
        invalidateService();
        super.handleDestroy();
    }

    @Override
    public boolean isAvailable() {
        return mHalDeclared;
    }

    @Override
    public BooleanState newTileState() {
        BooleanState state = new BooleanState();
        state.handlesLongClick = true;
        return state;
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Intent.ACTION_POWER_USAGE_SUMMARY);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.quick_settings_bypass_charging_label);
    }

    @Override
    public int getMetricsCategory() {
        return MetricsEvent.EXPRESSIVE_STUDIO;
    }

    @Override
    public void handleSetListening(boolean listening) {
        super.handleSetListening(listening);
        if (!mHalDeclared) {
            return;
        }
        setSettingsObserverRegistered(listening);
        if (listening) {
            reconcileWithStockOptimization();
            refreshState();
        }
    }

    private void setSettingsObserverRegistered(boolean register) {
        if (mSettingsObserverRegistered == register) {
            return;
        }
        ContentResolver cr = mContext.getContentResolver();
        if (register) {
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_CHARGE_OPTIMIZATION_MODE),
                    false, mSettingsObserver, UserHandle.USER_ALL);
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_ENABLED),
                    false, mSettingsObserver, UserHandle.USER_ALL);
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_LIMIT),
                    false, mSettingsObserver, UserHandle.USER_ALL);
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_BYPASS),
                    false, mSettingsObserver, UserHandle.USER_ALL);
            cr.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_ENABLED_BY_TILE),
                    false, mSettingsObserver, UserHandle.USER_ALL);
            mSettingsObserverRegistered = true;
        } else {
            try {
                cr.unregisterContentObserver(mSettingsObserver);
            } catch (Exception ignored) {
            }
            mSettingsObserverRegistered = false;
        }
    }

    @Override
    public void onBatteryLevelChanged(int level, boolean pluggedIn, boolean charging) {
        boolean pluggedChanged = mPluggedIn != pluggedIn;
        mBatteryLevel = level;
        mPluggedIn = pluggedIn;
        if (pluggedChanged) {
            refreshState();
        }
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        // Runs on QSTileImpl's background mHandler.
        IChargingControl service = getChargingControl();
        int mode = mSupportedMode;
        if (service == null || !supportsBypass(mode)) {
            refreshState();
            return;
        }

        reconcileWithStockOptimization();
        boolean currentlyBypassed = isEffectiveBypassActive();
        if (!currentlyBypassed && !isPluggedIn()) {
            refreshState();
            return;
        }

        if (!currentlyBypassed) {
            enableBypass(service, mode);
        } else {
            disableBypass(service, mode);
        }
        refreshState();
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        // Runs on QSTileImpl's background mHandler.
        state.icon = mIcon;
        state.label = mContext.getString(R.string.quick_settings_bypass_charging_label);
        state.hasLongClickEffect = true;

        IChargingControl service = getChargingControl();
        if (service == null || !supportsBypass(mSupportedMode)) {
            state.value = false;
            state.state = Tile.STATE_UNAVAILABLE;
            state.secondaryLabel = null;
            state.contentDescription = state.label;
            return;
        }

        reconcileWithStockOptimization();
        boolean bypassActive = isEffectiveBypassActive();

        boolean plugged = isPluggedIn();
        state.value = bypassActive;
        if (bypassActive) {
            state.state = Tile.STATE_ACTIVE;
            state.secondaryLabel =
                    mContext.getString(R.string.quick_settings_bypass_charging_on);
        } else if (!plugged) {
            state.state = Tile.STATE_UNAVAILABLE;
            state.secondaryLabel =
                    mContext.getString(R.string.quick_settings_bypass_charging_unplugged);
        } else {
            state.state = Tile.STATE_INACTIVE;
            state.secondaryLabel =
                    mContext.getString(R.string.quick_settings_bypass_charging_off);
        }
        state.contentDescription = state.label + ", " + state.secondaryLabel;
    }

    private void enableBypass(IChargingControl service, int mode) {
        ContentResolver cr = mContext.getContentResolver();
        boolean wasControlEnabled = isChargingControlEnabled();
        boolean disabledStock = false;

        if (isStockChargingOptimizationActive()) {
            Settings.Secure.putIntForUser(
                    cr, KEY_CHARGE_OPTIMIZATION_MODE, 0, UserHandle.USER_CURRENT);
            disabledStock = true;
            Log.i(TAG, "Disabled stock 80% Charging Optimization for mutual exclusion");
        }

        boolean applied;
        try {
            applied = applyBypassToHal(service, mode);
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "Failed to enable bypass charging", e);
            invalidateService();
            applied = false;
        }

        if (!applied) {
            if (disabledStock) {
                Settings.Secure.putIntForUser(
                        cr, KEY_CHARGE_OPTIMIZATION_MODE, 1, UserHandle.USER_CURRENT);
            }
            return;
        }

        Settings.Secure.putIntForUser(
                cr, KEY_ENABLED_BY_TILE, wasControlEnabled ? 0 : 1, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(cr, KEY_ENABLED, 1, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(cr, KEY_BYPASS, 1, UserHandle.USER_CURRENT);
    }

    private void disableBypass(IChargingControl service, int mode) {
        ContentResolver cr = mContext.getContentResolver();
        boolean disableControlCompletely = isEnabledByTileSetting();

        // Do not clobber HAL sysfs if stock 80% Charging Optimization owns the HAL now.
        if (isStockChargingOptimizationActive()) {
            Settings.Secure.putIntForUser(cr, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT);
            Settings.Secure.putIntForUser(cr, KEY_ENABLED, 0, UserHandle.USER_CURRENT);
            Settings.Secure.putIntForUser(cr, KEY_BYPASS, 0, UserHandle.USER_CURRENT);
            return;
        }

        try {
            if (supportsHardwareBypass(mode) || supportsToggle(mode)) {
                service.setChargingEnabled(true);
            }
            if (supportsLimit(mode)) {
                if (disableControlCompletely) {
                    ChargingLimitInfo reset = new ChargingLimitInfo();
                    reset.min = DEFAULT_START_PERCENT;
                    reset.max = DEFAULT_STOP_PERCENT;
                    service.setChargingLimit(reset);
                } else {
                    setLimit(service, getLimitPercent());
                }
            }
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "Failed to disable bypass charging", e);
            invalidateService();
            return;
        }

        Settings.Secure.putIntForUser(cr, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT);
        Settings.Secure.putIntForUser(cr, KEY_BYPASS, 0, UserHandle.USER_CURRENT);
        if (disableControlCompletely) {
            Settings.Secure.putIntForUser(cr, KEY_ENABLED, 0, UserHandle.USER_CURRENT);
        }
    }

    private boolean applyBypassToHal(IChargingControl service, int mode) throws RemoteException {
        if (supportsHardwareBypass(mode) || supportsToggle(mode)) {
            service.setChargingEnabled(false);
            return true;
        }
        if (supportsLimit(mode)) {
            int holdLevel = Math.max(
                    MIN_BYPASS_LEVEL_PERCENT,
                    Math.min(MAX_BYPASS_LEVEL_PERCENT, getBatteryLevel()));
            setLimit(service, holdLevel);
            return true;
        }
        return false;
    }

    private static void setLimit(IChargingControl service, int stopPercent) throws RemoteException {
        int boundedStop = Math.max(
                MIN_BYPASS_LEVEL_PERCENT,
                Math.min(DEFAULT_STOP_PERCENT, stopPercent));
        int startPercent = boundedStop >= DEFAULT_STOP_PERCENT
                ? DEFAULT_START_PERCENT
                : Math.max(0, boundedStop - LIMIT_HYSTERESIS);
        ChargingLimitInfo limit = new ChargingLimitInfo();
        limit.min = startPercent;
        limit.max = boundedStop;
        service.setChargingLimit(limit);
    }

    private boolean isStockChargingOptimizationActive() {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                KEY_CHARGE_OPTIMIZATION_MODE,
                0,
                UserHandle.USER_CURRENT) != 0;
    }

    private boolean isChargingControlEnabled() {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                KEY_ENABLED,
                0,
                UserHandle.USER_CURRENT) != 0;
    }

    private boolean isBypassSettingEnabled() {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                KEY_BYPASS,
                0,
                UserHandle.USER_CURRENT) != 0;
    }

    private boolean isEnabledByTileSetting() {
        return Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                KEY_ENABLED_BY_TILE,
                0,
                UserHandle.USER_CURRENT) != 0;
    }

    private boolean isEffectiveBypassActive() {
        return !isStockChargingOptimizationActive()
                && isChargingControlEnabled()
                && isBypassSettingEnabled();
    }

    private int getLimitPercent() {
        int raw = Settings.Secure.getIntForUser(
                mContext.getContentResolver(),
                KEY_LIMIT,
                DEFAULT_LIMIT_PERCENT,
                UserHandle.USER_CURRENT);
        int clamped = Math.max(MIN_LIMIT_PERCENT, Math.min(MAX_LIMIT_PERCENT, raw));
        int steps = (clamped - MIN_LIMIT_PERCENT + LIMIT_STEP / 2) / LIMIT_STEP;
        return Math.max(
                MIN_LIMIT_PERCENT,
                Math.min(MAX_LIMIT_PERCENT, MIN_LIMIT_PERCENT + steps * LIMIT_STEP));
    }

    private void reconcileWithStockOptimization() {
        if (!isStockChargingOptimizationActive()) {
            return;
        }
        if (isChargingControlEnabled() || isBypassSettingEnabled() || isEnabledByTileSetting()) {
            ContentResolver cr = mContext.getContentResolver();
            Settings.Secure.putIntForUser(cr, KEY_ENABLED_BY_TILE, 0, UserHandle.USER_CURRENT);
            Settings.Secure.putIntForUser(cr, KEY_ENABLED, 0, UserHandle.USER_CURRENT);
            Settings.Secure.putIntForUser(cr, KEY_BYPASS, 0, UserHandle.USER_CURRENT);
            Log.i(TAG, "Stock 80% Charging Optimization active; yielded custom Charging Control");
        }
    }

    private boolean isPluggedIn() {
        return mBatteryController != null ? mBatteryController.isPluggedIn() : mPluggedIn;
    }

    private static boolean supportsToggle(int mode) {
        return (mode & ChargingControlSupportedMode.TOGGLE) != 0;
    }

    private static boolean supportsHardwareBypass(int mode) {
        return (mode & ChargingControlSupportedMode.BYPASS) != 0;
    }

    private static boolean supportsLimit(int mode) {
        return (mode & ChargingControlSupportedMode.LIMIT) != 0;
    }

    private static boolean supportsBypass(int mode) {
        return supportsHardwareBypass(mode) || supportsToggle(mode) || supportsLimit(mode);
    }

    private int getBatteryLevel() {
        BatteryManager bm = mContext.getSystemService(BatteryManager.class);
        if (bm != null) {
            int capacity = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (capacity > 0 && capacity <= DEFAULT_STOP_PERCENT) {
                return capacity;
            }
        }
        return mBatteryLevel;
    }

    private synchronized void invalidateService() {
        IChargingControl service = mChargingControl;
        if (service != null) {
            try {
                service.asBinder().unlinkToDeath(mDeathRecipient, 0);
            } catch (Exception ignored) {
            }
        }
        mChargingControl = null;
        mSupportedMode = 0;
    }

    @Nullable
    private synchronized IChargingControl getChargingControl() {
        if (!mHalDeclared) {
            return null;
        }
        if (mChargingControl != null && mChargingControl.asBinder().isBinderAlive()) {
            return mChargingControl;
        }
        mChargingControl = null;
        mSupportedMode = 0;

        try {
            IBinder binder = ServiceManager.checkService(HEALTH_SERVICE);
            if (binder == null) {
                return null;
            }
            IChargingControl service = IChargingControl.Stub.asInterface(binder);
            if (service == null) {
                return null;
            }
            int supportedMode = service.getSupportedMode();
            if (!supportsBypass(supportedMode)) {
                return null;
            }
            try {
                binder.linkToDeath(mDeathRecipient, 0);
            } catch (RemoteException ignored) {
            }
            mChargingControl = service;
            mSupportedMode = supportedMode;
            return service;
        } catch (Exception e) {
            Log.w(TAG, "ChargingControl HAL unavailable", e);
            mChargingControl = null;
            mSupportedMode = 0;
            return null;
        }
    }
}
