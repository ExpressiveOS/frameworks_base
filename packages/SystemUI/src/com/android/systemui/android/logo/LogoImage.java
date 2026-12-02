/*
 * Copyright (C) 2018-2025 crDroid Android Project
 * Copyright (C) 2018-2019 AICP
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

package com.android.systemui.android.logo;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.AttributeSet;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;

import com.android.settingslib.Utils;
import com.android.settingslib.drawable.CircleFramedDrawable;

import com.android.systemui.Dependency;
import com.android.systemui.plugins.DarkIconDispatcher;
import com.android.systemui.plugins.DarkIconDispatcher.DarkReceiver;
import com.android.systemui.res.R;
import com.android.systemui.settings.UserTracker;

import java.util.ArrayList;
import java.util.concurrent.ForkJoinPool;

public abstract class LogoImage extends ImageView implements DarkReceiver {

    private static final String TAG = "LogoImage";

    public static final int LOGO_STYLE_CUSTOM = 34;

    private Context mContext;

    private boolean mAttached;

    private boolean mShowLogo;
    public int mLogoPosition;
    private int mLogoStyle;
    private int mTintColor = Color.WHITE;
    private int mLogoColor;
    private int mLogoColorCustom;

    private String mCustomImagePath;
    private String mCurrentCustomImagePath;
    private String mFailedCustomImagePath;
    private boolean mCustomImageLoaded = false;
    private boolean mCustomImageLoading = false;
    private int mCustomImageLoadGen = 0;
    private Drawable mCustomImageDrawable = null;

    private ContentObserver mSettingsObserver;
    private UserTracker.Callback mUserSwitchCallback;
    private final Runnable mUpdateSettingsRunnable = this::updateSettings;

    private boolean mUserUnlocked = false;
    private BroadcastReceiver mUserUnlockedReceiver;
    private boolean mReceiverRegistered = false;

    public LogoImage(Context context) {
        this(context, null);
    }

    public LogoImage(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public LogoImage(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        mContext = context;
    }

    protected abstract boolean isLogoVisible();

    private boolean isUserUnlocked() {
        try {
            UserManager um = (UserManager) mContext.getSystemService(Context.USER_SERVICE);
            return um != null && um.isUserUnlocked();
        } catch (Exception e) {
            Log.w(TAG, "Could not query UserManager lock state, assuming locked", e);
            return false;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAttached) return;
        mAttached = true;

        mUserUnlocked = isUserUnlocked();

        mSettingsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                super.onChange(selfChange);
                if (mUserUnlocked) {
                    updateSettings();
                } else {
                    Log.d(TAG, "Settings changed but user is locked, deferring");
                }
            }
        };

        final ContentResolver resolver = mContext.getContentResolver();
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUS_BAR_LOGO),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUS_BAR_LOGO_POSITION),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUS_BAR_LOGO_STYLE),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUS_BAR_LOGO_COLOR),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUS_BAR_LOGO_COLOR_PICKER),
                false, mSettingsObserver, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUS_BAR_LOGO_CUSTOM_IMAGE_URI),
                false, mSettingsObserver, UserHandle.USER_ALL);

        Dependency.get(DarkIconDispatcher.class).addDarkReceiver(this);

        mUserSwitchCallback = new UserTracker.Callback() {
            @Override
            public void onUserChanged(int newUser, Context userContext) {
                mUserUnlocked = isUserUnlocked();
                mFailedCustomImagePath = null;
                mCustomImageLoaded = false;
                mCustomImageDrawable = null;
                updateSettings();
            }
        };
        UserTracker userTracker = Dependency.get(UserTracker.class);
        if (userTracker != null) {
            userTracker.addCallback(mUserSwitchCallback, mContext.getMainExecutor());
        }

        if (mUserUnlocked) {
            updateSettings();
        } else {
            Log.w(TAG, "CE storage locked on attach, deferring settings load until unlock");
            setImageDrawable(null);
            setVisibility(View.GONE);
            registerUserUnlockedReceiver();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (!mAttached) return;
        mAttached = false;
        mCustomImageLoadGen++;
        mCustomImageLoading = false;
        removeCallbacks(mUpdateSettingsRunnable);

        if (mSettingsObserver != null) {
            mContext.getContentResolver().unregisterContentObserver(mSettingsObserver);
        }
        Dependency.get(DarkIconDispatcher.class).removeDarkReceiver(this);
        UserTracker userTracker = Dependency.get(UserTracker.class);
        if (userTracker != null && mUserSwitchCallback != null) {
            userTracker.removeCallback(mUserSwitchCallback);
            mUserSwitchCallback = null;
        }

        unregisterUserUnlockedReceiver();

        mCustomImageDrawable = null;
        mCustomImageLoaded = false;
    }

    private void registerUserUnlockedReceiver() {
        if (mReceiverRegistered) return;

        mUserUnlockedReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!Intent.ACTION_USER_UNLOCKED.equals(intent.getAction())) return;

                Log.d(TAG, "User unlocked, initialising logo settings");
                mUserUnlocked = true;

                unregisterUserUnlockedReceiver();

                post(mUpdateSettingsRunnable);
            }
        };

        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
            mContext.registerReceiver(mUserUnlockedReceiver, filter);
            mReceiverRegistered = true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to register user unlocked receiver", e);
            mUserUnlockedReceiver = null;
        }
    }

    private void unregisterUserUnlockedReceiver() {
        if (!mReceiverRegistered || mUserUnlockedReceiver == null) return;
        try {
            mContext.unregisterReceiver(mUserUnlockedReceiver);
        } catch (Exception e) {
            Log.w(TAG, "Error unregistering user unlocked receiver", e);
        } finally {
            mUserUnlockedReceiver = null;
            mReceiverRegistered = false;
        }
    }

    @Override
    public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
        mTintColor = DarkIconDispatcher.getTint(areas, this, tint);
        if (mShowLogo && isLogoVisible()) {
            updateLogo();
        }
    }

    public void updateLogo() {
        if (mLogoStyle == LOGO_STYLE_CUSTOM) {
            updateCustomLogo();
            return;
        }
        Drawable drawable = null;
        switch (mLogoStyle) {
            case 0:
            default:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_expressiveos_logo);
                break;
            case 1:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_android_logo);
                break;
            case 2:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_adidas);
                break;
            case 3:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_alien);
                break;
            case 4:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_apple_logo);
                break;
            case 5:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_avengers);
                break;
            case 6:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_batman);
                break;
            case 7:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_batman_tdk);
                break;
            case 8:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_beats);
                break;
            case 9:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_biohazard);
                break;
            case 10:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_blackberry);
                break;
            case 11:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_cannabis);
                break;
            case 12:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_emoticon_cool);
                break;
            case 13:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_emoticon_devil);
                break;
            case 14:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_fire);
                break;
            case 15:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_heart);
                break;
            case 16:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_nike);
                break;
            case 17:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_pac_man);
                break;
            case 18:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_puma);
                break;
            case 19:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_rog);
                break;
            case 20:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_spiderman);
                break;
            case 21:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_superman);
                break;
            case 22:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_windows);
                break;
            case 23:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_xbox);
                break;
            case 24:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_ghost);
                break;
            case 25:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_ninja);
                break;
            case 26:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_robot);
                break;
            case 27:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_ironman);
                break;
            case 28:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_captain_america);
                break;
            case 29:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_flash);
                break;
            case 30:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_tux_logo);
                break;
            case 31:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_ubuntu_logo);
                break;
            case 32:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_mint_logo);
                break;
            case 33:
                drawable = mContext.getResources().getDrawable(R.drawable.ic_amogus);
                break;
        }

        if (drawable == null) return;
        drawable = drawable.mutate();

        clearColorFilter();
        setImageTintList(null);
        if (mLogoColor == 0) {
            drawable.setTint(mTintColor);
        } else if (mLogoColor == 1) {
            ColorStateList colorAccent = Utils.getColorAccent(mContext);
            setImageTintList(colorAccent);
        } else {
            setColorFilter(mLogoColorCustom, PorterDuff.Mode.SRC_IN);
        }
        setImageDrawable(drawable);
    }

    private void updateCustomLogo() {
        if (mCustomImagePath == null || mCustomImagePath.isEmpty()) {
            mCurrentCustomImagePath = null;
            mFailedCustomImagePath = null;
            mCustomImageLoaded = false;
            mCustomImageDrawable = null;
        } else if (!mCustomImagePath.equals(mCurrentCustomImagePath)) {
            mCurrentCustomImagePath = mCustomImagePath;
            mFailedCustomImagePath = null;
            mCustomImageLoaded = false;
            mCustomImageDrawable = null;
            mCustomImageLoadGen++;
            mCustomImageLoading = false;
        }

        if (mCustomImageDrawable != null) {
            clearColorFilter();
            setImageTintList(null);
            setImageDrawable(mCustomImageDrawable);
            return;
        }

        if (!mCustomImageLoaded && !mCustomImageLoading
                && mCurrentCustomImagePath != null
                && !mCurrentCustomImagePath.equals(mFailedCustomImagePath)) {
            loadCustomImageAsync(mCurrentCustomImagePath, ++mCustomImageLoadGen);
        }

        Drawable fallback = mContext.getResources().getDrawable(R.drawable.ic_android_logo);
        if (fallback != null) {
            fallback = fallback.mutate();
            clearColorFilter();
            setImageTintList(null);
            fallback.setTint(mTintColor);
            setImageDrawable(fallback);
        }
    }

    private void loadCustomImageAsync(final String path, final int generation) {
        if (path == null || path.isEmpty() || !mUserUnlocked) {
            return;
        }
        final int targetSize = Math.max(1, (int) mContext.getResources()
                .getDimension(R.dimen.status_bar_system_icons_height));
        mCustomImageLoading = true;
        ForkJoinPool.commonPool().execute(() -> {
            Drawable resultDrawable = null;
            Bitmap bitmap = null;
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    int inSampleSize = 1;
                    while ((opts.outWidth / (inSampleSize * 2)) >= targetSize
                            && (opts.outHeight / (inSampleSize * 2)) >= targetSize) {
                        inSampleSize *= 2;
                    }
                    opts.inJustDecodeBounds = false;
                    opts.inSampleSize = inSampleSize;
                    bitmap = BitmapFactory.decodeFile(path, opts);
                    if (bitmap != null) {
                        resultDrawable = new CircleFramedDrawable(bitmap, targetSize);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Error loading custom logo image", e);
            } finally {
                if (bitmap != null) {
                    bitmap.recycle();
                }
            }
            final Drawable decoded = resultDrawable;
            post(() -> {
                if (!mAttached || generation != mCustomImageLoadGen) {
                    return;
                }
                mCustomImageLoading = false;
                if (decoded != null) {
                    mCustomImageDrawable = decoded;
                    mCustomImageLoaded = true;
                    mFailedCustomImagePath = null;
                    if (mShowLogo && isLogoVisible() && mLogoStyle == LOGO_STYLE_CUSTOM) {
                        clearColorFilter();
                        setImageTintList(null);
                        setImageDrawable(decoded);
                    }
                } else {
                    Log.w(TAG, "Failed to decode custom logo bitmap: " + path);
                    mCustomImageLoaded = false;
                    mCustomImageDrawable = null;
                    mFailedCustomImagePath = path;
                }
            });
        });
    }

    public void updateSettings() {
        if (!mUserUnlocked) {
            Log.d(TAG, "updateSettings() skipped - CE storage locked");
            return;
        }

        try {
            mShowLogo = Settings.System.getIntForUser(mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_LOGO, 0,
                    UserHandle.USER_CURRENT) != 0;
            mLogoPosition = Settings.System.getIntForUser(mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_LOGO_POSITION, 0,
                    UserHandle.USER_CURRENT);
            mLogoStyle = Settings.System.getIntForUser(mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_LOGO_STYLE, 0,
                    UserHandle.USER_CURRENT);
            mLogoColor = Settings.System.getIntForUser(mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_LOGO_COLOR, 0,
                    UserHandle.USER_CURRENT);
            mLogoColorCustom = Settings.System.getIntForUser(mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_LOGO_COLOR_PICKER,
                    mContext.getColor(com.android.internal.R.color.materialColorPrimary),
                    UserHandle.USER_CURRENT);

            String newCustomPath = Settings.System.getStringForUser(
                    mContext.getContentResolver(),
                    Settings.System.STATUS_BAR_LOGO_CUSTOM_IMAGE_URI,
                    UserHandle.USER_CURRENT);
            if ((newCustomPath == null && mCustomImagePath != null)
                    || (newCustomPath != null && !newCustomPath.equals(mCustomImagePath))) {
                mCustomImageLoaded = false;
                mCustomImageLoading = false;
                mCustomImageLoadGen++;
                mFailedCustomImagePath = null;
                mCustomImageDrawable = null;
            }
            mCustomImagePath = newCustomPath;

        } catch (Exception e) {
            Log.e(TAG, "Error reading logo settings from CE storage", e);
            setImageDrawable(null);
            setVisibility(View.GONE);
            return;
        }

        if (!mShowLogo || !isLogoVisible()) {
            setImageDrawable(null);
            setVisibility(View.GONE);
            return;
        }

        updateLogo();
        setVisibility(View.VISIBLE);
    }
}
