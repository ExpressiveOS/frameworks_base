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

import android.content.Intent;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.ServiceManager;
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
 * <p>Uses non-blocking {@link ServiceManager#isDeclared(String)} and
 * {@link ServiceManager#checkService(String)} lookups so {@link #isAvailable()} returns
 * {@code false} cleanly on devices that do not ship the {@code eos_health} HAL.
 *
 * <p>Adapted from LineageOS {@code ChargingControlController} / {@code Limit} HAL patterns.
 */
public class BypassChargingTile extends QSTileImpl<BooleanState>
        implements BatteryController.BatteryStateChangeCallback {

    public static final String TILE_SPEC = "bypass_charging";

    private static final String HEALTH_SERVICE = IChargingControl.DESCRIPTOR + "/default";
    private static final int DEFAULT_CHARGE_LIMIT = 100;
    private static final int LIMIT_RECHARGE_MARGIN = 5;

    private final BatteryController mBatteryController;
    private final Icon mIcon = ResourceIcon.get(R.drawable.ic_qs_bypass_charging);

    private volatile IChargingControl mChargingControl;
    private volatile int mSupportedMode;
    private volatile boolean mAvailable;
    private volatile int mBatteryLevel = DEFAULT_CHARGE_LIMIT;
    private volatile boolean mPluggedIn;

    private boolean mLimitBypassActive;
    private int mSavedMaxLimit = DEFAULT_CHARGE_LIMIT;
    private int mSavedMinLimit = 0;

    private final IBinder.DeathRecipient mDeathRecipient = () -> {
        synchronized (BypassChargingTile.this) {
            mChargingControl = null;
            mSupportedMode = 0;
            mAvailable = false;
            mLimitBypassActive = false;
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
        mChargingControl = getChargingControl();
        if (mBatteryController != null) {
            mBatteryController.observe(getLifecycle(), this);
        }
    }

    @Override
    protected void handleDestroy() {
        synchronized (this) {
            IChargingControl service = mChargingControl;
            if (service != null) {
                try {
                    service.asBinder().unlinkToDeath(mDeathRecipient, 0);
                } catch (Exception ignored) {
                }
                mChargingControl = null;
            }
            mSupportedMode = 0;
            mAvailable = false;
        }
        super.handleDestroy();
    }

    @Override
    public boolean isAvailable() {
        if (!mAvailable) {
            getChargingControl();
        }
        return mAvailable;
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
        if (listening) {
            refreshState();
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
        IChargingControl service = getChargingControl();
        if (service == null) {
            refreshState();
            return;
        }

        try {
            boolean currentlyBypassed = isBypassActive(service);
            if (!currentlyBypassed && !isPluggedIn()) {
                refreshState();
                return;
            }
            setBypassEnabled(service, !currentlyBypassed);
            refreshState();
        } catch (Exception e) {
            Log.w(TAG, "Failed to toggle bypass charging", e);
            invalidateService();
            refreshState();
        }
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        IChargingControl service = getChargingControl();
        state.icon = mIcon;
        state.label = mContext.getString(R.string.quick_settings_bypass_charging_label);
        state.hasLongClickEffect = true;

        if (service == null) {
            state.value = false;
            state.state = Tile.STATE_UNAVAILABLE;
            state.secondaryLabel = null;
            state.contentDescription = state.label;
            return;
        }

        boolean bypassActive;
        try {
            bypassActive = isBypassActive(service);
        } catch (Exception e) {
            Log.w(TAG, "Failed to query bypass charging state", e);
            invalidateService();
            state.value = false;
            state.state = Tile.STATE_UNAVAILABLE;
            state.secondaryLabel = null;
            state.contentDescription = state.label;
            return;
        }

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

    private boolean isPluggedIn() {
        return mBatteryController != null ? mBatteryController.isPluggedIn() : mPluggedIn;
    }

    private boolean supportsToggleBypass() {
        return (mSupportedMode & ChargingControlSupportedMode.TOGGLE) != 0
                && (mSupportedMode & ChargingControlSupportedMode.BYPASS) != 0;
    }

    private boolean supportsLimitMode() {
        return (mSupportedMode & ChargingControlSupportedMode.LIMIT) != 0;
    }

    private synchronized boolean isBypassActive(IChargingControl service) throws RemoteException {
        if (supportsToggleBypass()) {
            return !service.getChargingEnabled();
        }
        if (supportsLimitMode()) {
            ChargingLimitInfo info = service.getChargingLimit();
            if (mLimitBypassActive && (info == null || info.max <= 0 || info.max >= DEFAULT_CHARGE_LIMIT)) {
                mLimitBypassActive = false;
            }
            return mLimitBypassActive;
        }
        return false;
    }

    private synchronized void setBypassEnabled(IChargingControl service, boolean enable)
            throws RemoteException {
        if (supportsToggleBypass()) {
            service.setChargingEnabled(!enable);
            return;
        }
        if (supportsLimitMode()) {
            if (enable) {
                ChargingLimitInfo current = service.getChargingLimit();
                if (current != null && current.max > 0 && current.max < DEFAULT_CHARGE_LIMIT) {
                    mSavedMaxLimit = current.max;
                    mSavedMinLimit = Math.max(0, current.min);
                } else {
                    mSavedMaxLimit = DEFAULT_CHARGE_LIMIT;
                    mSavedMinLimit = 0;
                }

                int level = getBatteryLevel();
                int targetMax = Math.max(1, Math.min(DEFAULT_CHARGE_LIMIT - 1, level));
                int margin = (mSupportedMode & ChargingControlSupportedMode.BYPASS) != 0
                        ? 1
                        : LIMIT_RECHARGE_MARGIN;
                ChargingLimitInfo limit = new ChargingLimitInfo();
                limit.max = targetMax;
                limit.min = Math.max(0, targetMax - margin);
                service.setChargingLimit(limit);
                mLimitBypassActive = true;
            } else {
                ChargingLimitInfo restore = new ChargingLimitInfo();
                restore.max = mSavedMaxLimit;
                restore.min = mSavedMaxLimit >= DEFAULT_CHARGE_LIMIT ? 0 : mSavedMinLimit;
                service.setChargingLimit(restore);
                mLimitBypassActive = false;
                mSavedMaxLimit = DEFAULT_CHARGE_LIMIT;
                mSavedMinLimit = 0;
            }
        }
    }

    private int getBatteryLevel() {
        BatteryManager bm = mContext.getSystemService(BatteryManager.class);
        if (bm != null) {
            int capacity = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (capacity > 0 && capacity <= DEFAULT_CHARGE_LIMIT) {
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
        mAvailable = false;
        mLimitBypassActive = false;
    }

    @Nullable
    private synchronized IChargingControl getChargingControl() {
        if (mChargingControl != null && mChargingControl.asBinder().isBinderAlive()) {
            return mChargingControl;
        }
        mChargingControl = null;
        mSupportedMode = 0;
        mAvailable = false;

        if (!ServiceManager.isDeclared(HEALTH_SERVICE)) {
            return null;
        }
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
            boolean toggleBypass =
                    (supportedMode & ChargingControlSupportedMode.TOGGLE) != 0
                            && (supportedMode & ChargingControlSupportedMode.BYPASS) != 0;
            boolean limitMode =
                    (supportedMode & ChargingControlSupportedMode.LIMIT) != 0;
            if (!toggleBypass && !limitMode) {
                return null;
            }
            try {
                binder.linkToDeath(mDeathRecipient, 0);
            } catch (RemoteException ignored) {
            }
            mChargingControl = service;
            mSupportedMode = supportedMode;
            mAvailable = true;
            return service;
        } catch (Exception e) {
            Log.w(TAG, "ChargingControl HAL unavailable", e);
            mChargingControl = null;
            mSupportedMode = 0;
            mAvailable = false;
            return null;
        }
    }
}
