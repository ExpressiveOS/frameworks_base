/*
 * SPDX-FileCopyrightText: 2026 Matt Evangelisti
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.policy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.PowerManager;
import android.os.UserHandle;
import android.provider.Settings;

/**
 * Detects the phone being twisted twice, quickly, around its long axis: two wrist twists, out and
 * back, seen by the gyroscope as four rotation peaks of alternating direction. Only listens while
 * the screen is on and Settings.System {@link #SETTING} is on (off by default), like the shake
 * gesture; what a twist does is up to the caller.
 */
final class TwistGesture implements SensorEventListener {
    static final String SETTING = "twist_gestures_enabled";

    /** Rotation speed around the long axis that counts as a twist, in rad/s. */
    private static final float TWIST_RATE = 6.0f;
    /** The long-axis rotation must be this much faster than the other two, or it is not a twist. */
    private static final float DOMINANCE = 1.5f;
    /** Out and back, twice. */
    private static final int PEAKS = 4;
    private static final long WINDOW_MS = 1300;
    private static final long COOLDOWN_MS = 2000;

    private final Context mContext;
    private final Handler mHandler;
    private final Runnable mOnTwist;
    private SensorManager mSensorManager;
    private Sensor mGyroscope;

    private boolean mEnabled;
    private boolean mInteractive = true;
    private boolean mListening;

    private int mPeakCount;
    private int mLastSign;
    private boolean mArmed = true;
    private long mFirstPeakMs;
    private long mLastTriggerMs = -COOLDOWN_MS;

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            final String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                mInteractive = true;
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                mInteractive = false;
            }
            // ACTION_USER_SWITCHED: the setting is per user, read it again
            update();
        }
    };

    TwistGesture(Context context, Handler handler, Runnable onTwist) {
        mContext = context;
        mHandler = handler;
        mOnTwist = onTwist;
    }

    void start() {
        mSensorManager = mContext.getSystemService(SensorManager.class);
        mGyroscope = mSensorManager != null
                ? mSensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) : null;
        PowerManager pm = mContext.getSystemService(PowerManager.class);
        mInteractive = pm == null || pm.isInteractive();
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_SWITCHED);
        // On mHandler, like the settings observer and the sensor events, so all state is
        // touched from one thread
        mContext.registerReceiver(mScreenReceiver, filter, null, mHandler,
                Context.RECEIVER_NOT_EXPORTED);
        mContext.getContentResolver().registerContentObserver(
                Settings.System.getUriFor(SETTING), false,
                new ContentObserver(mHandler) {
                    @Override
                    public void onChange(boolean selfChange) {
                        update();
                    }
                }, UserHandle.USER_ALL);
        update();
    }

    private void update() {
        mEnabled = Settings.System.getIntForUser(mContext.getContentResolver(), SETTING, 0,
                UserHandle.USER_CURRENT) == 1;
        boolean listen = mEnabled && mInteractive && mGyroscope != null;
        if (listen == mListening) return;
        mListening = listen;
        reset();
        if (listen) {
            mSensorManager.registerListener(this, mGyroscope, SensorManager.SENSOR_DELAY_GAME,
                    mHandler);
        } else {
            mSensorManager.unregisterListener(this);
        }
    }

    private void reset() {
        mPeakCount = 0;
        mLastSign = 0;
        mArmed = true;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        final float x = event.values[0], y = event.values[1], z = event.values[2];
        final long now = event.timestamp / 1_000_000;
        final float twist = Math.abs(y);
        if (twist < TWIST_RATE * 0.5f) {
            // Back near rest: the next fast twist counts as a new peak.
            mArmed = true;
        }
        if (twist < TWIST_RATE || twist < DOMINANCE * Math.max(Math.abs(x), Math.abs(z))) {
            return;
        }
        final int sign = y > 0 ? 1 : -1;
        if (sign == mLastSign && !mArmed) return;   // still the same peak
        if (sign == mLastSign) {
            // Two twists the same way in a row: start over from this one.
            reset();
        }
        if (mPeakCount > 0 && now - mFirstPeakMs > WINDOW_MS) {
            reset();
        }
        if (mPeakCount == 0) mFirstPeakMs = now;
        mPeakCount++;
        mLastSign = sign;
        mArmed = false;
        if (mPeakCount >= PEAKS) {
            reset();
            // A double twist right after the last one is ignored rather than counted on
            if (now - mLastTriggerMs > COOLDOWN_MS) {
                mLastTriggerMs = now;
                mHandler.post(mOnTwist);
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
