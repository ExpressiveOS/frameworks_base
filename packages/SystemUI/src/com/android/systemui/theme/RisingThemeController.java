/*
 * Copyright (C) 2023-2024 The RisingOS Android Project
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
package com.android.systemui.theme;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.android.systemui.res.R;

public class RisingThemeController {

    private static final String TAG = "RisingThemeController";
    private final ContentResolver mContentResolver;
    private final Handler mBackgroundHandler;
    private final Handler mMainHandler;
    private final Context mContext;

    private Runnable mThemeDebounceRunnable;
    private Runnable mRestartDebounceRunnable;

    public RisingThemeController(Context context, Handler backgroundHandler) {
        this.mContext = context;
        this.mContentResolver = mContext.getContentResolver();
        this.mBackgroundHandler = backgroundHandler;
        this.mMainHandler = new Handler(Looper.getMainLooper());
    }

    public void observeSettings(Runnable reevaluateSystemThemeCallback) {
        observeSettingsKeys(RisingSettingsConstants.SYSTEM_SETTINGS_KEYS, reevaluateSystemThemeCallback, true);
        observeSettingsKeys(RisingSettingsConstants.SECURE_SETTINGS_KEYS, reevaluateSystemThemeCallback, false);
        observeSettingsKeys(RisingSettingsConstants.SYSTEM_SETTINGS_NOTIFY_ONLY_KEYS, null, true);
        observeSettingsKeys(RisingSettingsConstants.SECURE_SETTINGS_NOTIFY_ONLY_KEYS, null, false);
        observeRestartKey();
    }

    private void observeRestartKey() {
        Uri restartUri = Settings.System.getUriFor("system_ui_restart");
        if (restartUri == null) {
            Log.e(TAG, "Failed to get URI for system_ui_restart");
            return;
        }
        ContentObserver restartObserver = new ContentObserver(mBackgroundHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                if (mRestartDebounceRunnable != null) {
                    mBackgroundHandler.removeCallbacks(mRestartDebounceRunnable);
                }
                mRestartDebounceRunnable = () ->
                        android.os.Process.killProcess(android.os.Process.myPid());
                mBackgroundHandler.postDelayed(mRestartDebounceRunnable, 2000);
            }
        };
        mContentResolver.registerContentObserver(
                restartUri, false, restartObserver, UserHandle.USER_ALL);
    }

    private void observeSettingsKeys(String[] keys, Runnable reevaluateSystemThemeCallback, boolean isSystem) {
        for (String key : keys) {
            Uri uri = isSystem ? Settings.System.getUriFor(key) : Settings.Secure.getUriFor(key);
            observe(uri, reevaluateSystemThemeCallback);
        }
    }

    private void observe(Uri uri, Runnable reevaluateSystemThemeCallback) {
        if (uri != null) {
            ContentObserver contentObserver = new ContentObserver(mBackgroundHandler) {
                @Override
                public void onChange(boolean selfChange, Uri changedUri) {
                    if (isDeviceSetupComplete()) {
                        mMainHandler.post(() -> Toast.makeText(
                                mContext, R.string.reevaluating_system_theme, Toast.LENGTH_SHORT)
                                .show());
                    }
                    if (reevaluateSystemThemeCallback != null) {
                        if (mThemeDebounceRunnable != null) {
                            mBackgroundHandler.removeCallbacks(mThemeDebounceRunnable);
                        }
                        mThemeDebounceRunnable = reevaluateSystemThemeCallback;
                        mBackgroundHandler.postDelayed(mThemeDebounceRunnable, 2000);
                    }
                }
            };
            mContentResolver.registerContentObserver(
                    uri, false, contentObserver, UserHandle.USER_ALL);
        } else {
            Log.e(TAG, "Failed to get URI for key");
        }
    }

    private boolean isDeviceSetupComplete() {
        return Settings.Secure.getIntForUser(
                mContentResolver, Settings.Secure.USER_SETUP_COMPLETE, 0,
                UserHandle.USER_CURRENT) == 1;
    }
}
