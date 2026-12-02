/*
 * Copyright (C) 2023-2024 The Nameless-AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server;

import static android.os.Process.THREAD_PRIORITY_DEFAULT;
import static android.provider.Settings.System.EXTREME_REFRESH_RATE;
import static android.provider.Settings.System.REFRESH_RATE_CONFIG_CUSTOM;
import static android.content.Context.REFRESH_RATE_MANAGER_SERVICE;

import android.Manifest;
import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.Slog;

import com.android.internal.util.DumpUtils;
import com.android.internal.util.expressiveos.DisplayRefreshRateHelper;
import com.android.server.ServiceThread;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayList;

import org.expressiveos.display.IRefreshRateListener;
import org.expressiveos.display.IRefreshRateManagerService;
import com.android.server.ExpressiveSystemExService;

public final class DisplayRefreshRateController {

    private static final String TAG = "DisplayRefreshRateController";
    private static final boolean DEBUG = false;

    private final Handler mHandler;
    private final ServiceThread mServiceThread;

    private final Object mConfigLock = new Object();
    private final Object mListenerLock = new Object();

    private ExpressiveSystemExService mSystemExService;

    private static class InstanceHolder {
        private static DisplayRefreshRateController INSTANCE = new DisplayRefreshRateController();
    }

    public static DisplayRefreshRateController getInstance() {
        return InstanceHolder.INSTANCE;
    }

    private final class RefreshRateListener {
        final IRefreshRateListener mListener;
        final IBinder.DeathRecipient mDeathRecipient;

        RefreshRateListener(IRefreshRateListener listener,
                IBinder.DeathRecipient deathRecipient) {
            mListener = listener;
            mDeathRecipient = deathRecipient;
        }
    }

    private final ArrayList<RefreshRateListener> mListeners = new ArrayList<>();
    private final ArrayMap<String, Integer> mAppRefreshRateConfigMap = new ArrayMap<>();

    private int mRequestedRefreshRate = -1;
    private int mRequestedMemcRefreshRate = -1;

    private boolean mExtremeMode = false;

    private DisplayRefreshRateHelper mHelper;

    private final class RefreshRateManagerService extends IRefreshRateManagerService.Stub {
        private void enforceWritePermission(String method) {
            if (mSystemExService == null) {
                throw new SecurityException("DisplayRefreshRateController not initialized");
            }
            mSystemExService.getContext().enforceCallingOrSelfPermission(
                    Manifest.permission.WRITE_SECURE_SETTINGS, method);
        }

        @Override
        public void requestMemcRefreshRate(int refreshRate) {
            enforceWritePermission("requestMemcRefreshRate");
            synchronized (mConfigLock) {
                if (mRequestedMemcRefreshRate != refreshRate) {
                    logD("requestMemcRefreshRate, refreshRate: " + refreshRate);
                    mRequestedMemcRefreshRate = refreshRate;
                    mHandler.post(() -> notifyMemcRefreshRateChanged());
                }
            }
        }

        @Override
        public void clearRequestedMemcRefreshRate() {
            enforceWritePermission("clearRequestedMemcRefreshRate");
            synchronized (mConfigLock) {
                if (mRequestedMemcRefreshRate > 0) {
                    logD("clearRequestedMemcRefreshRate");
                    mRequestedMemcRefreshRate = -1;
                    mHandler.post(() -> notifyMemcRefreshRateChanged());
                }
            }
        }

        @Override
        public int getRefreshRateForPackage(String packageName) {
            if (TextUtils.isEmpty(packageName)) return -1;
            synchronized (mConfigLock) {
                return mAppRefreshRateConfigMap.getOrDefault(packageName, -1);
            }
        }

        @Override
        public void setRefreshRateForPackage(String packageName, int refreshRate) {
            enforceWritePermission("setRefreshRateForPackage");
            if (TextUtils.isEmpty(packageName)) return;
            synchronized (mConfigLock) {
                if (refreshRate > 0) {
                    logD("setRefreshRateForPackage, packageName: "
                            + packageName + ", refreshRate: " + refreshRate);
                    mAppRefreshRateConfigMap.put(packageName, refreshRate);
                } else if (mAppRefreshRateConfigMap.containsKey(packageName)) {
                    logD("unsetRefreshRateForPackage, packageName: " + packageName);
                    mAppRefreshRateConfigMap.remove(packageName);
                }
                mHandler.post(() -> {
                    synchronized (mConfigLock) {
                        saveConfigIntoSettingsLocked();
                        updateRefreshRateLocked(mSystemExService.getTopFullscreenPackage());
                    }
                });
            }
        }

        @Override
        public void unsetRefreshRateForPackage(String packageName) {
            enforceWritePermission("unsetRefreshRateForPackage");
            if (TextUtils.isEmpty(packageName)) return;
            synchronized (mConfigLock) {
                if (mAppRefreshRateConfigMap.containsKey(packageName)) {
                    logD("unsetRefreshRateForPackage, packageName: " + packageName);
                    mAppRefreshRateConfigMap.remove(packageName);
                    mHandler.post(() -> {
                        synchronized (mConfigLock) {
                            saveConfigIntoSettingsLocked();
                            updateRefreshRateLocked(mSystemExService.getTopFullscreenPackage());
                        }
                    });
                }
            }
        }

        @Override
        public void setExtremeRefreshRateEnabled(boolean enabled) {
            enforceWritePermission("setExtremeRefreshRateEnabled");
            final long ident = Binder.clearCallingIdentity();
            try {
                synchronized (mConfigLock) {
                    if (mExtremeMode != enabled) {
                        logD("setExtremeRefreshRateEnabled, enabled: " + enabled);
                        Settings.System.putIntForUser(mSystemExService.getContentResolver(),
                                EXTREME_REFRESH_RATE, enabled ? 1 : 0, UserHandle.USER_CURRENT);
                        mExtremeMode = enabled;
                        mHandler.post(() -> {
                            synchronized (mConfigLock) {
                                if (enabled) {
                                    mRequestedRefreshRate = getMaxAllowedRefreshRate();
                                    notifyRefreshRateChanged();
                                } else {
                                    updateRefreshRateLocked(
                                            mSystemExService.getTopFullscreenPackage());
                                }
                            }
                        });
                    }
                }
            } finally {
                Binder.restoreCallingIdentity(ident);
            }
        }

        @Override
        public int getRequestedRefreshRate() {
            synchronized (mConfigLock) {
                logD("getRequestedRefreshRate, refreshRate: " + mRequestedRefreshRate);
                return mRequestedRefreshRate;
            }
        }

        @Override
        public int getRequestedMemcRefreshRate() {
            synchronized (mConfigLock) {
                logD("getRequestedMemcRefreshRate, refreshRate: " + mRequestedMemcRefreshRate);
                return mRequestedMemcRefreshRate;
            }
        }

        @Override
        public boolean registerRefreshRateListener(IRefreshRateListener listener) {
            final IBinder listenerBinder = listener.asBinder();
            IBinder.DeathRecipient dr = new IBinder.DeathRecipient() {
                @Override
                public void binderDied() {
                    synchronized (mListenerLock) {
                        for (int i = 0; i < mListeners.size(); i++) {
                            if (listenerBinder == mListeners.get(i).mListener.asBinder()) {
                                RefreshRateListener removed = mListeners.remove(i);
                                IBinder binder = removed.mListener.asBinder();
                                if (binder != null) {
                                    binder.unlinkToDeath(this, 0);
                                }
                                i--;
                            }
                        }
                    }
                }
            };

            synchronized (mListenerLock) {
                try {
                    listener.asBinder().linkToDeath(dr, 0);
                    mListeners.add(new RefreshRateListener(listener, dr));
                    mHandler.post(() -> {
                        synchronized (mConfigLock) {
                            notifyRefreshRateChanged(listener);
                            notifyMemcRefreshRateChanged(listener);
                        }
                    });
                } catch (RemoteException e) {
                    // Client died, no cleanup needed.
                    return false;
                }
                return true;
            }
        }

        @Override
        public boolean unregisterRefreshRateListener(IRefreshRateListener listener) {
            boolean found = false;
            final IBinder listenerBinder = listener.asBinder();
            synchronized (mListenerLock) {
                for (int i = 0; i < mListeners.size(); i++) {
                    RefreshRateListener refreshRateListener = mListeners.get(i);
                    if (listenerBinder == refreshRateListener.mListener.asBinder()) {
                        found = true;
                        RefreshRateListener removed = mListeners.remove(i);
                        IBinder binder = removed.mListener.asBinder();
                        if (binder != null) {
                            binder.unlinkToDeath(removed.mDeathRecipient, 0);
                        }
                        i--;
                    }
                }
            }
            return found;
        }

        @Override
        protected void dump(FileDescriptor fd, PrintWriter pw, String[] args) {
            if (mSystemExService == null
                    || !DumpUtils.checkDumpPermission(mSystemExService.getContext(), TAG, pw)) {
                return;
            }
            DisplayRefreshRateController.this.dump(pw);
        }
    }

    private DisplayRefreshRateController() {
        mServiceThread = new ServiceThread(TAG, THREAD_PRIORITY_DEFAULT, false);
        mServiceThread.start();
        mHandler = new Handler(mServiceThread.getLooper());
    }

    public void initSystemExService(ExpressiveSystemExService service) {
        mSystemExService = service;
        mSystemExService.publishBinderService(REFRESH_RATE_MANAGER_SERVICE, new RefreshRateManagerService());
    }

    public void onBootCompleted() {
        mHandler.post(() -> {
            synchronized (mConfigLock) {
                logD("onBootCompleted");
                mHelper = DisplayRefreshRateHelper.getInstance(mSystemExService.getContext());
                parseSettingsIntoMapLocked(UserHandle.USER_CURRENT);
                mExtremeMode = Settings.System.getIntForUser(mSystemExService.getContentResolver(),
                        EXTREME_REFRESH_RATE, 0, UserHandle.USER_CURRENT) != 0;
                if (mExtremeMode) {
                    mRequestedRefreshRate = getMaxAllowedRefreshRate();
                    notifyRefreshRateChanged();
                }
            }
        });
    }

    public void onUserSwitching(int newUserId) {
        mHandler.post(() -> {
            synchronized (mConfigLock) {
                logD("onUserSwitching, newUserId: " + newUserId);
                parseSettingsIntoMapLocked(newUserId);

                mExtremeMode = Settings.System.getIntForUser(mSystemExService.getContentResolver(),
                        EXTREME_REFRESH_RATE, 0, newUserId) != 0;
                if (mExtremeMode) {
                    mRequestedRefreshRate = getMaxAllowedRefreshRate();
                    notifyRefreshRateChanged();
                } else {
                    updateRefreshRateLocked(mSystemExService.getTopFullscreenPackage());
                }
            }
        });
    }

    public void onPackageRemoved(String packageName) {
        mHandler.post(() -> {
            synchronized (mConfigLock) {
                logD("onPackageRemoved, packageName: " + packageName);
                if (mAppRefreshRateConfigMap.containsKey(packageName)) {
                    logD("unsetRefreshRateForPackage, packageName: " + packageName);
                    mAppRefreshRateConfigMap.remove(packageName);
                    saveConfigIntoSettingsLocked();
                    updateRefreshRateLocked(mSystemExService.getTopFullscreenPackage());
                }
            }
        });
    }

    public void onScreenOff() {
        mHandler.post(() -> {
            synchronized (mConfigLock) {
                if (mRequestedRefreshRate != -1) {
                    logD("onScreenOff, restore refresh rate");
                    mRequestedRefreshRate = -1;
                    notifyRefreshRateChanged();
                }
            }
        });
    }

    public void onScreenOn() {
        mHandler.post(() -> {
            synchronized (mConfigLock) {
                if (mExtremeMode) {
                    logD("onScreenOn, set refresh rate to highest");
                    mRequestedRefreshRate = getMaxAllowedRefreshRate();
                    notifyRefreshRateChanged();
                }
            }
        });
    }

    public void onTopFullscreenPackageChanged(String packageName) {
        mHandler.post(() -> {
            synchronized (mConfigLock) {
                updateRefreshRateLocked(packageName);
            }
        });
    }

    private void updateRefreshRateLocked(String packageName) {
        if (mExtremeMode) {
            logD("Skip update refresh rate due to in extreme mode");
        } else if (mAppRefreshRateConfigMap.containsKey(packageName)) {
            mRequestedRefreshRate = mAppRefreshRateConfigMap.get(packageName);
            notifyRefreshRateChanged();
            logD("Requested refresh rate " + mRequestedRefreshRate + " for package: " + packageName);
        } else if (mRequestedRefreshRate > 0) {
            mRequestedRefreshRate = -1;
            notifyRefreshRateChanged();
            logD("Restore refresh rate");
        }
    }

    private void notifyRefreshRateChanged() {
        synchronized (mListenerLock) {
            logD("notifyRefreshRateChanged, refreshRate: " + mRequestedRefreshRate);
            for (RefreshRateListener listener : mListeners) {
                notifyRefreshRateChanged(listener.mListener);
            }
        }
    }

    private void notifyRefreshRateChanged(IRefreshRateListener listener) {
        try {
            listener.onRequestedRefreshRate(mRequestedRefreshRate);
        } catch (RemoteException | RuntimeException e) {
            logE("Failed to notify refresh rate changed");
        }
    }

    private void notifyMemcRefreshRateChanged() {
        synchronized (mListenerLock) {
            logD("notifyMemcRefreshRateChanged, refreshRate: " + mRequestedMemcRefreshRate);
            for (RefreshRateListener listener : mListeners) {
                notifyMemcRefreshRateChanged(listener.mListener);
            }
        }
    }

    private void notifyMemcRefreshRateChanged(IRefreshRateListener listener) {
        try {
            listener.onRequestedMemcRefreshRate(mRequestedMemcRefreshRate);
        } catch (RemoteException | RuntimeException e) {
            logE("Failed to notify memc refresh rate changed");
        }
    }

    private int getMaxAllowedRefreshRate() {
        if (mHelper == null) {
            // Set in onBootCompleted.
            return -1;
        }
        final ArrayList<Integer> supportedList = mHelper.getSupportedRefreshRateList();
        if (supportedList.size() > 0) {
            return supportedList.get(supportedList.size() - 1);
        }
        return -1;
    }

    private void parseSettingsIntoMapLocked(int userId) {
        mAppRefreshRateConfigMap.clear();
        final String settings = Settings.System.getStringForUser(mSystemExService.getContentResolver(),
                REFRESH_RATE_CONFIG_CUSTOM, userId);
        if (TextUtils.isEmpty(settings)) {
            return;
        }
        final String[] configs = settings.split(";");
        for (String config : configs) {
            final String[] splited = config.split(",");
            if (splited.length != 2) {
                continue;
            }
            int refreshRate = -1;
            try {
                refreshRate = Integer.parseInt(splited[1]);
            } catch (NumberFormatException e) {}
            if (mHelper == null && mSystemExService != null) {
                mHelper = DisplayRefreshRateHelper.getInstance(mSystemExService.getContext());
            }
            if (mHelper != null && mHelper.isRefreshRateValid(refreshRate)) {
                mAppRefreshRateConfigMap.put(splited[0], refreshRate);
                logD("parseSettingsIntoMapLocked, added packageName: "
                        + splited[0] + ", refreshRate: " + refreshRate);
            }
        }
    }

    private void saveConfigIntoSettingsLocked() {
        StringBuilder sb = new StringBuilder();
        for (String app : mAppRefreshRateConfigMap.keySet()) {
            sb.append(app).append(",");
            sb.append(String.valueOf(mAppRefreshRateConfigMap.get(app))).append(";");
        }
        Settings.System.putStringForUser(mSystemExService.getContentResolver(),
                REFRESH_RATE_CONFIG_CUSTOM, sb.toString(), UserHandle.USER_CURRENT);
        logD("saveConfigIntoSettingsLocked, config: " + sb.toString());
    }

    private static void logD(String msg) {
        if (DEBUG) Slog.d(TAG, msg);
    }

    public void dump(PrintWriter pw) {
        pw.println("DisplayRefreshRateController:");
        synchronized (mConfigLock) {
            pw.println("  mExtremeMode=" + mExtremeMode);
            pw.println("  mRequestedRefreshRate=" + mRequestedRefreshRate);
            pw.println("  mRequestedMemcRefreshRate=" + mRequestedMemcRefreshRate);
            pw.println("  maxAllowedRefreshRate=" + getMaxAllowedRefreshRate());
            if (mHelper != null) {
                pw.println("  supportedRefreshRates=" + mHelper.getSupportedRefreshRateList());
                pw.println("  minimumRefreshRate=" + mHelper.getMinimumRefreshRate());
                pw.println("  peakRefreshRate=" + mHelper.getPeakRefreshRate());
            } else {
                pw.println("  mHelper=null");
            }
            pw.println("  mAppRefreshRateConfigMap (" + mAppRefreshRateConfigMap.size() + "):");
            for (int i = 0; i < mAppRefreshRateConfigMap.size(); i++) {
                pw.println("    " + mAppRefreshRateConfigMap.keyAt(i)
                        + " -> " + mAppRefreshRateConfigMap.valueAt(i) + " Hz");
            }
        }
        synchronized (mListenerLock) {
            pw.println("  mListeners=" + mListeners.size());
        }
    }

    private static void logE(String msg) {
        Slog.e(TAG, msg);
    }
}
