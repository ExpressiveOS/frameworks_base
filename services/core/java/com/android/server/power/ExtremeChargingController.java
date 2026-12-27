/*
 * Copyright (C) 2026 ExpressiveOS
 *
 * Licensed under the Apache License, Version 2.0 (the License);
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an AS IS BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.power;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;

import com.android.internal.annotations.GuardedBy;

import java.io.PrintWriter;

/**
 * ExtremeChargingController manages Google Pixel "Extreme Charging" ("Bodega") mode.
 *
 * It acts as an observer and power HAL client for the Pixel Power HAL extension interface
 * (google.hardware.power.extension.pixel.IPowerExt).
 *
 * On devices where the HAL extension supports the "BODEGA" mode hint (Pixel 11 series:
 * kodiak, grizzly, cubs, yogi), activating Bodega relaxes charging thermal throttle
 * ceilings and engages battery priority charging (/sys/class/power_supply/battery/priority_charging_enable).
 *
 * When the battery reaches 100%, becomes FULL, or is disconnected from power, the controller
 * automatically deactivates Bodega mode and updates Settings.Global state.
 *
 * Threading / locking discipline:
 * - {@code init()}, {@code onBatteryValuesChanged()}, and {@code mSettingObserver} run on
 *   {@code mHandler} outside {@code BatteryService.mLock}.
 * - {@code mLock} guards only in-memory state fields and the cached extension binder reference;
 *   all Settings and Binder I/O run strictly unlocked.
 * - {@code google.hardware.power.extension.pixel.IPowerExt} is a vendor Pixel HAL extension not
 *   defined in AOSP {@code frameworks/base} / {@code services.core} Soong targets, so raw Binder
 *   transactions are used to preserve device-agnostic platform compilation.
 */
public class ExtremeChargingController {
    private static final String TAG = "ExtremeChargingController";

    public static final String SETTING_BODEGA_ENABLED = "bodega_enabled";
    public static final String SETTING_BODEGA_ELIGIBLE = "bodega_eligible";
    public static final String SETTING_BODEGA_SUPPORTED = "bodega_supported";
    public static final String SETTING_BODEGA_TIMESTAMP_MS = "bodega_enabled_timestamp_ms";

    private static final String POWER_HAL_SERVICE = "android.hardware.power.IPower/default";
    // google.hardware.power.extension.pixel.IPowerExt is not compiled into services.core;
    // keep raw AIDL interface descriptor + transaction codes for clean Soong builds.
    private static final String POWER_EXT_DESCRIPTOR = "google.hardware.power.extension.pixel.IPowerExt";
    private static final int TRANSACTION_SET_MODE = IBinder.FIRST_CALL_TRANSACTION; // 1
    private static final int TRANSACTION_IS_MODE_SUPPORTED = IBinder.FIRST_CALL_TRANSACTION + 1; // 2
    private static final String MODE_BODEGA = "BODEGA";
    // Highest battery level Bodega may be turned on at; once on it runs until full or unplugged.
    // The QS tile offers it only while bodega_eligible is set, which is worked out from this.
    private static final int BODEGA_MAX_LEVEL = 50;

    private final Context mContext;
    private final Handler mHandler;
    private final ContentResolver mResolver;
    private final Object mLock = new Object();

    @GuardedBy("mLock")
    private IBinder mPowerExt;
    @GuardedBy("mLock")
    private boolean mSupported = false;
    @GuardedBy("mLock")
    private boolean mInitialized = false;

    @GuardedBy("mLock")
    private boolean mEnabled = false;
    @GuardedBy("mLock")
    private boolean mEligible = false;
    @GuardedBy("mLock")
    private int mLastPlugType = 0;
    @GuardedBy("mLock")
    private int mLastLevel = -1;
    @GuardedBy("mLock")
    private int mLastStatus = BatteryManager.BATTERY_STATUS_UNKNOWN;
    @GuardedBy("mLock")
    private int mLastChargingState = 0;

    private final ContentObserver mSettingObserver;

    public ExtremeChargingController(Context context, Handler handler) {
        mContext = context;
        mHandler = handler;
        mResolver = context.getContentResolver();

        mSettingObserver = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                handleSettingChanged();
            }
        };
    }

    public void init() {
        synchronized (mLock) {
            if (mInitialized) {
                return;
            }
            mInitialized = true;
        }

        final boolean supported = queryModeSupported(MODE_BODEGA);
        synchronized (mLock) {
            mSupported = supported;
            mEnabled = false;
            mEligible = false;
        }

        Settings.Global.putInt(mResolver, SETTING_BODEGA_SUPPORTED, supported ? 1 : 0);

        if (!supported) {
            Slog.i(TAG, "Extreme Charging mode (Bodega) is not supported on this platform");
            Settings.Global.putInt(mResolver, SETTING_BODEGA_ELIGIBLE, 0);
            Settings.Global.putInt(mResolver, SETTING_BODEGA_ENABLED, 0);
            Settings.Global.putString(mResolver, SETTING_BODEGA_TIMESTAMP_MS, "0");
            return;
        }

        Slog.i(TAG, "Extreme Charging mode (Bodega) supported. Initializing state...");
        // Ensure HAL and settings start in clean disabled state.
        setHalMode(MODE_BODEGA, false);
        Settings.Global.putInt(mResolver, SETTING_BODEGA_ELIGIBLE, 0);
        Settings.Global.putInt(mResolver, SETTING_BODEGA_ENABLED, 0);
        Settings.Global.putString(mResolver, SETTING_BODEGA_TIMESTAMP_MS, "0");

        mResolver.registerContentObserver(
                Settings.Global.getUriFor(SETTING_BODEGA_ENABLED),
                false,
                mSettingObserver,
                UserHandle.USER_ALL);
    }

    public boolean isSupported() {
        synchronized (mLock) {
            return mSupported;
        }
    }

    public void onBatteryValuesChanged(int plugType, int level, int status, int chargingState) {
        final boolean plugged = (plugType != 0);
        final boolean full = (status == BatteryManager.BATTERY_STATUS_FULL || level >= 100);
        final boolean chargeLimitReached = (chargingState == 4 && level >= 80);
        final boolean eligible = computeEligible(plugged, level, full, chargeLimitReached);

        final boolean shouldDisable;
        final boolean eligibilityChanged;
        synchronized (mLock) {
            if (!mSupported) {
                return;
            }

            mLastPlugType = plugType;
            mLastLevel = level;
            mLastStatus = status;
            mLastChargingState = chargingState;

            shouldDisable = mEnabled && (!plugged || full || chargeLimitReached);
            if (shouldDisable) {
                mEnabled = false;
            }

            eligibilityChanged = (eligible != mEligible);
            if (eligibilityChanged) {
                mEligible = eligible;
            }
        }

        if (shouldDisable) {
            Slog.i(TAG, "Extreme Charging auto-deactivated: plugged=" + plugged
                    + ", level=" + level + ", status=" + status + ", chargingState=" + chargingState);
            applyEnabledStateUnlocked(false);
        }

        if (eligibilityChanged) {
            Settings.Global.putInt(mResolver, SETTING_BODEGA_ELIGIBLE, eligible ? 1 : 0);
        }
    }

    private void handleSettingChanged() {
        synchronized (mLock) {
            if (!mSupported) {
                return;
            }
        }

        final int settingVal = Settings.Global.getInt(mResolver, SETTING_BODEGA_ENABLED, 0);
        final boolean requestedEnable = (settingVal == 1);

        final boolean rejectEnable;
        final boolean eligibilityChanged;
        final boolean newEligible;
        final boolean logPlugged;
        final int logLevel;
        final int logStatus;

        synchronized (mLock) {
            if (!mSupported || requestedEnable == mEnabled) {
                return;
            }

            logPlugged = (mLastPlugType != 0);
            logLevel = mLastLevel;
            logStatus = mLastStatus;
            final boolean full =
                    (mLastStatus == BatteryManager.BATTERY_STATUS_FULL || mLastLevel >= 100);
            final boolean chargeLimitReached = (mLastChargingState == 4 && mLastLevel >= 80);
            newEligible = computeEligible(logPlugged, mLastLevel, full, chargeLimitReached);

            if (requestedEnable && !newEligible) {
                rejectEnable = true;
                eligibilityChanged = false;
            } else {
                rejectEnable = false;
                mEnabled = requestedEnable;
                eligibilityChanged = (newEligible != mEligible);
                if (eligibilityChanged) {
                    mEligible = newEligible;
                }
            }
        }

        if (rejectEnable) {
            Slog.w(TAG, "Cannot activate Extreme Charging: device is not eligible (plugged="
                    + logPlugged + ", level=" + logLevel + ", status=" + logStatus + ")");
            Settings.Global.putInt(mResolver, SETTING_BODEGA_ENABLED, 0);
            return;
        }

        applyEnabledStateUnlocked(requestedEnable);
        if (eligibilityChanged) {
            Settings.Global.putInt(mResolver, SETTING_BODEGA_ELIGIBLE, newEligible ? 1 : 0);
        }
    }

    private static boolean computeEligible(
            boolean plugged, int level, boolean full, boolean chargeLimitReached) {
        return plugged && (level <= BODEGA_MAX_LEVEL) && !full && !chargeLimitReached;
    }

    private void applyEnabledStateUnlocked(boolean enable) {
        setHalMode(MODE_BODEGA, enable);
        Settings.Global.putInt(mResolver, SETTING_BODEGA_ENABLED, enable ? 1 : 0);
        Settings.Global.putString(mResolver, SETTING_BODEGA_TIMESTAMP_MS,
                enable ? String.valueOf(System.currentTimeMillis()) : "0");
        Slog.i(TAG, "Extreme Charging mode (Bodega) " + (enable ? "ACTIVATED" : "DEACTIVATED"));
    }

    private IBinder getExtension() {
        final IBinder cached;
        synchronized (mLock) {
            cached = mPowerExt;
        }
        if (cached != null && cached.isBinderAlive() && cached.pingBinder()) {
            return cached;
        }
        if (cached != null) {
            clearExtensionIfMatching(cached);
        }

        final IBinder powerService = ServiceManager.checkService(POWER_HAL_SERVICE);
        if (powerService == null) {
            Slog.w(TAG, "Power HAL service not found: " + POWER_HAL_SERVICE);
            return null;
        }

        try {
            // getExtension() returns a fresh proxy that is not marked for blocking calls.
            final IBinder rawExt = powerService.getExtension();
            if (rawExt == null) {
                return null;
            }
            final IBinder ext = Binder.allowBlocking(rawExt);
            ext.linkToDeath(() -> {
                Slog.w(TAG, "Power HAL extension binder died, clearing reference");
                clearExtensionIfMatching(ext);
            }, 0);
            synchronized (mLock) {
                mPowerExt = ext;
            }
            return ext;
        } catch (RemoteException e) {
            Slog.e(TAG, "Failed to get power extension binder", e);
            return null;
        }
    }

    private void clearExtensionIfMatching(IBinder ext) {
        synchronized (mLock) {
            if (mPowerExt == ext) {
                mPowerExt = null;
            }
        }
    }

    private boolean queryModeSupported(String mode) {
        final IBinder ext = getExtension();
        if (ext == null) {
            return false;
        }
        final Parcel data = Parcel.obtain();
        final Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(POWER_EXT_DESCRIPTOR);
            data.writeString(mode);
            ext.transact(TRANSACTION_IS_MODE_SUPPORTED, data, reply, 0);
            reply.readException();
            return reply.readBoolean();
        } catch (RemoteException e) {
            clearExtensionIfMatching(ext);
            Slog.e(TAG, "Failed to query mode support for " + mode, e);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void setHalMode(String mode, boolean enabled) {
        final IBinder ext = getExtension();
        if (ext == null) {
            Slog.w(TAG, "Cannot set mode " + mode + ": Power HAL extension unavailable");
            return;
        }
        final Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(POWER_EXT_DESCRIPTOR);
            data.writeString(mode);
            data.writeBoolean(enabled);
            ext.transact(TRANSACTION_SET_MODE, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) {
            clearExtensionIfMatching(ext);
            Slog.e(TAG, "Failed to send setMode transaction for " + mode, e);
        } finally {
            data.recycle();
        }
    }

    public void dump(PrintWriter pw) {
        final boolean supported;
        final boolean enabled;
        final boolean eligible;
        final int lastPlugType;
        final int lastLevel;
        final int lastStatus;
        final int lastChargingState;
        synchronized (mLock) {
            supported = mSupported;
            enabled = mEnabled;
            eligible = mEligible;
            lastPlugType = mLastPlugType;
            lastLevel = mLastLevel;
            lastStatus = mLastStatus;
            lastChargingState = mLastChargingState;
        }
        pw.println("Extreme Charging (Bodega) State:");
        pw.println("  Supported: " + supported);
        pw.println("  Enabled: " + enabled);
        pw.println("  Eligible: " + eligible);
        pw.println("  Last Plugged: " + (lastPlugType != 0));
        pw.println("  Last Level: " + lastLevel);
        pw.println("  Last Status: " + lastStatus);
        pw.println("  Last ChargingState: " + lastChargingState);
    }
}
