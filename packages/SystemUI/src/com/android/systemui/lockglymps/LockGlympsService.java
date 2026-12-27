/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.lockglymps;

import android.app.Service;
import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class LockGlympsService extends Service {
    private static final String TAG = "LockGlympsService";
    private static final int MAX_CACHE_SIZE = 10;
    private static final long MIN_TIMER_INTERVAL_MS = 60_000L;
    private static final int CONNECTION_TIMEOUT = 10_000;
    private static final int READ_TIMEOUT = 10_000;
    private static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024; // 10 MiB hard cap
    private static final int MAX_REDIRECTS = 3;
    private static final int MIN_DECODE_BOUND = 1024;
    private static final int MAX_DECODE_BOUND = 4096;
    private static final int SCREEN_ON_DELAY = 800;
    private static final int SCREEN_OFF_DELAY = 450;

    private static final String LOCK_GLYMPS_ENABLED = "lock_glymps_enabled";
    private static final String LOCK_GLYMPS_SOURCE = "lock_glymps_source";
    private static final String LOCK_GLYMPS_WIFI_ONLY = "lock_glymps_wifi_only";
    private static final String LOCK_GLYMPS_CACHE_SIZE = "lock_glymps_cache_size";
    private static final String LOCK_GLYMPS_CUSTOM_URLS = "lock_glymps_custom_urls";
    private static final String LOCK_GLYMPS_CHANGE_ON = "lock_glymps_change_on";
    private static final String LOCK_GLYMPS_TIMER_INTERVAL = "lock_glymps_timer_interval";
    private static final String LOCK_GLYMPS_WALLPAPER_TARGET = "lock_glymps_wallpaper_target";

    private static final String STORAGE_FOLDER = "Glymps";

    private static final int TARGET_LOCK_SCREEN = 0;
    private static final int TARGET_HOME_SCREEN = 1;
    private static final int TARGET_BOTH = 2;

    private final AtomicBoolean mDestroyed = new AtomicBoolean(false);

    private WallpaperManager mWallpaperManager;
    private ExecutorService mExecutor;
    private Handler mHandler;
    private File mCacheDir;
    private Random mRandom;
    private ScreenStateReceiver mScreenReceiver;
    private Runnable mTimerRunnable;

    private volatile boolean mEnabled = false;
    private volatile int mWallpaperSource = 0;
    private volatile boolean mWifiOnly = true;
    private volatile int mCacheSize = 5;
    private volatile int mChangeOn = 1;
    private volatile long mTimerInterval = 1800000L; // 30 minutes default
    private volatile int mWallpaperTarget = TARGET_LOCK_SCREEN;
    private volatile List<String> mCustomUrls = Collections.emptyList();

    private int mCurrentIndex = 0;
    private Runnable mPendingWallpaperChange = null;

    @Override
    public void onCreate() {
        super.onCreate();
        mDestroyed.set(false);

        mWallpaperManager = WallpaperManager.getInstance(this);
        mExecutor = Executors.newSingleThreadExecutor();
        mHandler = new Handler(Looper.getMainLooper());
        mRandom = new Random();

        mCacheDir = new File(getCacheDir(), "lock_glymps");
        if (!mCacheDir.exists()) {
            mCacheDir.mkdirs();
        }

        loadSettings();
        applyRuntimeState();
        if (mEnabled && !mExecutor.isShutdown()) {
            mExecutor.execute(this::preFetchWallpapers);
        }
    }

    private void applyRuntimeState() {
        if (!mEnabled) {
            stopTimer();
            unregisterScreenReceiver();
            cancelPendingWallpaperChange();
            return;
        }
        if (mChangeOn == 0 || mChangeOn == 1) {
            stopTimer();
            registerScreenReceiver();
        } else if (mChangeOn == 2) {
            unregisterScreenReceiver();
            startTimer();
        } else {
            stopTimer();
            unregisterScreenReceiver();
        }
    }

    private void unregisterScreenReceiver() {
        if (mScreenReceiver != null) {
            try {
                unregisterReceiver(mScreenReceiver);
            } catch (Exception e) {
                Log.w(TAG, "Error unregistering receiver", e);
            }
            mScreenReceiver = null;
        }
    }

    private void registerScreenReceiver() {
        unregisterScreenReceiver();
        if (!mEnabled || (mChangeOn != 0 && mChangeOn != 1)) {
            return;
        }

        mScreenReceiver = new ScreenStateReceiver();
        IntentFilter filter = new IntentFilter();
        if (mChangeOn == 0) {
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
        } else {
            filter.addAction(Intent.ACTION_SCREEN_OFF);
        }

        registerReceiver(mScreenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        Log.d(TAG, "Screen receiver registered for: " + (mChangeOn == 0 ? "SCREEN_ON" : "SCREEN_OFF"));
    }

    private void cancelPendingWallpaperChange() {
        if (mPendingWallpaperChange != null && mHandler != null) {
            mHandler.removeCallbacks(mPendingWallpaperChange);
            mPendingWallpaperChange = null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        final String action = intent != null ? intent.getAction() : null;
        if ("REFRESH_SETTINGS".equals(action)) {
            loadSettings();
            applyRuntimeState();
            if (!mEnabled) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (!mDestroyed.get() && mExecutor != null && !mExecutor.isShutdown()) {
                mExecutor.execute(this::preFetchWallpapers);
            }
            return START_STICKY;
        } else if ("CLEAR_CACHE".equals(action)) {
            if (!mDestroyed.get() && mExecutor != null && !mExecutor.isShutdown()) {
                mExecutor.execute(() -> {
                    clearCache();
                    if (!mEnabled) {
                        mHandler.post(() -> {
                            if (!mEnabled) {
                                stopSelf();
                            }
                        });
                    }
                });
            }
            return mEnabled ? START_STICKY : START_NOT_STICKY;
        } else if ("APPLY_NOW".equals(action)) {
            Log.d(TAG, "Manual wallpaper change requested");
            if (mEnabled && !mDestroyed.get() && mExecutor != null && !mExecutor.isShutdown()) {
                mExecutor.execute(this::changeWallpaper);
            } else {
                Log.w(TAG, "Cannot apply wallpaper: feature disabled or executor unavailable");
            }
            return mEnabled ? START_STICKY : START_NOT_STICKY;
        }

        if (!mEnabled) {
            applyRuntimeState();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        mDestroyed.set(true);
        super.onDestroy();
        stopTimer();
        unregisterScreenReceiver();
        cancelPendingWallpaperChange();

        if (mExecutor != null) {
            mExecutor.shutdownNow();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void loadSettings() {
        try {
            mEnabled = Settings.System.getIntForUser(
                    getContentResolver(), LOCK_GLYMPS_ENABLED, 0, UserHandle.USER_CURRENT) == 1;
            mWallpaperSource = Settings.System.getIntForUser(
                    getContentResolver(), LOCK_GLYMPS_SOURCE, 0, UserHandle.USER_CURRENT);
            mWifiOnly = Settings.System.getIntForUser(
                    getContentResolver(), LOCK_GLYMPS_WIFI_ONLY, 1, UserHandle.USER_CURRENT) == 1;
            int cacheSize = Settings.System.getIntForUser(
                    getContentResolver(), LOCK_GLYMPS_CACHE_SIZE, 5, UserHandle.USER_CURRENT);
            mCacheSize = Math.max(1, Math.min(cacheSize, MAX_CACHE_SIZE));
            mChangeOn = Settings.System.getIntForUser(
                    getContentResolver(), LOCK_GLYMPS_CHANGE_ON, 1, UserHandle.USER_CURRENT);
            long timerInterval = Settings.System.getLongForUser(
                    getContentResolver(), LOCK_GLYMPS_TIMER_INTERVAL, 1800000L, UserHandle.USER_CURRENT);
            mTimerInterval = Math.max(MIN_TIMER_INTERVAL_MS, timerInterval);
            mWallpaperTarget = Settings.System.getIntForUser(
                    getContentResolver(), LOCK_GLYMPS_WALLPAPER_TARGET, TARGET_LOCK_SCREEN, UserHandle.USER_CURRENT);

            String urls = Settings.System.getStringForUser(
                    getContentResolver(), LOCK_GLYMPS_CUSTOM_URLS, UserHandle.USER_CURRENT);
            List<String> parsedUrls = new ArrayList<>();
            if (urls != null && !urls.isEmpty()) {
                String[] urlArray = urls.split(",");
                for (String url : urlArray) {
                    String trimmed = url.trim();
                    if (!trimmed.isEmpty()) {
                        parsedUrls.add(trimmed);
                    }
                }
            }
            mCustomUrls = Collections.unmodifiableList(parsedUrls);
        } catch (Exception e) {
            Log.e(TAG, "Error loading settings", e);
        }
    }

    private void startTimer() {
        stopTimer();
        if (mDestroyed.get() || !mEnabled || mHandler == null || mTimerInterval <= 0) {
            return;
        }

        mTimerRunnable = new Runnable() {
            @Override
            public void run() {
                if (mDestroyed.get() || !mEnabled || mChangeOn != 2) {
                    return;
                }
                if (mExecutor != null && !mExecutor.isShutdown()) {
                    mExecutor.execute(() -> changeWallpaper());
                }
                if (!mDestroyed.get() && mEnabled && mChangeOn == 2 && mTimerRunnable != null) {
                    mHandler.postDelayed(mTimerRunnable, mTimerInterval);
                }
            }
        };

        mHandler.postDelayed(mTimerRunnable, mTimerInterval);
        Log.d(TAG, "Timer started with interval: " + mTimerInterval + "ms");
    }

    private void stopTimer() {
        if (mHandler != null && mTimerRunnable != null) {
            mHandler.removeCallbacks(mTimerRunnable);
            mTimerRunnable = null;
            Log.d(TAG, "Timer stopped");
        }
    }

    private boolean shouldDownload() {
        if (!mWifiOnly) return true;

        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;

        Network activeNetwork = cm.getActiveNetwork();
        if (activeNetwork == null) return false;

        NetworkCapabilities caps = cm.getNetworkCapabilities(activeNetwork);
        return caps != null
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    private int getMaxDecodeDimension() {
        try {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            if (dm != null) {
                int maxDim = Math.max(dm.widthPixels, dm.heightPixels);
                if (maxDim > 0) {
                    return Math.max(MIN_DECODE_BOUND, Math.min(maxDim, MAX_DECODE_BOUND));
                }
            }
        } catch (Exception ignored) {
        }
        return 2048;
    }

    private static int calculateInSampleSize(int width, int height, int maxDim) {
        int inSampleSize = 1;
        if (width <= 0 || height <= 0 || maxDim <= 0) {
            return inSampleSize;
        }
        while ((width / inSampleSize) > maxDim || (height / inSampleSize) > maxDim) {
            inSampleSize *= 2;
        }
        return inSampleSize;
    }

    private Bitmap decodeBoundedBitmap(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        int maxDim = getMaxDecodeDimension();
        try {
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, boundsOpts);
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calculateInSampleSize(
                    boundsOpts.outWidth, boundsOpts.outHeight, maxDim);
            return BitmapFactory.decodeByteArray(data, 0, data.length, decodeOpts);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM decoding downloaded wallpaper", e);
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Error decoding downloaded wallpaper", e);
            return null;
        }
    }

    private Bitmap decodeBoundedBitmap(File file) {
        if (file == null || !file.exists()) {
            return null;
        }
        int maxDim = getMaxDecodeDimension();
        try {
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), boundsOpts);
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calculateInSampleSize(
                    boundsOpts.outWidth, boundsOpts.outHeight, maxDim);
            return BitmapFactory.decodeFile(file.getPath(), decodeOpts);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM decoding wallpaper file: " + file.getPath(), e);
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Error decoding wallpaper file: " + file.getPath(), e);
            return null;
        }
    }

    private void preFetchWallpapers() {
        if (mDestroyed.get() || !mEnabled) {
            return;
        }
        if (mWallpaperSource == 2) {
            return;
        }
        if (!shouldDownload()) {
            return;
        }

        File[] cachedFiles = mCacheDir.listFiles();
        int currentCacheCount = cachedFiles != null ? cachedFiles.length : 0;

        while (currentCacheCount < mCacheSize && !mDestroyed.get() && mEnabled) {
            Bitmap wallpaper = downloadWallpaper();
            if (wallpaper != null) {
                File cacheFile = new File(mCacheDir, "wallpaper_" + System.currentTimeMillis() + ".png");
                if (saveBitmapToFile(wallpaper, cacheFile)) {
                    currentCacheCount++;
                }
                wallpaper.recycle();
            } else {
                break;
            }
        }

        cleanOldCache();
    }

    private Bitmap downloadWallpaper() {
        if (mDestroyed.get() || !mEnabled) {
            return null;
        }
        String urlStr = getWallpaperUrl();
        if (urlStr == null) {
            Log.w(TAG, "No URL available");
            return null;
        }

        try {
            URL currentUrl = new URL(urlStr);
            for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
                if (mDestroyed.get() || !mEnabled) {
                    return null;
                }
                if (!"https".equalsIgnoreCase(currentUrl.getProtocol())) {
                    Log.w(TAG, "Rejecting non-HTTPS wallpaper URL scheme: "
                            + currentUrl.getProtocol());
                    return null;
                }

                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) currentUrl.openConnection();
                    connection.setInstanceFollowRedirects(false);
                    connection.setDoInput(true);
                    connection.setConnectTimeout(CONNECTION_TIMEOUT);
                    connection.setReadTimeout(READ_TIMEOUT);
                    connection.setRequestProperty("User-Agent", "LockGlymps/1.0");
                    connection.connect();

                    int responseCode = connection.getResponseCode();
                    if (responseCode == HttpURLConnection.HTTP_MOVED_PERM
                            || responseCode == HttpURLConnection.HTTP_MOVED_TEMP
                            || responseCode == HttpURLConnection.HTTP_SEE_OTHER
                            || responseCode == 307
                            || responseCode == 308) {
                        String location = connection.getHeaderField("Location");
                        if (location == null || location.isEmpty()) {
                            return null;
                        }
                        currentUrl = new URL(currentUrl, location);
                        continue;
                    }

                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        Log.e(TAG, "HTTP error code: " + responseCode);
                        return null;
                    }

                    long contentLength = connection.getContentLengthLong();
                    if (contentLength > MAX_RESPONSE_BYTES) {
                        Log.w(TAG, "Wallpaper response exceeds byte cap: " + contentLength);
                        return null;
                    }

                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int totalRead = 0;
                    try (InputStream input = connection.getInputStream()) {
                        int read;
                        while ((read = input.read(buf)) != -1) {
                            if (mDestroyed.get() || !mEnabled) {
                                return null;
                            }
                            if (totalRead + read > MAX_RESPONSE_BYTES) {
                                Log.w(TAG, "Wallpaper stream exceeded byte cap");
                                return null;
                            }
                            out.write(buf, 0, read);
                            totalRead += read;
                        }
                    }

                    return decodeBoundedBitmap(out.toByteArray());
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
            Log.w(TAG, "Exceeded maximum HTTPS redirects downloading wallpaper");
            return null;
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM downloading wallpaper", e);
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Error downloading wallpaper", e);
            return null;
        }
    }

    private String getWallpaperUrl() {
        switch (mWallpaperSource) {
            case 0:
                return "https://picsum.photos/1080/1920";

            case 1: {
                List<String> urls = mCustomUrls;
                if (urls.isEmpty()) {
                    Log.w(TAG, "Custom URLs list is empty");
                    return null;
                }
                return urls.get(mRandom.nextInt(urls.size()));
            }

            case 2:
                return null;

            default:
                return "https://picsum.photos/1080/1920";
        }
    }

    private File getLocalWallpaper() {
        File storageDir = new File(Environment.getExternalStorageDirectory(), STORAGE_FOLDER);

        if (!storageDir.exists() || !storageDir.isDirectory()) {
            Log.w(TAG, "Local folder doesn't exist: " + storageDir.getPath());
            return null;
        }

        File[] files = storageDir.listFiles((dir, name) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || lower.endsWith(".png") || lower.endsWith(".webp");
        });

        if (files == null || files.length == 0) {
            Log.w(TAG, "No wallpapers found in: " + storageDir.getPath());
            return null;
        }

        return files[mRandom.nextInt(files.length)];
    }

    private boolean saveBitmapToFile(Bitmap bitmap, File file) {
        try (FileOutputStream fos = new FileOutputStream(file)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 90, fos);
            fos.flush();
            return true;
        } catch (IOException e) {
            Log.e(TAG, "Error saving bitmap to file", e);
            return false;
        }
    }

    private void scheduleWallpaperChange() {
        if (mDestroyed.get() || !mEnabled) {
            return;
        }

        cancelPendingWallpaperChange();

        final int delay = mChangeOn == 0 ? SCREEN_ON_DELAY : SCREEN_OFF_DELAY;

        mPendingWallpaperChange = () -> {
            mPendingWallpaperChange = null;
            if (!mDestroyed.get() && mEnabled && mExecutor != null && !mExecutor.isShutdown()) {
                mExecutor.execute(this::changeWallpaper);
            }
        };

        mHandler.postDelayed(mPendingWallpaperChange, delay);
    }

    private void changeWallpaper() {
        if (mDestroyed.get() || !mEnabled) {
            return;
        }

        Bitmap bitmap = null;

        try {
            if (mWallpaperSource == 2) {
                File localFile = getLocalWallpaper();
                if (localFile != null) {
                    bitmap = decodeBoundedBitmap(localFile);
                }
            } else {
                File[] cachedFiles = mCacheDir.listFiles();
                if (cachedFiles == null || cachedFiles.length == 0) {
                    if (shouldDownload()) {
                        bitmap = downloadWallpaper();
                    }
                } else {
                    if (mCurrentIndex >= cachedFiles.length) {
                        mCurrentIndex = 0;
                    }
                    File wallpaperFile = cachedFiles[mCurrentIndex];
                    mCurrentIndex++;

                    bitmap = decodeBoundedBitmap(wallpaperFile);
                    if (bitmap != null) {
                        wallpaperFile.delete();
                        if (!mDestroyed.get() && mEnabled && !mExecutor.isShutdown()) {
                            mExecutor.execute(this::preFetchWallpapers);
                        }
                    } else {
                        Log.e(TAG, "Failed to decode cached wallpaper");
                    }
                }
            }

            if (bitmap != null && !mDestroyed.get() && mEnabled) {
                setWallpaperFromBitmap(bitmap);
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM changing wallpaper", e);
        } catch (Exception e) {
            Log.e(TAG, "Error changing wallpaper", e);
        } finally {
            if (bitmap != null) {
                bitmap.recycle();
            }
        }
    }

    private void setWallpaperFromBitmap(Bitmap bitmap) {
        if (mDestroyed.get() || mWallpaperManager == null) {
            return;
        }

        try {
            int flags = getWallpaperFlags();
            mWallpaperManager.setBitmap(bitmap, null, false, flags);
        } catch (IOException e) {
            Log.e(TAG, "Error setting wallpaper", e);
        }
    }

    private int getWallpaperFlags() {
        switch (mWallpaperTarget) {
            case TARGET_LOCK_SCREEN:
                return WallpaperManager.FLAG_LOCK;
            case TARGET_HOME_SCREEN:
                return WallpaperManager.FLAG_SYSTEM;
            case TARGET_BOTH:
                return WallpaperManager.FLAG_LOCK | WallpaperManager.FLAG_SYSTEM;
            default:
                return WallpaperManager.FLAG_LOCK;
        }
    }

    private void cleanOldCache() {
        File[] cachedFiles = mCacheDir.listFiles();
        if (cachedFiles == null || cachedFiles.length <= MAX_CACHE_SIZE) {
            return;
        }

        java.util.Arrays.sort(cachedFiles, (f1, f2) ->
                Long.compare(f1.lastModified(), f2.lastModified()));

        int toDelete = cachedFiles.length - MAX_CACHE_SIZE;
        for (int i = 0; i < toDelete; i++) {
            cachedFiles[i].delete();
        }
    }

    private void clearCache() {
        File[] cachedFiles = mCacheDir.listFiles();
        if (cachedFiles != null) {
            for (File file : cachedFiles) {
                file.delete();
            }
        }
        mCurrentIndex = 0;
    }

    private class ScreenStateReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mDestroyed.get() || !mEnabled || intent == null || intent.getAction() == null) {
                return;
            }

            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action) && mChangeOn == 0) {
                scheduleWallpaperChange();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action) && mChangeOn == 1) {
                scheduleWallpaperChange();
            } else if (Intent.ACTION_USER_PRESENT.equals(action) && mChangeOn == 0) {
                cancelPendingWallpaperChange();
            }
        }
    }
}
