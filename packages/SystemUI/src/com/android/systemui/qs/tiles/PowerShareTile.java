/*
 * Copyright (C) 2020-2025 The LineageOS Project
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

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.ServiceManager;
import android.service.quicksettings.Tile;
import android.util.Log;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.policy.BatteryController;

import com.android.internal.logging.nano.MetricsProto.MetricsEvent;

import vendor.expressiveos.powershare.IPowerShare;

import javax.inject.Inject;
import android.os.IBinder;
import android.os.RemoteException;

public class PowerShareTile extends QSTileImpl<BooleanState>
        implements BatteryController.BatteryStateChangeCallback {

    public static final String TILE_SPEC = "powershare";

    private volatile IPowerShare mPowerShare;
    private volatile boolean mPowerShareAvailable;
    private volatile int mCachedMinBattery = 0;
    private volatile int mBatteryLevel = 100;
    private final IBinder.DeathRecipient mDeathRecipient = () -> {
        synchronized (PowerShareTile.this) {
            mPowerShare = null;
            mPowerShareAvailable = false;
        }
        refreshState();
    };
    private BatteryController mBatteryController;
    private NotificationManager mNotificationManager;
    private Notification mNotification;
    private boolean mCallbackRegistered;
    private static final String CHANNEL_ID = TILE_SPEC;
    private static final int NOTIFICATION_ID = 273298;

    @Nullable
    private Icon mIcon = null;

    @Inject
    public PowerShareTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger,
            BatteryController batteryController
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mBatteryController = batteryController;
        mNotificationManager = mContext.getSystemService(NotificationManager.class);
        mPowerShare = getPowerShare();
        if (mPowerShare == null) {
            mPowerShareAvailable = false;
            return;
        }
        mPowerShareAvailable = true;

        if (mNotificationManager != null) {
            NotificationChannel notificationChannel = new NotificationChannel(CHANNEL_ID,
                    mContext.getString(R.string.quick_settings_powershare_label),
                    NotificationManager.IMPORTANCE_DEFAULT);
            mNotificationManager.createNotificationChannel(notificationChannel);
        }

        Notification.Builder builder = new Notification.Builder(mContext, CHANNEL_ID);
        builder.setContentTitle(
                mContext.getString(R.string.quick_settings_powershare_enabled_label));
        builder.setSmallIcon(R.drawable.ic_qs_powershare);
        builder.setOnlyAlertOnce(true);
        mNotification = builder.build();
        mNotification.flags |= Notification.FLAG_NO_CLEAR | Notification.FLAG_ONGOING_EVENT;
        mNotification.visibility = Notification.VISIBILITY_PUBLIC;

        if (mBatteryController != null) {
            mBatteryController.addCallback(this);
            mCallbackRegistered = true;
        }
    }

    @Override
    protected void handleDestroy() {
        if (mCallbackRegistered && mBatteryController != null) {
            mBatteryController.removeCallback(this);
            mCallbackRegistered = false;
        }
        IPowerShare service = mPowerShare;
        if (service != null) {
            try {
                service.asBinder().unlinkToDeath(mDeathRecipient, 0);
            } catch (Exception ignored) {
            }
            mPowerShare = null;
        }
        if (mNotificationManager != null) {
            mNotificationManager.cancel(NOTIFICATION_ID);
        }
        super.handleDestroy();
    }

    @Override
    public void onPowerSaveChanged(boolean isPowerSave) {
        refreshState();
    }

    @Override
    public void onBatteryLevelChanged(int level, boolean pluggedIn, boolean charging) {
        mBatteryLevel = level;
    }

    private void updatePowerShareState(IPowerShare service) {
        if (service == null) {
            return;
        }

        if (mBatteryController != null && mBatteryController.isPowerSave()) {
            try {
                service.setEnabled(false);
            } catch (Exception ex) {
                Log.w(TAG, "Failed to disable PowerShare on power save", ex);
            }
        }

        try {
            if (mNotificationManager != null) {
                if (service.isEnabled() && mNotification != null) {
                    mNotificationManager.notify(NOTIFICATION_ID, mNotification);
                } else {
                    mNotificationManager.cancel(NOTIFICATION_ID);
                }
            }
        } catch (Exception ex) {
            Log.w(TAG, "Failed to update PowerShare notification", ex);
        }
    }

    @Override
    public boolean isAvailable() {
        return mPowerShareAvailable;
    }

    @Override
    public BooleanState newTileState() {
        BooleanState state = new BooleanState();
        state.handlesLongClick = false;
        return state;
    }

    @Override
    public void handleClick(@Nullable Expandable expandable) {
        IPowerShare service = getPowerShare();
        if (service == null) {
            return;
        }
        try {
            service.setEnabled(!service.isEnabled());
            refreshState();
        } catch (Exception ex) {
            Log.w(TAG, "Failed to toggle PowerShare", ex);
            synchronized (this) {
                mPowerShare = null;
            }
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return null;
    }

    @Override
    public CharSequence getTileLabel() {
        if (!mPowerShareAvailable) {
            return mContext.getString(R.string.quick_settings_powershare_label);
        }
        if (mBatteryController != null && mBatteryController.isPowerSave()) {
            return mContext.getString(R.string.quick_settings_powershare_off_powersave_label);
        } else if (mBatteryLevel < mCachedMinBattery) {
            return mContext.getString(R.string.quick_settings_powershare_off_low_battery_label);
        }
        return mContext.getString(R.string.quick_settings_powershare_label);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        IPowerShare service = getPowerShare();
        if (service == null) {
            mPowerShareAvailable = false;
            state.state = Tile.STATE_UNAVAILABLE;
            return;
        }

        updatePowerShareState(service);

        if (mIcon == null) {
            mIcon = maybeLoadResourceIcon(R.drawable.ic_qs_powershare);
        }
        state.icon = mIcon;
        state.hasLongClickEffect = false;
        try {
            state.value = service.isEnabled();
            mCachedMinBattery = service.getMinBattery();
            mPowerShareAvailable = true;
        } catch (Exception ex) {
            state.value = false;
            Log.w(TAG, "Failed to query PowerShare state", ex);
            synchronized (this) {
                mPowerShare = null;
            }
        }
        state.label = mContext.getString(R.string.quick_settings_powershare_label);
        mBatteryLevel = getBatteryLevel();

        if ((mBatteryController != null && mBatteryController.isPowerSave())
                || mBatteryLevel < mCachedMinBattery) {
            state.state = Tile.STATE_UNAVAILABLE;
        } else if (!state.value) {
            state.state = Tile.STATE_INACTIVE;
        } else {
            state.state = Tile.STATE_ACTIVE;
        }
    }

    @Override
    public int getMetricsCategory() {
        return MetricsEvent.EXPRESSIVE_STUDIO;
    }

    @Override
    public void handleSetListening(boolean listening) {
    }

    private synchronized IPowerShare getPowerShare() {
        if (mPowerShare != null && mPowerShare.asBinder().isBinderAlive()) {
            return mPowerShare;
        }
        final String fqName = IPowerShare.DESCRIPTOR + "/default";
        try {
            IBinder binder = ServiceManager.checkService(fqName);
            if (binder == null) {
                mPowerShare = null;
                return null;
            }
            IPowerShare service = IPowerShare.Stub.asInterface(binder);
            if (service != null) {
                try {
                    binder.linkToDeath(mDeathRecipient, 0);
                } catch (RemoteException ignored) {
                }
                service.isEnabled();
                mCachedMinBattery = service.getMinBattery();
                mPowerShare = service;
                mPowerShareAvailable = true;
            }
            return mPowerShare;
        } catch (Exception e) {
            Log.w(TAG, "PowerShare service unavailable", e);
            mPowerShare = null;
            mPowerShareAvailable = false;
            return null;
        }
    }

    private int getMinBatteryLevel() {
        if (mPowerShare == null) {
            return 0;
        }
        try {
            return mPowerShare.getMinBattery();
        } catch (Exception ex) {
            ex.printStackTrace();
        }

        return 0;
    }

    private int getBatteryLevel() {
        BatteryManager bm = mContext.getSystemService(BatteryManager.class);
        if (bm == null) {
            return 0;
        }
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    }
}
