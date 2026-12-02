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

package org.rising.server;

import android.content.Context;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;

import java.util.concurrent.CopyOnWriteArrayList;

public class ShakeGestureUtils implements SensorEventListener {

    private static final String TAG = "ShakeGestureUtils";

    private static final String SHAKE_GESTURES_SHAKE_INTENSITY = "shake_gestures_intensity";
    private static final int DEFAULT_SHAKE_INTENSITY = 3;

    private final Context mContext;
    private final SensorManager mSensorManager;
    private final Sensor mAccelerometer;
    private final CopyOnWriteArrayList<OnShakeListener> mListeners = new CopyOnWriteArrayList<>();
    private final Object mSensorLock = new Object();
    private final ContentObserver mIntensityObserver;

    private boolean mListening = false;
    private boolean mInteractive = true;
    private boolean mObserverRegistered = false;
    private volatile int mShakeIntensity = DEFAULT_SHAKE_INTENSITY;

    private long mLastShakeTime = 0L;
    private long mLastUpdateTime = 0L;
    private float mLastX = 0f;
    private float mLastY = 0f;
    private float mLastZ = 0f;

    public ShakeGestureUtils(Context context) {
        mContext = context;
        mSensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        mAccelerometer = mSensorManager != null
                ? mSensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
        mIntensityObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                refreshShakeIntensity();
            }
        };
        refreshShakeIntensity();
    }

    public interface OnShakeListener {
        void onShake();
    }

    public void registerListener(OnShakeListener listener) {
        if (listener == null) return;
        if (mListeners.addIfAbsent(listener)) {
            updateListeningState();
        }
    }

    public void unregisterListener(OnShakeListener listener) {
        if (listener == null) return;
        mListeners.remove(listener);
        updateListeningState();
    }

    public void setInteractive(boolean interactive) {
        synchronized (mSensorLock) {
            if (mInteractive == interactive) return;
            mInteractive = interactive;
        }
        updateListeningState();
    }

    private void refreshShakeIntensity() {
        int raw = Settings.System.getIntForUser(mContext.getContentResolver(),
                SHAKE_GESTURES_SHAKE_INTENSITY, DEFAULT_SHAKE_INTENSITY, UserHandle.USER_CURRENT);
        mShakeIntensity = Math.max(1, raw);
    }

    private void updateListeningState() {
        synchronized (mSensorLock) {
            final boolean hasListeners = !mListeners.isEmpty();
            if (hasListeners && !mObserverRegistered) {
                refreshShakeIntensity();
                mContext.getContentResolver().registerContentObserver(
                        Settings.System.getUriFor(SHAKE_GESTURES_SHAKE_INTENSITY),
                        false, mIntensityObserver, UserHandle.USER_ALL);
                mObserverRegistered = true;
            } else if (!hasListeners && mObserverRegistered) {
                mContext.getContentResolver().unregisterContentObserver(mIntensityObserver);
                mObserverRegistered = false;
            }

            final boolean shouldListen = hasListeners && mInteractive;
            if (shouldListen && !mListening) {
                if (mSensorManager != null && mAccelerometer != null) {
                    mLastUpdateTime = 0L;
                    mSensorManager.registerListener(
                            this, mAccelerometer, SensorManager.SENSOR_DELAY_UI);
                    mListening = true;
                }
            } else if (!shouldListen && mListening) {
                if (mSensorManager != null) {
                    mSensorManager.unregisterListener(this);
                }
                mListening = false;
                mLastUpdateTime = 0L;
            }
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null || event.values.length < 3) {
            return;
        }
        final int intensity = Math.max(1, mShakeIntensity);
        final long curUpdateTime = SystemClock.elapsedRealtime();
        if (mLastUpdateTime == 0L) {
            mLastUpdateTime = curUpdateTime;
            mLastX = event.values[0];
            mLastY = event.values[1];
            mLastZ = event.values[2];
            return;
        }
        final long timeInterval = curUpdateTime - mLastUpdateTime;
        if (timeInterval <= 0L || timeInterval < (intensity * 14L)) {
            return;
        }
        mLastUpdateTime = curUpdateTime;
        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        float deltaX = x - mLastX;
        float deltaY = y - mLastY;
        float deltaZ = z - mLastZ;
        mLastX = x;
        mLastY = y;
        mLastZ = z;
        double speed = Math.sqrt(deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ)
                * 1000.0 / timeInterval;
        if (speed >= intensity * 100f) {
            notifyShakeListeners();
        }
    }

    private void notifyShakeListeners() {
        final long now = SystemClock.elapsedRealtime();
        if (now - mLastShakeTime < 1000L) {
            return;
        }
        mLastShakeTime = now;
        for (OnShakeListener listener : mListeners) {
            listener.onShake();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
}
