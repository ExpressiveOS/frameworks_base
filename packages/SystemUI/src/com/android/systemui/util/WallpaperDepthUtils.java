/*
 * Copyright (C) 2023-2024 The risingOS Android Project
 * Copyright (C) 2026 MistOS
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
package com.android.systemui.util;

import static com.android.systemui.statusbar.StatusBarState.KEYGUARD;

import android.app.WallpaperManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.Point;
import android.graphics.Rect;
import android.net.Uri;
import java.io.FileDescriptor;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.system.Os;
import android.system.OsConstants;
import android.util.DisplayMetrics;
import android.util.MathUtils;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.android.internal.annotations.VisibleForTesting;
import com.android.systemui.Dependency;
import com.android.systemui.media.MediaViewController;
import com.android.systemui.scene.shared.flag.SceneContainerFlag;
import com.android.systemui.statusbar.phone.ScrimController;
import com.android.systemui.statusbar.phone.ScrimState;
import com.android.systemui.tuner.TunerService;

import java.io.File;

public class WallpaperDepthUtils {

    private static final String WALLPAPER_DEPTH_KEY = "system:depth_wallpaper_subject_image_uri";
    private static final String WALLPAPER_DEPTH_ENABLED_KEY = "system:depth_wallpaper_enabled";
    private static final String WALLPAPER_DEPTH_OPACITY_KEY = "system:depth_wallpaper_opacity";
    private static final String WALLPAPER_DEPTH_OFFSET_X_KEY = "system:depth_wallpaper_offset_x";
    private static final String WALLPAPER_DEPTH_OFFSET_Y_KEY = "system:depth_wallpaper_offset_y";
    private static final String WALLPAPER_DEPTH_BOTTOM_FADE_KEY = "system:depth_wallpaper_bottom_fade";
    private static final String WALLPAPER_DEPTH_FADE_CURVE_KEY = "system:depth_wallpaper_fade_curve";
    private static final String WALLPAPER_DEPTH_BOTTOM_INSET_KEY = "system:depth_wallpaper_bottom_inset";
    private static final String WALLPAPER_DEPTH_SPATIAL_KEY = "system:depth_wallpaper_spatial_effect";

    private static final String TAG = "WallpaperDepthUtils";

    private static final int DEFAULT_FADE_CURVE_PERCENT = 50;
    private static final int DEFAULT_BOTTOM_FADE_DP = 100;
    private static final int DEFAULT_BOTTOM_INSET_DP = 180;
    private static final int MIN_DECODE_BOUND = 1024;
    private static final int MAX_DECODE_BOUND = 4096;

    private static WallpaperDepthUtils instance;
    private FrameLayout mLockScreenBackground;
    private FrameLayout mLockScreenSubject;

    private final Context mContext;
    private final ScrimController mScrimController;
    private final TunerService mTunerService;
    private final SpatialEffectController mSpatialEffectController;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WallpaperDepthLoader");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final AtomicInteger mLoadGeneration = new AtomicInteger(0);

    private boolean mDWallpaperEnabled;
    private boolean mSpatialEffectEnabled;
    private int mDWallOpacity = 255;
    private String mWallpaperSubjectPath;
    private boolean mDozing;
    private boolean mBouncerShowing;
    private boolean mGlanceableHubShowing;
    private boolean mDynamicBarExpanded;
    private boolean mWallpaperLoaded = false;
    private String mPreviousWallpaperPath;
    private Bitmap mWallpaperBitmap;
    private Bitmap mBackgroundBitmap;
    private int mOffsetX;
    private int mOffsetY;
    private boolean mUnlocking;

    private int mBottomFadeDp = DEFAULT_BOTTOM_FADE_DP;
    private int mFadeCurvePercent = DEFAULT_FADE_CURVE_PERCENT;
    private int mBottomInsetDp = DEFAULT_BOTTOM_INSET_DP;

    private WallpaperDepthUtils(Context context, ScrimController scrimController) {
        mContext = context.getApplicationContext();
        mScrimController = scrimController;
        mTunerService = Dependency.get(TunerService.class);
        mSpatialEffectController = new SpatialEffectController(mContext);
        if (mTunerService != null) {
            mTunerService.addTunable(mTunable, WALLPAPER_DEPTH_KEY,
                    WALLPAPER_DEPTH_ENABLED_KEY, WALLPAPER_DEPTH_OPACITY_KEY,
                    WALLPAPER_DEPTH_OFFSET_X_KEY, WALLPAPER_DEPTH_OFFSET_Y_KEY,
                    WALLPAPER_DEPTH_BOTTOM_FADE_KEY, WALLPAPER_DEPTH_FADE_CURVE_KEY,
                    WALLPAPER_DEPTH_BOTTOM_INSET_KEY, WALLPAPER_DEPTH_SPATIAL_KEY);
        }

        mLockScreenBackground = new FrameLayout(mContext) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                return false;
            }
        };
        FrameLayout.LayoutParams bgLp = new FrameLayout.LayoutParams(-1, -1);
        mLockScreenBackground.setLayoutParams(bgLp);
        mLockScreenBackground.setClickable(false);
        mLockScreenBackground.setLongClickable(false);
        mLockScreenBackground.setFocusable(false);
        mLockScreenBackground.setFocusableInTouchMode(false);
        mLockScreenBackground.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        mLockScreenSubject = new FrameLayout(mContext) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                return false;
            }

            @Override
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                updateDepthWallpaperVisibility();
                updateSpatialEffectActive();
            }

            @Override
            protected void onDetachedFromWindow() {
                super.onDetachedFromWindow();
                animate().cancel();
                if (mLockScreenBackground != null) {
                    mLockScreenBackground.animate().cancel();
                }
                if (mSpatialEffectController != null) {
                    mSpatialEffectController.setActive(false);
                }
            }
        };

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        mLockScreenSubject.setLayoutParams(lp);
        mLockScreenSubject.setClickable(false);
        mLockScreenSubject.setLongClickable(false);
        mLockScreenSubject.setFocusable(false);
        mLockScreenSubject.setFocusableInTouchMode(false);
        mLockScreenSubject.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        mSpatialEffectController.attachBackgroundView(mLockScreenBackground);
        mSpatialEffectController.attachSubjectView(mLockScreenSubject);

        mLockScreenSubject.addOnLayoutChangeListener((v, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            int height = bottom - top;
            int oldWidth = oldRight - oldLeft;
            int oldHeight = oldBottom - oldTop;
            if (width != oldWidth || height != oldHeight) {
                updateDepthWallpaperVisibility();
            }
        });
    }

    public static synchronized WallpaperDepthUtils getInstance(
            Context context, ScrimController scrimController) {
        if (instance == null) {
            instance = new WallpaperDepthUtils(context, scrimController);
        }
        return instance;
    }

    public static synchronized WallpaperDepthUtils get() {
        return instance;
    }

    @VisibleForTesting
    public static synchronized void resetForTesting() {
        if (instance != null) {
            instance.detachViewsFromParent();
            instance.onDetachedFromWindow();
            instance = null;
        }
    }

    /**
     * Detaches {@code mLockScreenBackground} first and {@code mLockScreenSubject} second from
     * their current parent {@link ViewGroup}s without re-entrant child-array mutations.
     */
    public void detachViewsFromParent() {
        detachFromParent(mLockScreenBackground);
        detachFromParent(mLockScreenSubject);
    }

    private static void detachFromParent(View view) {
        if (view == null) {
            return;
        }
        ViewParent parent = view.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(view);
        }
    }

    /**
     * Attaches depth wallpaper layers into {@code SceneWindowRootView}: background at index 0
     * (behind {@code MediaArtScrim} and {@code SceneContainer}) and subject immediately after
     * {@code sceneContainerView} (above lockscreen clock, below {@code SharedNotificationContainer}).
     */
    public void attachToSceneWindowRoot(ViewGroup root, View sceneContainerView) {
        if (root == null) {
            return;
        }
        detachViewsFromParent();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        if (mLockScreenBackground != null) {
            root.addView(mLockScreenBackground, 0);
        }
        if (mLockScreenSubject != null) {
            int sceneIndex = (sceneContainerView != null && sceneContainerView.getParent() == root)
                    ? root.indexOfChild(sceneContainerView)
                    : -1;
            int insertIndex = sceneIndex >= 0
                    ? Math.min(sceneIndex + 1, root.getChildCount())
                    : root.getChildCount();
            root.addView(mLockScreenSubject, insertIndex);
        }
    }

    /**
     * Attaches depth wallpaper layers into legacy {@code NotificationShadeWindowView}:
     * background immediately behind {@code R.id.keyguard_root_view} and subject immediately
     * after {@code R.id.keyguard_root_view}.
     */
    public void attachToLegacyShadeRoot(ViewGroup root) {
        if (root == null) {
            return;
        }
        detachViewsFromParent();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        View keyguardRootView = root.findViewById(
                com.android.systemui.res.R.id.keyguard_root_view);
        if (mLockScreenBackground != null) {
            int keyguardIndex = (keyguardRootView != null && keyguardRootView.getParent() == root)
                    ? root.indexOfChild(keyguardRootView)
                    : -1;
            root.addView(mLockScreenBackground, Math.max(0, keyguardIndex));
        }
        if (mLockScreenSubject != null) {
            int keyguardIndex = (keyguardRootView != null && keyguardRootView.getParent() == root)
                    ? root.indexOfChild(keyguardRootView)
                    : -1;
            int insertIndex = keyguardIndex >= 0
                    ? Math.min(keyguardIndex + 1, root.getChildCount())
                    : Math.min(1, root.getChildCount());
            root.addView(mLockScreenSubject, insertIndex);
        }
    }

    public void onUnlockStarted() {
        mUnlocking = true;
        hideDepthWallpaperImmediate();
        updateSpatialEffectActive();
    }

    public void onUnlockCancelled() {
        mUnlocking = false;
        updateDepthWallpaperVisibility();
        updateSpatialEffectActive();
    }

    public void onUnlockCompleted() {
        mUnlocking = false;
        updateSpatialEffectActive();
    }

    public void onDozingChanged(boolean dozing) {
        if (mDozing == dozing) {
            return;
        }
        mDozing = dozing;
        if (mDozing) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    public void onBouncerShowingChanged(boolean showing) {
        if (mBouncerShowing == showing) {
            return;
        }
        mBouncerShowing = showing;
        if (mBouncerShowing) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    public void setDynamicBarExpanded(boolean expanded) {
        if (mDynamicBarExpanded == expanded) {
            return;
        }
        mDynamicBarExpanded = expanded;
        if (expanded) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    public void onGlanceableHubShowingChanged(boolean showing) {
        if (mGlanceableHubShowing == showing) {
            return;
        }
        mGlanceableHubShowing = showing;
        if (mGlanceableHubShowing) {
            hideDepthWallpaper();
        } else {
            updateDepthWallpaperVisibility();
        }
        updateSpatialEffectActive();
    }

    private final TunerService.Tunable mTunable = new TunerService.Tunable() {
        @Override
        public void onTuningChanged(String key, String newValue) {
            switch (key) {
                case WALLPAPER_DEPTH_ENABLED_KEY:
                    mDWallpaperEnabled = TunerService.parseIntegerSwitch(newValue, false);
                    updateDepthWallpaper(true);
                    updateSpatialEffectActive();
                    break;

                case WALLPAPER_DEPTH_KEY:
                    mPreviousWallpaperPath = mWallpaperSubjectPath;
                    mWallpaperSubjectPath = newValue;
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_OPACITY_KEY:
                    int opacity = TunerService.parseInteger(newValue, 100);
                    mDWallOpacity = Math.round(opacity * 2.55f);
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_OFFSET_X_KEY:
                    mOffsetX = TunerService.parseInteger(newValue, 0);
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_OFFSET_Y_KEY:
                    mOffsetY = TunerService.parseInteger(newValue, 0);
                    updateDepthWallpaper(true);
                    break;

                case WALLPAPER_DEPTH_BOTTOM_FADE_KEY:
                    mBottomFadeDp = TunerService.parseInteger(
                            newValue, DEFAULT_BOTTOM_FADE_DP);
                    applyBottomFade();
                    break;

                case WALLPAPER_DEPTH_FADE_CURVE_KEY:
                    mFadeCurvePercent = TunerService.parseInteger(
                            newValue, DEFAULT_FADE_CURVE_PERCENT);
                    applyFadeCurve();
                    break;

                case WALLPAPER_DEPTH_BOTTOM_INSET_KEY:
                    mBottomInsetDp = TunerService.parseInteger(
                            newValue, DEFAULT_BOTTOM_INSET_DP);
                    applyBottomInset();
                    break;

                case WALLPAPER_DEPTH_SPATIAL_KEY:
                    mSpatialEffectEnabled =
                            TunerService.parseIntegerSwitch(newValue, false);
                    updateSpatialEffectActive();
                    break;

                default:
                    break;
            }
        }
    };

    public void setSubjectAlpha(float subjectAlpha) {
        if (mLockScreenSubject == null) {
            return;
        }
        mLockScreenSubject.post(() -> mLockScreenSubject.setAlpha(subjectAlpha));
    }

    private void applyBottomFade() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setFadeHeightPx(dpToPx(mBottomFadeDp));
        }
    }

    private void applyBottomInset() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setBottomInsetPx(dpToPx(mBottomInsetDp));
        }
    }

    private void applyFadeCurve() {
        if (mLockScreenSubject == null) {
            return;
        }
        Drawable background = mLockScreenSubject.getBackground();
        if (background instanceof FadeBottomDrawable) {
            ((FadeBottomDrawable) background)
                    .setFadeCurveExponent(computeFadeCurveExponent());
        }
    }

    private float computeFadeCurveExponent() {
        float percent = MathUtils.constrain(mFadeCurvePercent, 0, 100) / 100f;
        return 0.2f + percent * 0.8f;
    }

    private int dpToPx(int dp) {
        DisplayMetrics displayMetrics =
                mContext.getResources().getDisplayMetrics();
        return Math.round(dp * displayMetrics.density);
    }

    public void updateDepthWallpaper() {
        updateDepthWallpaper(false);
    }

    public FrameLayout getDepthWallpaperView() {
        return mLockScreenSubject;
    }

    public FrameLayout getBackgroundView() {
        return mLockScreenBackground;
    }

    private boolean isDWallpaperEnabled() {
        return mDWallpaperEnabled
                && mWallpaperSubjectPath != null
                && !mWallpaperSubjectPath.isEmpty();
    }

    private boolean isLandscape() {
        try {
            WindowManager wm = mContext.getSystemService(WindowManager.class);
            if (wm != null) {
                Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                if (bounds != null && bounds.width() > bounds.height()) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }

        try {
            Display display = mContext.getDisplay();
            if (display != null) {
                int rotation = display.getRotation();
                if (rotation == Surface.ROTATION_90
                        || rotation == Surface.ROTATION_270) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }

        if (mLockScreenSubject != null && mLockScreenSubject.isAttachedToWindow()) {
            int w = mLockScreenSubject.getWidth();
            int h = mLockScreenSubject.getHeight();
            if (w > 0 && h > 0 && w > h) {
                return true;
            }
        }

        return mContext.getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean canShowDepthWallpaper() {
        boolean onKeyguard = (!SceneContainerFlag.isEnabled() && mScrimController != null)
                ? mScrimController.getState() == ScrimState.KEYGUARD
                : (ScrimUtils.get().isKeyguardShowing()
                        && !ScrimUtils.get().isPulsing()
                        && ScrimUtils.get().isPanelFullyCollapsed());
        MediaViewController mediaViewController = MediaViewController.getOrNull();
        boolean albumArtVisible = mediaViewController != null && mediaViewController.albumArtVisible();
        // Only show on KEYGUARD state when bouncer is NOT showing
        return mLockScreenSubject != null
                && isDWallpaperEnabled()
                && !mDozing
                && !mBouncerShowing
                && !mGlanceableHubShowing
                && !mDynamicBarExpanded
                && !mUnlocking
                && onKeyguard
                && !isLandscape()
                && !albumArtVisible;
    }

    public void updateDepthWallpaperVisibility() {
        if (mLockScreenSubject == null || !isDWallpaperEnabled()) {
            return;
        }

        int subjectVisibility =
                canShowDepthWallpaper() ? View.VISIBLE : View.GONE;

        if (mLockScreenSubject.getVisibility() == subjectVisibility
                && (mLockScreenBackground == null
                || mLockScreenBackground.getVisibility() == subjectVisibility)) {
            return;
        }

        mLockScreenSubject.post(() -> {
            mLockScreenSubject.setVisibility(subjectVisibility);

            if (mLockScreenBackground != null) {
                mLockScreenBackground.setVisibility(subjectVisibility);
            }

            if (subjectVisibility == View.VISIBLE) {
                mLockScreenSubject.invalidate();

                if (mLockScreenBackground != null) {
                    mLockScreenBackground.invalidate();
                }
            }
        });

        updateSpatialEffectActive();
    }

    public void hideDepthWallpaper() {
        if (mLockScreenSubject == null
                || mLockScreenSubject.getVisibility() == View.GONE) {
            return;
        }

        mLockScreenSubject.post(() -> {
            mLockScreenSubject.setVisibility(View.GONE);

            if (mLockScreenBackground != null) {
                mLockScreenBackground.setVisibility(View.GONE);
            }
        });

        updateSpatialEffectActive();
    }

    public void hideDepthWallpaperImmediate() {
        if (mLockScreenSubject == null) {
            return;
        }

        mLockScreenSubject.post(() -> {
            mLockScreenSubject.animate().cancel();

            if (mLockScreenBackground != null) {
                mLockScreenBackground.animate().cancel();
            }

            mLockScreenSubject.animate()
                    .alpha(0f)
                    .setDuration(120)
                    .withEndAction(() -> {
                        mLockScreenSubject.setVisibility(View.GONE);
                        mLockScreenSubject.setAlpha(1f);

                        if (mLockScreenBackground != null) {
                            mLockScreenBackground.setVisibility(View.GONE);
                            mLockScreenBackground.setAlpha(1f);
                        }
                    })
                    .start();

            if (mLockScreenBackground != null) {
                mLockScreenBackground.animate()
                        .alpha(0f)
                        .setDuration(120)
                        .start();
            }
        });

        updateSpatialEffectActive();
    }

    private void updateSpatialEffectActive() {
        if (mSpatialEffectController == null) {
            return;
        }

        boolean active = mSpatialEffectEnabled
                && mLockScreenSubject != null
                && mLockScreenSubject.isAttachedToWindow()
                && canShowDepthWallpaper();
        mSpatialEffectController.setActive(active);
    }

    public Bitmap getResizedBitmap(
            Bitmap wallpaperBitmap, float xOffsetDp, float yOffsetDp) {
        if (wallpaperBitmap == null
                || wallpaperBitmap.getWidth() <= 0
                || wallpaperBitmap.getHeight() <= 0) {
            return null;
        }
        WindowManager wm = mContext.getSystemService(WindowManager.class);
        if (wm == null) {
            return null;
        }
        Rect displayBounds = wm.getCurrentWindowMetrics().getBounds();

        DisplayMetrics displayMetrics =
                mContext.getResources().getDisplayMetrics();

        int targetWidth = Math.min(displayBounds.width(), displayBounds.height());
        int targetHeight = Math.max(displayBounds.width(), displayBounds.height());
        if (targetWidth <= 0 || targetHeight <= 0) {
            return null;
        }

        float xOffsetPx = xOffsetDp * displayMetrics.density;
        float yOffsetPx = yOffsetDp * displayMetrics.density;

        float ratioW = targetWidth
                / (float) wallpaperBitmap.getWidth();
        float ratioH = targetHeight
                / (float) wallpaperBitmap.getHeight();

        int desiredHeight = Math.round(
                Math.max(ratioH, ratioW) * wallpaperBitmap.getHeight());
        int desiredWidth = Math.round(
                Math.max(ratioH, ratioW) * wallpaperBitmap.getWidth());

        desiredHeight = Math.max(desiredHeight, 1);
        desiredWidth = Math.max(desiredWidth, 1);

        Bitmap scaledWallpaperBitmap = Bitmap.createScaledBitmap(
                wallpaperBitmap, desiredWidth, desiredHeight, true);

        int xPixelShift = Math.max(
                (desiredWidth - targetWidth) / 2, 0)
                - Math.round(xOffsetPx);

        int yPixelShift = Math.max(
                (desiredHeight - targetHeight) / 2, 0)
                - Math.round(yOffsetPx);

        int cropX = Math.max(0, Math.min(xPixelShift, scaledWallpaperBitmap.getWidth() - 1));
        int cropY = Math.max(0, Math.min(yPixelShift, scaledWallpaperBitmap.getHeight() - 1));
        int cropWidth = Math.min(targetWidth, scaledWallpaperBitmap.getWidth() - cropX);
        int cropHeight = Math.min(targetHeight, scaledWallpaperBitmap.getHeight() - cropY);
        if (cropWidth <= 0 || cropHeight <= 0) {
            if (scaledWallpaperBitmap != wallpaperBitmap && !scaledWallpaperBitmap.isRecycled()) {
                scaledWallpaperBitmap.recycle();
            }
            return null;
        }

        Bitmap croppedBitmap = Bitmap.createBitmap(
                scaledWallpaperBitmap,
                cropX,
                cropY,
                cropWidth,
                cropHeight);

        if (scaledWallpaperBitmap != wallpaperBitmap
                && scaledWallpaperBitmap != croppedBitmap
                && !scaledWallpaperBitmap.isRecycled()) {
            scaledWallpaperBitmap.recycle();
        }

        return croppedBitmap;
    }

    private Bitmap cropToDisplay(Bitmap bitmap, int origWidth, int origHeight) {
        if (bitmap == null || bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) {
            return bitmap;
        }
        WindowManager wmService = mContext.getSystemService(WindowManager.class);
        if (wmService == null) {
            return bitmap;
        }
        Rect displayBounds = wmService.getCurrentWindowMetrics().getBounds();
        int targetWidth = Math.min(displayBounds.width(), displayBounds.height());
        int targetHeight = Math.max(displayBounds.width(), displayBounds.height());
        if (targetWidth <= 0 || targetHeight <= 0) {
            return bitmap;
        }

        WallpaperManager wm = WallpaperManager.getInstance(mContext);
        if (wm == null) {
            return bitmap;
        }

        int which = (wm.getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0)
                ? WallpaperManager.FLAG_LOCK
                : WallpaperManager.FLAG_SYSTEM;

        try {
            List<Rect> crops = wm.getBitmapCrops(
                    List.of(new Point(targetWidth, targetHeight)), which, false);
            if (crops != null && !crops.isEmpty() && crops.get(0) != null) {
                Rect wallpaperFrame = crops.get(0);
                if (wallpaperFrame.width() > 0 && wallpaperFrame.height() > 0) {
                    float screenRatio = targetWidth / (float) targetHeight;
                    float frameRatio = wallpaperFrame.width() / (float) wallpaperFrame.height();
                    boolean isRtl = mContext.getResources().getConfiguration().getLayoutDirection()
                            == View.LAYOUT_DIRECTION_RTL;
                    Rect visibleCrop;
                    if (frameRatio >= screenRatio) {
                        int visibleW = Math.round(wallpaperFrame.height() * screenRatio);
                        int visibleLeft = isRtl ? (wallpaperFrame.right - visibleW) : wallpaperFrame.left;
                        visibleCrop = new Rect(
                                visibleLeft,
                                wallpaperFrame.top,
                                visibleLeft + visibleW,
                                wallpaperFrame.bottom);
                    } else {
                        int visibleH = Math.round(wallpaperFrame.width() / screenRatio);
                        int topOffset = (wallpaperFrame.height() - visibleH) / 2;
                        visibleCrop = new Rect(
                                wallpaperFrame.left,
                                wallpaperFrame.top + topOffset,
                                wallpaperFrame.right,
                                wallpaperFrame.top + topOffset + visibleH);
                    }

                    // Scale crop coordinates if the background bitmap was downsampled during decode.
                    int scaledLeft = visibleCrop.left;
                    int scaledTop = visibleCrop.top;
                    int scaledWidth = visibleCrop.width();
                    int scaledHeight = visibleCrop.height();
                    if (origWidth > 0 && origHeight > 0
                            && (origWidth != bitmap.getWidth() || origHeight != bitmap.getHeight())) {
                        float scaleX = bitmap.getWidth() / (float) origWidth;
                        float scaleY = bitmap.getHeight() / (float) origHeight;
                        scaledLeft = Math.round(visibleCrop.left * scaleX);
                        scaledTop = Math.round(visibleCrop.top * scaleY);
                        scaledWidth = Math.round(visibleCrop.width() * scaleX);
                        scaledHeight = Math.round(visibleCrop.height() * scaleY);
                    }

                    Log.i(TAG, "=== DEPTH WALLPAPER DIAGNOSTIC LOG (BACKGROUND CROP) ===");
                    Log.i(TAG, "bg bitmap: width=" + bitmap.getWidth() + ", height=" + bitmap.getHeight()
                            + ", orig=" + origWidth + "x" + origHeight);
                    Log.i(TAG, "display: width=" + targetWidth + ", height=" + targetHeight
                            + ", screenRatio=" + screenRatio + ", frameRatio=" + frameRatio + ", isRtl=" + isRtl);
                    Log.i(TAG, "wallpaperFrame: left=" + wallpaperFrame.left + ", top=" + wallpaperFrame.top
                            + ", right=" + wallpaperFrame.right + ", bottom=" + wallpaperFrame.bottom);
                    Log.i(TAG, "visibleCrop: left=" + visibleCrop.left + ", top=" + visibleCrop.top
                            + ", right=" + visibleCrop.right + ", bottom=" + visibleCrop.bottom);
                    Log.i(TAG, "==========================================================");

                    int cl = Math.max(0, Math.min(scaledLeft, bitmap.getWidth() - 1));
                    int ct = Math.max(0, Math.min(scaledTop, bitmap.getHeight() - 1));
                    int cw = Math.min(scaledWidth, bitmap.getWidth() - cl);
                    int ch = Math.min(scaledHeight, bitmap.getHeight() - ct);
                    if (cw > 0 && ch > 0 && (cl > 0 || ct > 0
                            || cw < bitmap.getWidth() || ch < bitmap.getHeight())) {
                        Bitmap cropped = Bitmap.createBitmap(bitmap, cl, ct, cw, ch);
                        if (cropped != bitmap) {
                            bitmap.recycle();
                            return cropped;
                        }
                    }
                }
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM cropping background bitmap to display", e);
        } catch (Exception e) {
            Log.w(TAG, "Failed to crop background bitmap to display", e);
        }
        return bitmap;
    }

    public void updateDepthWallpaper(boolean forced) {
        if (mLockScreenSubject == null || !isDWallpaperEnabled()) {
            return;
        }

        boolean pathChanged = mPreviousWallpaperPath != null
                && !mPreviousWallpaperPath.equals(mWallpaperSubjectPath);

        if (!mWallpaperLoaded || pathChanged || forced) {
            Log.d(
                    TAG,
                    "updateDepthWallpaper: "
                            + (mWallpaperLoaded || forced
                            ? "update required"
                            : "first load"));

            loadWallpaperAsync();

            mWallpaperLoaded = true;
            mPreviousWallpaperPath = mWallpaperSubjectPath;
        }

        updateDepthWallpaperVisibility();
    }

    private int getMaxDecodeDimension() {
        try {
            WindowManager wm = mContext.getSystemService(WindowManager.class);
            if (wm != null) {
                Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                int maxDim = Math.max(bounds.width(), bounds.height());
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

    private Bitmap decodeSubjectBitmap(String path, int maxDim) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        try {
            Uri uri = Uri.parse(path);
            ImageDecoder.Source source;
            if (uri.getScheme() == null || uri.getScheme().isEmpty()
                    || "file".equals(uri.getScheme())) {
                String filePath = "file".equals(uri.getScheme()) && uri.getPath() != null
                        ? uri.getPath()
                        : path;
                source = ImageDecoder.createSource(new File(filePath));
            } else {
                source = ImageDecoder.createSource(mContext.getContentResolver(), uri);
            }
            return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                int w = info.getSize().getWidth();
                int h = info.getSize().getHeight();
                int largest = Math.max(w, h);
                if (largest > maxDim) {
                    float scale = maxDim / (float) largest;
                    decoder.setTargetSize(
                            Math.max(1, Math.round(w * scale)),
                            Math.max(1, Math.round(h * scale)));
                }
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM decoding depth subject via ImageDecoder", e);
            return null;
        } catch (Exception e) {
            return decodeBoundedFile(path, maxDim);
        }
    }

    private Bitmap decodeBoundedFile(String path, int maxDim) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        try {
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, boundsOpts);
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calculateInSampleSize(
                    boundsOpts.outWidth, boundsOpts.outHeight, maxDim);
            return BitmapFactory.decodeFile(path, decodeOpts);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM decoding bitmap file: " + path, e);
            return null;
        } catch (Exception e) {
            Log.w(TAG, "Failed to decode bitmap file: " + path, e);
            return null;
        }
    }

    private static final class DecodedBitmap {
        final Bitmap bitmap;
        final int origWidth;
        final int origHeight;

        DecodedBitmap(Bitmap bitmap, int origWidth, int origHeight) {
            this.bitmap = bitmap;
            this.origWidth = origWidth;
            this.origHeight = origHeight;
        }
    }

    private DecodedBitmap decodeBoundedFileDescriptor(FileDescriptor fd, int maxDim) {
        if (fd == null) {
            return null;
        }
        try {
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(fd, null, boundsOpts);
            int origWidth = boundsOpts.outWidth;
            int origHeight = boundsOpts.outHeight;
            if (origWidth <= 0 || origHeight <= 0) {
                return null;
            }
            Os.lseek(fd, 0, OsConstants.SEEK_SET);
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = calculateInSampleSize(origWidth, origHeight, maxDim);
            Bitmap bmp = BitmapFactory.decodeFileDescriptor(fd, null, decodeOpts);
            return bmp != null ? new DecodedBitmap(bmp, origWidth, origHeight) : null;
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM decoding wallpaper file descriptor", e);
            return null;
        } catch (Exception e) {
            Log.w(TAG, "Failed to decode wallpaper file descriptor", e);
            return null;
        }
    }

    private DecodedBitmap loadSystemWallpaperBitmap(int maxDim) {
        WallpaperManager wm = WallpaperManager.getInstance(mContext);

        if (wm == null) {
            return null;
        }

        if (wm.getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0) {
            try (ParcelFileDescriptor pfd =
                    wm.getWallpaperFile(WallpaperManager.FLAG_LOCK)) {
                if (pfd != null) {
                    DecodedBitmap decoded =
                            decodeBoundedFileDescriptor(pfd.getFileDescriptor(), maxDim);
                    if (decoded != null) {
                        return decoded;
                    }
                }
            } catch (OutOfMemoryError e) {
                Log.e(TAG, "OOM loading lock wallpaper", e);
            } catch (Exception ignored) {
            }
        }

        try (ParcelFileDescriptor pfd =
                wm.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)) {
            if (pfd != null) {
                DecodedBitmap decoded =
                        decodeBoundedFileDescriptor(pfd.getFileDescriptor(), maxDim);
                if (decoded != null) {
                    return decoded;
                }
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM loading system wallpaper", e);
        } catch (Exception ignored) {
        }

        try {
            Drawable drawable = wm.getDrawable();

            if (drawable instanceof BitmapDrawable
                    && ((BitmapDrawable) drawable).getBitmap() != null) {
                Bitmap src = ((BitmapDrawable) drawable).getBitmap();
                Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, false);
                if (copy != null) {
                    return new DecodedBitmap(copy, copy.getWidth(), copy.getHeight());
                }
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM copying wallpaper drawable", e);
        } catch (Exception ignored) {
        }

        try {
            File deFile = new File(
                    mContext.createDeviceProtectedStorageContext()
                            .getFilesDir(),
                    "wallpaper.jpg");

            if (deFile.exists()) {
                Bitmap bmp = decodeBoundedFile(deFile.getAbsolutePath(), maxDim);
                if (bmp != null) {
                    return new DecodedBitmap(bmp, bmp.getWidth(), bmp.getHeight());
                }
            }
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "OOM loading DE wallpaper fallback", e);
        } catch (Exception ignored) {
        }

        return null;
    }

    private static final class WallpaperLayers {
        final Drawable background;
        final Drawable subject;
        final Bitmap bgBitmap;
        final Bitmap subjectBitmap;

        WallpaperLayers(Drawable bg, Drawable fg, Bitmap bgBitmap, Bitmap subjectBitmap) {
            this.background = bg;
            this.subject = fg;
            this.bgBitmap = bgBitmap;
            this.subjectBitmap = subjectBitmap;
        }
    }

    private void loadWallpaperAsync() {
        if (mBgExecutor.isShutdown()) {
            return;
        }
        final int generation = mLoadGeneration.incrementAndGet();
        final String subjectPath = mWallpaperSubjectPath;
        final int offsetX = mOffsetX;
        final int offsetY = mOffsetY;
        final int bottomFadePx = dpToPx(mBottomFadeDp);
        final float fadeCurveExponent = computeFadeCurveExponent();
        final int bottomInsetPx = dpToPx(mBottomInsetDp);
        final int maxDim = getMaxDecodeDimension();

        mBgExecutor.execute(() -> {
            if (generation != mLoadGeneration.get()) {
                return;
            }
            WallpaperLayers layers = decodeWallpaperLayers(
                    subjectPath, offsetX, offsetY, bottomFadePx,
                    fadeCurveExponent, bottomInsetPx, maxDim);
            mMainHandler.post(() -> applyLoadedLayers(generation, layers));
        });
    }

    private WallpaperLayers decodeWallpaperLayers(
            String subjectPath,
            int offsetX,
            int offsetY,
            int bottomFadePx,
            float fadeCurveExponent,
            int bottomInsetPx,
            int maxDim) {
        Bitmap rawSubject = null;
        Bitmap resizedSubject = null;
        Bitmap bgRaw = null;
        Bitmap resizedBg = null;
        try {
            Log.d(TAG, "Wallpaper path: " + subjectPath);

            rawSubject = decodeSubjectBitmap(subjectPath, maxDim);

            if (rawSubject == null) {
                Log.d(TAG, "Failed to decode bitmap from file");
                return null;
            }

            resizedSubject = getResizedBitmap(rawSubject, offsetX, offsetY);

            Log.i(TAG, "=== LOAD SUBJECT DIAGNOSTIC ===");
            Log.i(TAG, "subject raw file: width=" + rawSubject.getWidth()
                    + ", height=" + rawSubject.getHeight());
            Log.i(TAG, "subject resized: width="
                    + (resizedSubject != null ? resizedSubject.getWidth() : 0)
                    + ", height="
                    + (resizedSubject != null ? resizedSubject.getHeight() : 0)
                    + ", offsetX=" + offsetX + ", offsetY=" + offsetY);
            Log.i(TAG, "===============================");

            if (rawSubject != resizedSubject && !rawSubject.isRecycled()) {
                rawSubject.recycle();
            }
            rawSubject = null;

            if (resizedSubject == null) {
                Log.d(TAG, "Failed to decode resized bitmap from file");
                return null;
            }

            FadeBottomDrawable subjectDrawable =
                    new FadeBottomDrawable(resizedSubject, bottomFadePx);
            subjectDrawable.setFadeCurveExponent(fadeCurveExponent);
            subjectDrawable.setBottomInsetPx(bottomInsetPx);
            subjectDrawable.setAlpha(255);

            Drawable backgroundDrawable = null;
            DecodedBitmap bgDecoded = loadSystemWallpaperBitmap(maxDim);

            if (bgDecoded != null && bgDecoded.bitmap != null) {
                bgRaw = cropToDisplay(bgDecoded.bitmap, bgDecoded.origWidth, bgDecoded.origHeight);
                if (bgRaw != null) {
                    resizedBg = getResizedBitmap(bgRaw, offsetX, offsetY);
                    if (bgRaw != resizedBg && !bgRaw.isRecycled()) {
                        bgRaw.recycle();
                    }
                    bgRaw = null;

                    if (resizedBg != null) {
                        backgroundDrawable =
                                new BitmapDrawable(mContext.getResources(), resizedBg);
                        backgroundDrawable.setAlpha(255);
                    }
                }
            }

            return new WallpaperLayers(
                    backgroundDrawable,
                    subjectDrawable,
                    resizedBg,
                    resizedSubject);
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "Out of memory loading depth wallpaper", e);
            recycleQuietly(rawSubject);
            recycleQuietly(resizedSubject);
            recycleQuietly(bgRaw);
            recycleQuietly(resizedBg);
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Error loading depth wallpaper", e);
            recycleQuietly(rawSubject);
            recycleQuietly(resizedSubject);
            recycleQuietly(bgRaw);
            recycleQuietly(resizedBg);
            return null;
        }
    }

    private static void recycleQuietly(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) {
            bitmap.recycle();
        }
    }

    private void applyLoadedLayers(int generation, WallpaperLayers layers) {
        if (generation != mLoadGeneration.get()) {
            if (layers != null) {
                recycleQuietly(layers.subjectBitmap);
                recycleQuietly(layers.bgBitmap);
            }
            return;
        }
        if (layers == null || layers.subject == null || layers.subjectBitmap == null) {
            Log.d(
                    TAG,
                    "decodeFile returned nothing, skipping application of subject as background");
            mWallpaperLoaded = false;
            return;
        }

        mWallpaperBitmap = layers.subjectBitmap;
        if (layers.bgBitmap != null) {
            mBackgroundBitmap = layers.bgBitmap;
        }

        if (mLockScreenBackground != null && layers.background != null) {
            mLockScreenBackground.setBackground(layers.background);
        }

        if (mLockScreenSubject != null && layers.subject != null) {
            mLockScreenSubject.setBackground(layers.subject);
            mLockScreenSubject.getBackground().setAlpha(mDWallOpacity);

            Log.d(TAG, "Subject Loaded!");

            updateSpatialEffectActive();
        } else {
            updateDepthWallpaperVisibility();
        }
    }

    public void onDetachedFromWindow() {
        mLoadGeneration.incrementAndGet();
        mMainHandler.removeCallbacksAndMessages(null);
        mBgExecutor.shutdownNow();
        if (mTunerService != null) {
            mTunerService.removeTunable(mTunable);
        }
        if (mSpatialEffectController != null) {
            mSpatialEffectController.destroy();
        }
        mWallpaperBitmap = null;
        mBackgroundBitmap = null;
    }
}
