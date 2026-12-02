/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.cutoutprogress;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.PowerManager;
import android.util.Log;
import android.view.WindowManager;

import androidx.annotation.NonNull;

import com.android.systemui.CoreStartable;
import com.android.systemui.cutoutprogress.ring.CutoutRingView;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.statusbar.notification.collection.NotifPipeline;
import com.android.systemui.statusbar.notification.collection.NotificationEntry;
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener;

import java.util.concurrent.Executor;

import javax.inject.Inject;

@SysUISingleton
public class CutoutProgressController implements CoreStartable {

    private static final String TAG = "CutoutProgressController";

    private final Context mContext;
    private final NotifPipeline mPipeline;
    private final Handler mMainHandler;
    private final Executor mMainExecutor;
    private final StatusBarStateController mStatusBarStateController;
    private final UserTracker mUserTracker;

    private final CutoutProgressSettings mSettings;
    private final DownloadStateTracker mTracker;
    private CutoutRingView mRingView;
    private MusicRingController mMusicController;

    private boolean mOverlayAttached = false;
    private boolean mListenerRegistered = false;
    private boolean mBatteryReceiverRegistered = false;
    private boolean mScreenReceiverRegistered = false;
    private boolean mDozeListenerRegistered = false;
    private boolean mScreenOn = true;
    private boolean mDozing = false;

    private final BroadcastReceiver mBatteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mRingView == null) return;
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS,
                    BatteryManager.BATTERY_STATUS_UNKNOWN);
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int pct = scale > 0 ? level * 100 / scale : 0;

            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;

            if (!mSettings.isEnabled()) {
                mMainHandler.post(() -> {
                    if (mRingView != null) {
                        mRingView.setChargingState(false, 0);
                        mRingView.setBatteryIndicatorState(false, 0);
                    }
                });
                return;
            }

            boolean chargingRingOn = mSettings.isChargingRingEnabled();
            boolean batteryIndOn = mSettings.isBatteryIndicatorEnabled();
            boolean pulseEnabled = mSettings.isChargingPulseEnabled();

            mMainHandler.post(() -> {
                if (mRingView == null) return;
                mRingView.setChargingPulseEnabled(pulseEnabled);
                if (charging) {
                    mRingView.setBatteryIndicatorState(false, 0);
                    mRingView.setChargingState(chargingRingOn, pct);
                } else {
                    mRingView.setChargingState(false, 0);
                    mRingView.setBatteryIndicatorState(batteryIndOn, pct);
                }
            });
        }
    };

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            mScreenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
            dispatchScreenAndDozeState();
        }
    };

    private final StatusBarStateController.StateListener mDozeListener =
            new StatusBarStateController.StateListener() {
                @Override
                public void onDozingChanged(boolean isDozing) {
                    if (mDozing != isDozing) {
                        mDozing = isDozing;
                        dispatchScreenAndDozeState();
                    }
                }
            };

    private final UserTracker.Callback mUserChangedCallback = new UserTracker.Callback() {
        @Override
        public void onUserChanged(int newUser, @NonNull Context userContext) {
            onSettingsChanged();
        }
    };

    @Inject
    public CutoutProgressController(
            Context context,
            NotifPipeline notifPipeline,
            @Main Handler mainHandler,
            @Main Executor mainExecutor,
            StatusBarStateController statusBarStateController,
            UserTracker userTracker) {
        mContext = context;
        mPipeline = notifPipeline;
        mMainHandler = mainHandler;
        mMainExecutor = mainExecutor;
        mStatusBarStateController = statusBarStateController;
        mUserTracker = userTracker;
        mSettings = new CutoutProgressSettings(
                context.getContentResolver(), mainHandler);
        mTracker = new DownloadStateTracker();
    }

    @Override
    public void start() {
        mSettings.observe(this::onSettingsChanged);
        mUserTracker.addCallback(mUserChangedCallback, mMainExecutor);
        onSettingsChanged();
    }

    private void onSettingsChanged() {
        boolean enabled = mSettings.isEnabled();
        mSettings.setObserveAll(enabled);

        if (!enabled) {
            disableFeature();
            return;
        }

        if (mRingView == null) {
            mRingView = new CutoutRingView(mContext);
            bindTrackerToView();
        }
        mRingView.applySettings(mSettings);

        enableFeature();
    }

    private void enableFeature() {
        PowerManager pm = mContext.getSystemService(PowerManager.class);
        mScreenOn = pm == null || pm.isInteractive();
        mDozing = mStatusBarStateController.isDozing();

        registerScreenAndDozeListeners();
        attachOverlay();
        registerPipelineListener();
        registerBatteryReceiver();

        if (mSettings.isMusicRingEnabled()) {
            if (mMusicController == null) {
                mMusicController = new MusicRingController(mContext, mMainHandler, mRingView);
            }
            mMusicController.applySettings(mSettings);
            mMusicController.start();
        } else if (mMusicController != null) {
            mMusicController.stop();
        }

        dispatchScreenAndDozeState();
    }

    private void disableFeature() {
        if (mMusicController != null) {
            mMusicController.stop();
        }

        mTracker.reset();
        detachOverlay();
        unregisterBatteryReceiver();
        unregisterScreenAndDozeListeners();
    }

    private void dispatchScreenAndDozeState() {
        if (mRingView != null) {
            mRingView.setScreenOn(mScreenOn && !mDozing);
        }
        if (mMusicController != null) {
            mMusicController.setInteractiveState(mScreenOn, mDozing);
        }
    }

    private void registerScreenAndDozeListeners() {
        if (!mScreenReceiverRegistered) {
            IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_ON);
            screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
            mContext.registerReceiver(mScreenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);
            mScreenReceiverRegistered = true;
        }
        if (!mDozeListenerRegistered) {
            mStatusBarStateController.addCallback(mDozeListener);
            mDozeListenerRegistered = true;
        }
    }

    private void unregisterScreenAndDozeListeners() {
        if (mScreenReceiverRegistered) {
            try {
                mContext.unregisterReceiver(mScreenReceiver);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "Screen receiver already unregistered", e);
            }
            mScreenReceiverRegistered = false;
        }
        if (mDozeListenerRegistered) {
            mStatusBarStateController.removeCallback(mDozeListener);
            mDozeListenerRegistered = false;
        }
    }

    private void attachOverlay() {
        if (mOverlayAttached || mRingView == null) return;

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.privateFlags |= WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY;
        params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setTitle("CutoutProgressOverlay");

        WindowManager wm = mContext.getSystemService(WindowManager.class);
        if (wm != null) {
            try {
                wm.addView(mRingView, params);
                mOverlayAttached = true;
            } catch (RuntimeException e) {
                Log.w(TAG, "Failed to attach CutoutProgressOverlay", e);
            }
        }
    }

    private void detachOverlay() {
        if (!mOverlayAttached || mRingView == null) return;
        WindowManager wm = mContext.getSystemService(WindowManager.class);
        if (wm != null) {
            try {
                wm.removeView(mRingView);
            } catch (RuntimeException e) {
                Log.w(TAG, "Failed to detach CutoutProgressOverlay", e);
            }
        }
        mOverlayAttached = false;
    }

    private void registerPipelineListener() {
        if (mListenerRegistered) return;
        mListenerRegistered = true;

        mPipeline.addCollectionListener(new NotifCollectionListener() {

            @Override
            public void onEntryAdded(NotificationEntry entry) {
                if (!mOverlayAttached) return;
                mTracker.onNotificationChanged(entry);
            }

            @Override
            public void onEntryUpdated(NotificationEntry entry) {
                if (!mOverlayAttached) return;
                mTracker.onNotificationChanged(entry);
            }

            @Override
            public void onEntryRemoved(NotificationEntry entry, int reason) {
                if (!mOverlayAttached) return;
                mTracker.onNotificationRemoved(entry, reason);
            }
        });
    }

    private void registerBatteryReceiver() {
        if (mBatteryReceiverRegistered) return;
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        mContext.registerReceiver(mBatteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        mBatteryReceiverRegistered = true;
    }

    private void unregisterBatteryReceiver() {
        if (!mBatteryReceiverRegistered) return;
        try {
            mContext.unregisterReceiver(mBatteryReceiver);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "Battery receiver already unregistered", e);
        }
        mBatteryReceiverRegistered = false;
        mMainHandler.post(() -> {
            if (mRingView != null) {
                mRingView.setChargingState(false, 0);
                mRingView.setBatteryIndicatorState(false, 0);
            }
        });
    }

    private void bindTrackerToView() {
        mTracker.setOnProgress(progress ->
                mMainHandler.post(() -> {
                    if (mRingView != null) mRingView.setProgress(progress);
                }));

        mTracker.setOnComplete(() ->
                mMainHandler.post(() -> {
                    if (mRingView != null) mRingView.setProgress(100);
                }));

        mTracker.setOnError(() ->
                mMainHandler.post(() -> {
                    if (mRingView != null) mRingView.showError();
                }));

        mTracker.setOnCountChanged(count ->
                mMainHandler.post(() -> {
                    if (mRingView != null) mRingView.setDownloadCount(count);
                }));

        mTracker.setOnLabelChanged(label ->
                mMainHandler.post(() -> {
                    if (mRingView != null) mRingView.setFilenameHint(label);
                }));
    }
}
