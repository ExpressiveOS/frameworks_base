/*
 * Copyright (C) 2018-2025 crDroid Android Project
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

package com.android.systemui.android.batterybar;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.BatteryManager;
import android.provider.Settings;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import com.android.systemui.Dependency;
import com.android.systemui.tuner.TunerService;

public class BatteryBarController extends LinearLayout implements TunerService.Tunable {

    private static final String TAG = "BatteryBarController";

    BatteryBar mainBar;
    BatteryBar alternateStyleBar;

    public static final int STYLE_REGULAR = 0;
    public static final int STYLE_SYMMETRIC = 1;
    public static final int STYLE_REVERSE = 2;

    int mStyle;
    int mLocation;
    int mThickness;

    protected final static int CURRENT_LOC = 1;

    private boolean mAttached = false;
    private boolean mReceiverRegistered = false;
    private int mBatteryLevel = 0;
    private boolean mBatteryCharging = false;

    boolean isVertical = false;

    private final Runnable mConfigChangedRunnable = () -> {
        if (mAttached && mLocation > 0) {
            addBars();
        }
    };

    private static final String STATUSBAR_BATTERY_BAR =
            "system:" + Settings.System.STATUSBAR_BATTERY_BAR;
    private static final String STATUSBAR_BATTERY_BAR_STYLE =
            "system:" + Settings.System.STATUSBAR_BATTERY_BAR_STYLE;
    private static final String STATUSBAR_BATTERY_BAR_THICKNESS =
            "system:" + Settings.System.STATUSBAR_BATTERY_BAR_THICKNESS;

    public BatteryBarController(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        if (mAttached)
            return;

        mAttached = true;

        ViewGroup.LayoutParams lp = getLayoutParams();
        isVertical = (lp != null && lp.height == LayoutParams.MATCH_PARENT);

        Dependency.get(TunerService.class).addTunable(this,
                STATUSBAR_BATTERY_BAR,
                STATUSBAR_BATTERY_BAR_STYLE,
                STATUSBAR_BATTERY_BAR_THICKNESS);
    }

    private void updateBatteryStateFromIntent(Intent intent) {
        if (intent == null) return;
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) {
            mBatteryLevel = (level * 100) / scale;
        }
        mBatteryCharging = intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
                == BatteryManager.BATTERY_STATUS_CHARGING;
    }

    private void updateReceiverRegistration() {
        boolean shouldRegister = mAttached && mLocation > 0;
        if (shouldRegister && !mReceiverRegistered) {
            IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent sticky = getContext().registerReceiver(mIntentReceiver, filter);
            if (sticky != null) {
                updateBatteryStateFromIntent(sticky);
            } else {
                mBatteryLevel = Prefs.getLastBatteryLevel(getContext());
            }
            mReceiverRegistered = true;
        } else if (!shouldRegister && mReceiverRegistered) {
            try {
                getContext().unregisterReceiver(mIntentReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            mReceiverRegistered = false;
        }
    }

    private final BroadcastReceiver mIntentReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) {
                updateBatteryStateFromIntent(intent);
            }
        }
    };

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        if (!mAttached)
            return;

        mAttached = false;
        removeCallbacks(mConfigChangedRunnable);

        Dependency.get(TunerService.class).removeTunable(this);
        updateReceiverRegistration();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (mAttached && mLocation > 0) {
            removeCallbacks(mConfigChangedRunnable);
            postDelayed(mConfigChangedRunnable, 500);
        }
    }

    public void configThickness() {
        ViewGroup.LayoutParams params = getLayoutParams();
        if (params == null) {
            return;
        }
        DisplayMetrics metrics = getContext().getResources().getDisplayMetrics();
        int pixels = Math.max(1, (int) ((metrics.density * mThickness) + 0.5));

        if (isVertical)
            params.width = pixels;
        else
            params.height = pixels;
        setLayoutParams(params);
    }

    public void addBars() {
        removeAllViews();

        if (mLocation == 0)
            return;

        configThickness();
        if (mStyle == STYLE_REGULAR) {
            addView(new BatteryBar(mContext, mBatteryCharging, mBatteryLevel, isVertical),
                    new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                            LayoutParams.MATCH_PARENT, 1));
        } else if (mStyle == STYLE_SYMMETRIC) {
            BatteryBar bar1 = new BatteryBar(mContext, mBatteryCharging, mBatteryLevel, isVertical);
            BatteryBar bar2 = new BatteryBar(mContext, mBatteryCharging, mBatteryLevel, isVertical);

            if (isVertical) {
                bar2.setRotation(180);
                addView(bar2, (new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT, 1)));
                addView(bar1, (new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT, 1)));
            } else {
                bar1.setRotation(180);
                addView(bar1, (new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT, 1)));
                addView(bar2, (new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT, 1)));
            }
        } else if (mStyle == STYLE_REVERSE) {
            BatteryBar bar = new BatteryBar(mContext, mBatteryCharging, mBatteryLevel, isVertical);
            bar.setRotation(180);
            addView(bar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT, 1));
        }
    }

    @Override
    public void onTuningChanged(String key, String newValue) {
        switch (key) {
            case STATUSBAR_BATTERY_BAR:
                mLocation = TunerService.parseInteger(newValue, 0);
                updateReceiverRegistration();
                addBars();
                break;
            case STATUSBAR_BATTERY_BAR_STYLE:
                mStyle = TunerService.parseInteger(newValue, STYLE_REGULAR);
                addBars();
                break;
            case STATUSBAR_BATTERY_BAR_THICKNESS:
                mThickness = Math.max(1, TunerService.parseInteger(newValue, 2));
                configThickness();
                break;
            default:
                break;
        }
    }
}
