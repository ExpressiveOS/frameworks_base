/*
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

package com.android.systemui.theme;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Resources;
import android.os.Handler;
import android.os.UserHandle;
import android.util.Log;

import com.android.systemui.CoreStartable;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.dagger.SysUISingleton;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.flags.SystemPropertiesHelper;
import com.android.systemui.statusbar.policy.ConfigurationController;
import com.android.systemui.statusbar.policy.ConfigurationController.ConfigurationListener;

import java.util.concurrent.Executor;

import javax.inject.Inject;

/**
 * Keeps ExpressiveOS dynamic boot-animation accent properties, SystemUI theme settings listeners,
 * and the {@code system_ui_restart} trigger active when {@code ThemeManagerService} replaces legacy
 * {@link ThemeOverlayController}.
 */
@SysUISingleton
public class ExpressiveThemeStartable implements CoreStartable {
    private static final String TAG = "ExpressiveThemeStartable";
    private static final String ACTION_BOOTANIM_STYLE_CHANGED =
            "org.expressiveos.intent.action.BOOTANIM_STYLE_CHANGED";

    private static final int[] BOOTANIM_COLOR_RES_IDS = {
            android.R.color.system_accent3_500,
            android.R.color.system_accent1_500,
            android.R.color.system_accent2_500,
            android.R.color.system_accent1_300,
    };

    private final Resources mResources;
    private final ConfigurationController mConfigurationController;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final Executor mMainExecutor;
    private final SystemPropertiesHelper mSystemPropertiesHelper;
    private final RisingThemeController mRisingThemeController;

    @Inject
    public ExpressiveThemeStartable(
            Context context,
            @Background Handler bgHandler,
            @Main Resources resources,
            ConfigurationController configurationController,
            BroadcastDispatcher broadcastDispatcher,
            @Main Executor mainExecutor,
            SystemPropertiesHelper systemPropertiesHelper) {
        mResources = resources;
        mConfigurationController = configurationController;
        mBroadcastDispatcher = broadcastDispatcher;
        mMainExecutor = mainExecutor;
        mSystemPropertiesHelper = systemPropertiesHelper;
        mRisingThemeController = new RisingThemeController(context, bgHandler);
    }

    @Override
    public void start() {
        mConfigurationController.addCallback(new ConfigurationListener() {
            @Override
            public void onThemeChanged() {
                setBootColorSystemProps();
            }
        });
        mBroadcastDispatcher.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                setBootColorSystemProps();
            }
        }, new IntentFilter(ACTION_BOOTANIM_STYLE_CHANGED), mMainExecutor, UserHandle.ALL);
        mRisingThemeController.observeSettings(this::setBootColorSystemProps);
        setBootColorSystemProps();
    }

    private void setBootColorSystemProps() {
        try {
            for (int i = 0; i < BOOTANIM_COLOR_RES_IDS.length; i++) {
                final int color = mResources.getColor(BOOTANIM_COLOR_RES_IDS[i], null);
                mSystemPropertiesHelper.set(
                        "persist.bootanim.color" + (i + 1),
                        Integer.toString(color));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot set bootanim sysprop", e);
        }
    }
}
