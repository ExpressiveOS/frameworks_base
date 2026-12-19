/*
 * Copyright (C) 2008 The Android Open Source Project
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

package com.android.systemui.statusbar;

import static com.android.systemui.plugins.DarkIconDispatcher.getTint;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.annotation.IntDef;
import android.app.ActivityManager;
import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.Trace;
import android.os.UserHandle;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.FloatProperty;
import android.util.LayoutDirection;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.util.Property;
import android.view.ViewDebug;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.Interpolator;

import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.android.app.animation.Interpolators;
import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.statusbar.StatusBarIcon;
import com.android.internal.statusbar.StatusBarIcon.Shape;
import com.android.internal.util.ContrastColorUtil;
import com.android.systemui.Flags;
import com.android.systemui.res.R;
import com.android.systemui.scene.shared.flag.SceneContainerFlag;
import com.android.systemui.statusbar.notification.NotificationContentDescription;
import com.android.systemui.statusbar.notification.NotificationDozeHelper;
import com.android.systemui.statusbar.notification.NotificationUtils;
import com.android.systemui.statusbar.notification.collection.BundleEntry;
import com.android.systemui.util.drawable.DrawableSize;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.text.NumberFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ForkJoinPool;
import java.util.ArrayList;
import java.util.Arrays;

public class StatusBarIconView extends AnimatedImageView implements StatusIconDisplayable {
    public static final int NO_COLOR = 0;

    /**
     * Multiply alpha values with (1+DARK_ALPHA_BOOST) when dozing. The chosen value boosts
     * everything above 30% to 50%, making it appear on 1bit color depths.
     */
    private static final float DARK_ALPHA_BOOST = 0.67f;
    /**
     * Status icons are currently drawn with the intention of being 17dp tall, but we
     * want to scale them (in a way that doesn't require an asset dump) down 2dp. So
     * 17dp * (15 / 17) = 15dp, the new height. After the first call to {@link #reloadDimens} all
     * values will be in px.
     */
    private float mSystemIconDesiredHeight = 15f;
    private float mSystemIconIntrinsicHeight = 17f;
    private float mSystemIconDefaultScale = mSystemIconDesiredHeight / mSystemIconIntrinsicHeight;
    private float mComposableIconHeight = 13f;
    private float mComposablePaddedIconHeight = 15f;
    private float mComposableVpnIconHeight = 8f;
    private int mSystemIconHorizontalPadding = 0;
    private final int ANIMATION_DURATION_FAST = 100;

    public static final int STATE_ICON = 0;
    public static final int STATE_DOT = 1;
    public static final int STATE_HIDDEN = 2;

    private static final String SYSUI_PKG = "com.android.systemui";

    @Retention(RetentionPolicy.SOURCE)
    @IntDef({STATE_ICON, STATE_DOT, STATE_HIDDEN})
    public @interface VisibleState { }

    /** Returns a human-readable string of {@link VisibleState}. */
    public static String getVisibleStateString(@VisibleState int state) {
        switch(state) {
            case STATE_ICON: return "ICON";
            case STATE_DOT: return "DOT";
            case STATE_HIDDEN: return "HIDDEN";
            default: return "UNKNOWN";
        }
    }

    private static final String TAG = "StatusBarIconView";
    private static final Property<StatusBarIconView, Float> ICON_APPEAR_AMOUNT
            = new FloatProperty<StatusBarIconView>("iconAppearAmount") {

        @Override
        public void setValue(StatusBarIconView object, float value) {
            object.setIconAppearAmount(value);
        }

        @Override
        public Float get(StatusBarIconView object) {
            return object.getIconAppearAmount();
        }
    };
    private static final Property<StatusBarIconView, Float> DOT_APPEAR_AMOUNT
            = new FloatProperty<StatusBarIconView>("dot_appear_amount") {

        @Override
        public void setValue(StatusBarIconView object, float value) {
            object.setDotAppearAmount(value);
        }

        @Override
        public Float get(StatusBarIconView object) {
            return object.getDotAppearAmount();
        }
    };

    private int mStatusBarIconDrawingSizeIncreased = 1;
    @VisibleForTesting int mStatusBarIconDrawingSize = 1;

    @VisibleForTesting int mOriginalStatusBarIconSize = 1;
    @VisibleForTesting int mNewStatusBarIconSize = 1;
    @VisibleForTesting float mScaleToFitNewIconSize = 1;
    private StatusBarIcon mIcon;
    private int mLayoutDirectionForLoadedDrawable = LayoutDirection.UNDEFINED;
    @ViewDebug.ExportedProperty private String mSlot;
    private Drawable mNumberBackground;
    private Paint mNumberPain;
    private int mNumberX;
    private int mNumberY;
    @VisibleForTesting String mNumberText;
    @Nullable private StatusBarNotification mNotification;
    @Nullable private BundleEntry mBundleEntry;
    private final boolean mBlocked;
    private Configuration mConfiguration;
    private boolean mNightMode;
    private float mIconScale = 1.0f;
    private final Paint mDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float mDotRadius;
    private int mStaticDotRadius;
    @StatusBarIconView.VisibleState
    private int mVisibleState = STATE_ICON;
    private float mIconAppearAmount = 1.0f;
    private ObjectAnimator mIconAppearAnimator;
    private ObjectAnimator mDotAnimator;
    private float mDotAppearAmount;
    private int mDrawableColor;
    private int mRequestedDrawableColor = NO_COLOR;
    private int mRequestedIconColor = NO_COLOR;
    private int mIconColor;
    private int mDecorColor;
    private ValueAnimator mColorAnimator;
    private int mCurrentSetColor = NO_COLOR;
    private int mAnimationStartColor = NO_COLOR;
    private final ValueAnimator.AnimatorUpdateListener mColorUpdater
            = animation -> {
        int newColor = NotificationUtils.interpolateColors(mAnimationStartColor, mIconColor,
                animation.getAnimatedFraction());
        setColorInternal(newColor);
    };
    private int mContrastedDrawableColor;
    private int mCachedContrastBackgroundColor = NO_COLOR;
    private float[] mMatrix;
    private ColorMatrixColorFilter mMatrixColorFilter;
    private Runnable mLayoutRunnable;
    private boolean mIncreasedSize;
    private boolean mShowsConversation;
    private float mDozeAmount;
    private final NotificationDozeHelper mDozer;
    private boolean mNewIconStyle;
    private boolean mShowingAppIcon;
    private boolean mShowNotificationCount;

    public StatusBarIconView(Context context, String slot, StatusBarNotification sbn) {
        this(context, slot, sbn, false);
    }

    public StatusBarIconView(Context context, String slot, StatusBarNotification sbn,
            BundleEntry entry) {
        this(context, slot, sbn, false);
        mBundleEntry = entry;
    }

    public StatusBarIconView(Context context, String slot, StatusBarNotification sbn,
            boolean blocked) {
        super(context);
        mDozer = new NotificationDozeHelper();
        mBlocked = blocked;
        mSlot = slot;
        mNewIconStyle = useColoredIcons(context);
        mShowNotificationCount = showNotificationCount(context);
        mNumberPain = new Paint();
        mNumberPain.setTextAlign(Paint.Align.CENTER);
        mNumberPain.setColor(context.getColor(R.color.notification_number_text_color));
        mNumberPain.setAntiAlias(true);
        mNumberPain.setTypeface(Typeface.DEFAULT_BOLD);
        updateNumberPaintTextSize();
        setNotification(sbn);
        setScaleType(ScaleType.CENTER);
        mConfiguration = new Configuration(context.getResources().getConfiguration());
        mNightMode = (mConfiguration.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        initializeDecorColor();
        reloadDimens();
        maybeUpdateIconScaleDimens();

        setCropToPadding(true);
    }

    /** Should always be preceded by {@link #reloadDimens()} */
    @VisibleForTesting
    public void maybeUpdateIconScaleDimens() {
        // We scale notification icons (on the left) plus icons on the right that explicitly
        // want FIXED_SPACE.
        boolean useNonSystemIconScaling = isShownWithNotifications()
                || (mIcon != null && mIcon.shape == Shape.FIXED_SPACE);

        if (useNonSystemIconScaling) {
            updateIconScaleForNonSystemIcons();
        } else {
            updateIconScaleForSystemIcons();
        }
    }

    private void updateIconScaleForNonSystemIcons() {
        float iconScale;
        // we need to scale the image size to be same as the original size
        // (fit mOriginalStatusBarIconSize), then we can scale it with mScaleToFitNewIconSize
        // to fit mNewStatusBarIconSize
        float scaleToOriginalDrawingSize = 1.0f;
        ViewGroup.LayoutParams lp = getLayoutParams();
        if (getDrawable() != null && (lp != null && lp.width > 0 && lp.height > 0)) {
            final int iconViewWidth = lp.width;
            final int iconViewHeight = lp.height;
            // first we estimate the image exact size when put the drawable in scaled iconView size,
            // then we can compute the scaleToOriginalDrawingSize to make the image size fit in
            // mOriginalStatusBarIconSize
            final int drawableWidth = getDrawable().getIntrinsicWidth();
            final int drawableHeight = getDrawable().getIntrinsicHeight();
            float scaleToFitIconView = Math.min(
                    (float) iconViewWidth / drawableWidth,
                    (float) iconViewHeight / drawableHeight);
            // if the drawable size <= the icon view size, the drawable won't be scaled
            if (scaleToFitIconView > 1.0f) {
                scaleToFitIconView = 1.0f;
            }
            final float scaledImageWidth = drawableWidth * scaleToFitIconView;
            final float scaledImageHeight = drawableHeight * scaleToFitIconView;
            scaleToOriginalDrawingSize = Math.min(
                    (float) mOriginalStatusBarIconSize / scaledImageWidth,
                    (float) mOriginalStatusBarIconSize / scaledImageHeight);
            if (scaleToOriginalDrawingSize > 1.0f) {
                // per b/296026932, if the scaled image size <= mOriginalStatusBarIconSize, we need
                // to scale up the scaled image to fit in mOriginalStatusBarIconSize. But if both
                // the raw drawable intrinsic width/height are less than mOriginalStatusBarIconSize,
                // then we just scale up the scaled image back to the raw drawable size.
                scaleToOriginalDrawingSize = Math.min(
                        scaleToOriginalDrawingSize, 1f / scaleToFitIconView);
            }
        }
        iconScale = scaleToOriginalDrawingSize;

        final float imageBounds = mIncreasedSize ?
                mStatusBarIconDrawingSizeIncreased : mStatusBarIconDrawingSize;
        final int originalOuterBounds = mOriginalStatusBarIconSize;
        iconScale = iconScale * (imageBounds / (float) originalOuterBounds);

        // scale image to fit new icon size
        mIconScale = iconScale * mScaleToFitNewIconSize;

        updatePivot();
    }

    // Makes sure that all icons are scaled to the same height (15dp). If we cannot get a height
    // for the icon, it uses the default SCALE (15f / 17f) which is the old behavior.
    // When status_icons_in_compose_refresh is enabled while legacy StatusIconContainer is used,
    // shrink-wrapped refreshed drawables have no embedded padding and must scale to their
    // matching status_bar_composable_*_icon_height (already font-scaled in sp).
    private void updateIconScaleForSystemIcons() {
        float refreshedHeightSp = getRefreshedSystemIconDesiredHeight();
        if (refreshedHeightSp > 0f) {
            float iconHeight = getIconHeight();
            mIconScale = iconHeight > 0f ? (refreshedHeightSp / iconHeight) : 1.0f;
            return;
        }

        float iconScale;
        float iconHeight = getIconHeight();
        if (iconHeight != 0) {
            iconScale = mSystemIconDesiredHeight / iconHeight;
        } else {
            iconScale = mSystemIconDefaultScale;
        }

        // scale image to fit new icon size
        mIconScale = iconScale * mScaleToFitNewIconSize;
    }

    private float getRefreshedSystemIconDesiredHeight() {
        if (!Flags.statusIconsInComposeRefresh()
                || isShownWithNotifications()
                || mIcon == null
                || mIcon.shape == Shape.FIXED_SPACE
                || mIcon.icon == null
                || mIcon.icon.getType() != Icon.TYPE_RESOURCE) {
            return 0f;
        }
        final String resPkg = mIcon.icon.getResPackage();
        if (!TextUtils.isEmpty(resPkg)
                && !TextUtils.equals(resPkg, SYSUI_PKG)
                && !TextUtils.equals(resPkg, mContext.getPackageName())) {
            return 0f;
        }
        final int resId = mIcon.icon.getResId();
        if (resId == R.drawable.stat_sys_vpn_ic
                || resId == R.drawable.stat_sys_branded_vpn
                || resId == R.drawable.stat_sys_no_internet_vpn_ic
                || resId == R.drawable.stat_sys_no_internet_branded_vpn) {
            return mComposableVpnIconHeight;
        }
        if (resId == R.drawable.stat_sys_dnd) {
            return mComposablePaddedIconHeight;
        }
        if (resId == R.drawable.stat_sys_airplane_mode
                || resId == R.drawable.stat_sys_alarm
                || resId == R.drawable.stat_sys_connected_display
                || resId == R.drawable.stat_sys_data_bluetooth_connected
                || resId == R.drawable.stat_sys_data_saver
                || resId == R.drawable.stat_sys_ethernet
                || resId == R.drawable.stat_sys_ethernet_fully
                || resId == R.drawable.stat_sys_firewall
                || resId == R.drawable.stat_sys_hotspot
                || resId == R.drawable.stat_sys_ringer_silent
                || resId == R.drawable.stat_sys_ringer_vibrate) {
            return mComposableIconHeight;
        }
        return 0f;
    }

    private float getIconHeight() {
        Drawable d = getDrawable();
        if (d != null) {
            return (float) d.getIntrinsicHeight();
        } else {
            return mSystemIconIntrinsicHeight;
        }
    }

    public float getIconScaleIncreased() {
        return (float) mStatusBarIconDrawingSizeIncreased / mStatusBarIconDrawingSize;
    }

    public float getIconScale() {
        return mIconScale;
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        final int configDiff = newConfig.diff(mConfiguration);
        mConfiguration.setTo(newConfig);
        if ((configDiff & (ActivityInfo.CONFIG_DENSITY | ActivityInfo.CONFIG_FONT_SCALE)) != 0) {
            updateIconDimens();
        }
        boolean nightMode = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (nightMode != mNightMode) {
            mNightMode = nightMode;
            initializeDecorColor();
            mNumberPain.setColor(getContext().getColor(R.color.notification_number_text_color));
            invalidate();
        }
    }

    /**
     * Update the icon dimens and drawable with current resources
     */
    public void updateIconDimens() {
        Trace.beginSection("StatusBarIconView#updateIconDimens");
        try {
            reloadDimens();
            updateDrawable();
            maybeUpdateIconScaleDimens();
            if (!isShownWithNotifications()) {
                requestLayout();
            }
        } finally {
            Trace.endSection();
        }
    }

    private void reloadDimens() {
        boolean applyRadius = mDotRadius == mStaticDotRadius;
        Resources res = getResources();
        mStaticDotRadius = res.getDimensionPixelSize(R.dimen.overflow_dot_radius);
        mOriginalStatusBarIconSize = res.getDimensionPixelSize(R.dimen.status_bar_icon_size);
        mNewStatusBarIconSize = res.getDimensionPixelSize(R.dimen.status_bar_icon_size_sp);
        mScaleToFitNewIconSize = (float) mNewStatusBarIconSize / mOriginalStatusBarIconSize;
        mStatusBarIconDrawingSizeIncreased =
                res.getDimensionPixelSize(R.dimen.status_bar_icon_drawing_size_dark);
        mStatusBarIconDrawingSize =
                res.getDimensionPixelSize(R.dimen.status_bar_icon_drawing_size);
        if (applyRadius) {
            mDotRadius = mStaticDotRadius;
        }
        mSystemIconDesiredHeight = res.getDimension(
                com.android.internal.R.dimen.status_bar_system_icon_size);
        mSystemIconIntrinsicHeight = res.getDimension(
                com.android.internal.R.dimen.status_bar_system_icon_intrinsic_size);
        mSystemIconDefaultScale = mSystemIconDesiredHeight / mSystemIconIntrinsicHeight;
        mComposableIconHeight = res.getDimension(R.dimen.status_bar_composable_icon_height);
        mComposablePaddedIconHeight = res.getDimension(
                R.dimen.status_bar_composable_icon_height_with_embedded_padding);
        mComposableVpnIconHeight = res.getDimension(R.dimen.status_bar_composable_vpn_icon_height);
        mSystemIconHorizontalPadding = res.getDimensionPixelSize(
                R.dimen.status_bar_horizontal_padding);
        updateNumberPaintTextSize();
    }

    private void updateNumberPaintTextSize() {
        if (mNumberPain == null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float spPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 8f, dm);
        mNumberPain.setTextSize(Math.min(12f * dm.density, spPx));
    }

    public void setNotification(StatusBarNotification notification) {
        CharSequence contentDescription = null;
        if (notification != null) {
            contentDescription = NotificationContentDescription
                    .contentDescForNotification(mContext, notification.getNotification());
        }
        setNotification(notification, contentDescription);
    }

    /**
     * Sets the notification with a pre-set content description.
     */
    public void setNotification(@Nullable StatusBarNotification notification,
            @Nullable CharSequence notificationContentDescription) {
        mNotification = notification;
        if (!TextUtils.isEmpty(notificationContentDescription)) {
            setContentDescription(notificationContentDescription);
        }
        maybeUpdateIconScaleDimens();
    }

    private boolean isNotification() {
        return mNotification != null;
    }

    private boolean isShownWithNotifications() {
        return mNotification != null || mBundleEntry != null;
    }

    public boolean equalIcons(Icon a, Icon b) {
        if (a == b) return true;
        if (a.getType() != b.getType()) return false;
        switch (a.getType()) {
            case Icon.TYPE_RESOURCE:
                return a.getResPackage().equals(b.getResPackage()) && a.getResId() == b.getResId();
            case Icon.TYPE_URI:
            case Icon.TYPE_URI_ADAPTIVE_BITMAP:
                return a.getUriString().equals(b.getUriString());
            default:
                return false;
        }
    }

    public void setIconStyle(boolean iconStyle) {
        if (mNewIconStyle == iconStyle) return;
        mNewIconStyle = iconStyle;
        updateDrawable(true);
        setTag(R.id.icon_is_grayscale, null);
        reapplyColorsAfterIconChange();
        maybeUpdateIconScaleDimens();
    }

    public void setShowCount(boolean showCount) {
        if (mShowNotificationCount == showCount) return;
        mShowNotificationCount = showCount;
        if (mIcon != null) {
            updateNumberOverlay();
        }
    }

    // STATUSBAR_COLORED_ICONS of the current user. It is checked for every icon on each icon
    // update and NotificationIconContainer layout pass, and a USER_CURRENT read skips the
    // settings cache and makes a binder call, so read it once and again only when it changes
    // or the user switches.
    private static volatile boolean sColoredIcons;
    private static volatile boolean sShowNotifCount;
    private static volatile boolean sColoredIconsTracked;
    private static volatile int sCurrentUserId = UserHandle.USER_NULL;
    private static final LruCache<String, Drawable.ConstantState> sAppIconCache =
            new LruCache<>(64);
    private static final ConcurrentHashMap<String, CopyOnWriteArrayList<Runnable>>
            sPendingAppIconCallbacks = new ConcurrentHashMap<>();

    @VisibleForTesting
    static void clearAppIconCacheForTest() {
        sAppIconCache.evictAll();
        sPendingAppIconCallbacks.clear();
        sCurrentUserId = UserHandle.USER_NULL;
    }

    @VisibleForTesting
    static boolean isColoredIconsTrackedForTest() {
        return sColoredIconsTracked;
    }

    @VisibleForTesting
    static void setColoredIconsTrackedForTest(boolean tracked) {
        sColoredIconsTracked = tracked;
    }

    @VisibleForTesting
    int getCurrentSetColorForTest() {
        return mCurrentSetColor;
    }

    /** Returns whether the current user has colored status bar icons turned on. */
    public static boolean useColoredIcons(Context context) {
        if (!sColoredIconsTracked) {
            final Context appContext = context.getApplicationContext();
            if (appContext == null) {
                return Settings.System.getIntForUser(context.getContentResolver(),
                        Settings.System.STATUSBAR_COLORED_ICONS, 0,
                        UserHandle.USER_CURRENT) == 1;
            }
            trackColoredIcons(appContext);
        }
        return sColoredIcons;
    }

    /** Returns whether the current user has notification counts turned on. */
    public static boolean showNotificationCount(Context context) {
        if (!sColoredIconsTracked) {
            final Context appContext = context.getApplicationContext();
            if (appContext == null) {
                return Settings.System.getIntForUser(context.getContentResolver(),
                        Settings.System.STATUSBAR_NOTIF_COUNT, 0,
                        UserHandle.USER_CURRENT) == 1;
            }
            trackColoredIcons(appContext);
        }
        return sShowNotifCount;
    }

    /**
     * Re-reads the colored icons and notification count settings. Callers that react to them
     * changing call this first, as their observer can run before the one here.
     */
    public static void reloadColoredIcons(Context context) {
        sColoredIcons = Settings.System.getIntForUser(context.getContentResolver(),
                Settings.System.STATUSBAR_COLORED_ICONS, 0, UserHandle.USER_CURRENT) == 1;
        sShowNotifCount = Settings.System.getIntForUser(context.getContentResolver(),
                Settings.System.STATUSBAR_NOTIF_COUNT, 0, UserHandle.USER_CURRENT) == 1;
    }

    private static synchronized void trackColoredIcons(Context context) {
        if (sColoredIconsTracked) return;
        final Handler handler = new Handler(Looper.getMainLooper());
        final ContentObserver observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                reloadColoredIcons(context);
            }
        };
        context.getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUSBAR_COLORED_ICONS), false,
                observer, UserHandle.USER_ALL);
        context.getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.STATUSBAR_NOTIF_COUNT), false,
                observer, UserHandle.USER_ALL);
        context.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context receiverContext, Intent intent) {
                sCurrentUserId = intent.getIntExtra(
                        Intent.EXTRA_USER_HANDLE, ActivityManager.getCurrentUser());
                reloadColoredIcons(context);
            }
        }, UserHandle.ALL, new IntentFilter(Intent.ACTION_USER_SWITCHED), null, handler);
        sCurrentUserId = ActivityManager.getCurrentUser();
        reloadColoredIcons(context);
        sColoredIconsTracked = true;
    }

    /**
     * Returns whether the set succeeded.
     */
    public boolean set(StatusBarIcon icon) {
        return set(icon, false);
    }

    public boolean updateIconForced() {
        return set(mIcon, true);
    }

    private boolean set(StatusBarIcon icon, boolean force) {
        if (icon == null) {
            return false;
        }
        final boolean iconEquals = mIcon != null && equalIcons(mIcon.icon, icon.icon);
        final boolean levelEquals = iconEquals
                && mIcon.iconLevel == icon.iconLevel;
        final boolean visibilityEquals = mIcon != null
                && mIcon.visible == icon.visible;
        final boolean numberEquals = mIcon != null
                && mIcon.number == icon.number;
        mIcon = icon.clone();
        setContentDescription(icon.contentDescription);
        if (!iconEquals || force) {
            if (!updateDrawable(false /* no clear */)) return false;
            // we have to clear the grayscale tag since it may have changed
            setTag(R.id.icon_is_grayscale, null);
            if (mShowingAppIcon
                    || (mDrawableColor == NO_COLOR && mRequestedDrawableColor != NO_COLOR)
                    || (mIconColor == NO_COLOR && mRequestedIconColor != NO_COLOR)) {
                reapplyColorsAfterIconChange();
            }
            // Maybe set scale based on icon height
            maybeUpdateIconScaleDimens();
            if (!isShownWithNotifications()) {
                requestLayout();
            }
        }
        if (!levelEquals || force) {
            setImageLevel(icon.iconLevel);
        }
        if (icon.shape == Shape.FIXED_SPACE) {
            setScaleType(ScaleType.FIT_CENTER);
        }
        if (!numberEquals || force) {
            updateNumberOverlay();
        }
        if (!visibilityEquals || force) {
            setVisibility(icon.visible && !mBlocked ? VISIBLE : GONE);
        }
        return true;
    }

    private void updateNumberOverlay() {
        if (mIcon != null && mIcon.number > 0 && mShowNotificationCount) {
            if (mNumberBackground == null) {
                mNumberBackground = getContext().getResources().getDrawable(
                        R.drawable.ic_notification_overlay);
            }
            placeNumber();
        } else {
            mNumberBackground = null;
            mNumberText = null;
        }
        invalidate();
    }

    public void updateDrawable() {
        updateDrawable(true /* with clear */);
    }

    private boolean updateDrawable(boolean withClear) {
        if (mIcon == null) {
            return false;
        }
        Drawable drawable;
        try {
            Trace.beginSection("StatusBarIconView#updateDrawable()");
            drawable = getIcon(mIcon);
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "OOM while inflating " + mIcon.icon + " for slot " + mSlot);
            return false;
        } finally {
            Trace.endSection();
        }

        if (drawable == null) {
            Log.w(TAG, "No icon for slot " + mSlot + "; " + mIcon.icon);
            return false;
        }

        if (withClear) {
            setImageDrawable(null);
        }
        setImageDrawable(drawable);
        mLayoutDirectionForLoadedDrawable = getLayoutDirection();
        return true;
    }

    public Icon getSourceIcon() {
        return mIcon.icon;
    }

    Drawable getIcon(StatusBarIcon icon) {
        Context notifContext = getContext();
        if (isNotification()) {
            notifContext = mNotification.getPackageContext(getContext());
        }
        return getIcon(getContext(), notifContext != null ? notifContext : getContext(), icon);
    }

    /**
     * Returns the right icon to use for this item
     *
     * @param sysuiContext Context to use to get scale factor
     * @param context Context to use to get resources of notification icon
     * @return Drawable for this item, or null if the package or item could not
     *         be found
     */
    public Drawable getIcon(Context sysuiContext,
            Context context, StatusBarIcon statusBarIcon) {
        Drawable icon = loadDrawable(context, statusBarIcon);

        TypedValue typedValue = new TypedValue();
        sysuiContext.getResources().getValue(R.dimen.status_bar_icon_scale_factor,
                typedValue, true);
        float scaleFactor = typedValue.getFloat();

        if (icon != null) {
            // We downscale the loaded drawable to reasonable size to protect against applications
            // using too much memory. The size can be tweaked in config.xml. Drawables that are
            // already sized properly won't be touched.
            Resources res = sysuiContext.getResources();
            int maxIconSize = res.getDimensionPixelSize(
                    com.android.internal.R.dimen.notification_small_icon_size);
            icon = DrawableSize.downscaleToSize(res, icon, maxIconSize, maxIconSize);
        }

        // No need to scale the icon, so return it as is.
        if (scaleFactor == 1.f) {
            return icon;
        }

        return new ScalingDrawableWrapper(icon, scaleFactor);
    }

    private static int resolveIconUserId(@Nullable UserHandle user) {
        int userId = user != null ? user.getIdentifier() : UserHandle.USER_SYSTEM;
        if (userId != UserHandle.USER_ALL) {
            return userId;
        }
        int cached = sCurrentUserId;
        if (cached == UserHandle.USER_NULL) {
            cached = ActivityManager.getCurrentUser();
            sCurrentUserId = cached;
        }
        return cached;
    }

    @Nullable
    private Drawable loadDrawable(Context context, StatusBarIcon statusBarIcon) {
        mShowingAppIcon = false;
        final String pkgName = statusBarIcon.pkg;
        if (mNewIconStyle && isNotification()
                && !TextUtils.isEmpty(pkgName) && !TextUtils.equals(pkgName, SYSUI_PKG)) {
            final int resolvedUserId = resolveIconUserId(statusBarIcon.user);
            final String cacheKey = resolvedUserId + ":" + pkgName;
            final Drawable.ConstantState cached = sAppIconCache.get(cacheKey);
            if (cached != null) {
                mShowingAppIcon = true;
                return cached.newDrawable(getContext().getResources()).mutate();
            }
            final Runnable applyLoadedIcon = () -> {
                if (mNewIconStyle && isNotification() && mIcon != null
                        && resolveIconUserId(mIcon.user) == resolvedUserId
                        && TextUtils.equals(mIcon.pkg, pkgName)) {
                    updateDrawable(false);
                    setTag(R.id.icon_is_grayscale, null);
                    reapplyColorsAfterIconChange();
                    maybeUpdateIconScaleDimens();
                }
            };
            final CopyOnWriteArrayList<Runnable> createdList = new CopyOnWriteArrayList<>();
            createdList.add(applyLoadedIcon);
            final CopyOnWriteArrayList<Runnable> existingList =
                    sPendingAppIconCallbacks.putIfAbsent(cacheKey, createdList);
            if (existingList != null) {
                existingList.add(applyLoadedIcon);
                if (sPendingAppIconCallbacks.get(cacheKey) != existingList
                        && sAppIconCache.get(cacheKey) != null) {
                    new Handler(Looper.getMainLooper()).post(applyLoadedIcon);
                }
            } else {
                // Foreign notification package contexts created via createApplicationContext(...,
                // CONTEXT_RESTRICTED) return null from getApplicationContext(), so resolve
                // PackageManager directly from SystemUI's own view context.
                final android.content.pm.PackageManager pm = getContext().getPackageManager();
                ForkJoinPool.commonPool().execute(() -> {
                    boolean loaded = false;
                    try {
                        android.content.pm.ApplicationInfo appInfo =
                                pm.getApplicationInfoAsUser(pkgName, 0, resolvedUserId);
                        Drawable appIcon = pm.getApplicationIcon(appInfo);
                        if (appIcon != null) {
                            Drawable.ConstantState cs = appIcon.getConstantState();
                            if (cs != null) {
                                sAppIconCache.put(cacheKey, cs);
                                loaded = true;
                            }
                        }
                    } catch (android.content.pm.PackageManager.NameNotFoundException
                            | RuntimeException ignored) {
                    } finally {
                        final CopyOnWriteArrayList<Runnable> waiters =
                                sPendingAppIconCallbacks.remove(cacheKey);
                        if (loaded && waiters != null && !waiters.isEmpty()) {
                            new Handler(Looper.getMainLooper()).post(() -> {
                                for (Runnable waiter : waiters) {
                                    waiter.run();
                                }
                            });
                        }
                    }
                });
            }
        }
        return getIcon(context, statusBarIcon);
    }

    private Drawable getIcon(Context context, StatusBarIcon statusBarIcon) {
        if (statusBarIcon.preloadedIcon != null) {
            Drawable.ConstantState cached = statusBarIcon.preloadedIcon.getConstantState();
            if (cached != null) {
                return cached.newDrawable(mContext.getResources()).mutate();
            } else {
                return statusBarIcon.preloadedIcon.mutate();
            }
        } else {
            int userId = statusBarIcon.user.getIdentifier();
            if (userId == UserHandle.USER_ALL) {
                userId = UserHandle.USER_SYSTEM;
            }

            final Drawable iconDrawable = statusBarIcon.icon.loadDrawableAsUser(context, userId);

            // New in Android 17: look through an AdaptiveIconDrawable for a monochrome
            // version to use in the status bar.
            if (iconDrawable instanceof AdaptiveIconDrawable) {
                final AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) iconDrawable;
                final Drawable monochrome = adaptive.getMonochrome();
                if (monochrome != null) {
                    return monochrome;
                }
            }
            return iconDrawable;
        }
    }

    public StatusBarIcon getStatusBarIcon() {
        return mIcon;
    }

    @Override
    public void onInitializeAccessibilityEvent(AccessibilityEvent event) {
        super.onInitializeAccessibilityEvent(event);
        if (isNotification()) {
            event.setParcelableData(mNotification.getNotification());
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (mNumberBackground != null) {
            placeNumber();
        }
    }

    @Override
    public void onRtlPropertiesChanged(int layoutDirection) {
        super.onRtlPropertiesChanged(layoutDirection);
        if (!SceneContainerFlag.isEnabled()
                || mLayoutDirectionForLoadedDrawable != layoutDirection) {
            updateDrawable();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);

        if (!isShownWithNotifications()) {
            int measuredHeight = getMeasuredHeight();
            if (getRefreshedSystemIconDesiredHeight() > 0f) {
                Drawable drawable = getDrawable();
                int drawableWidth = drawable != null ? drawable.getIntrinsicWidth() : 0;
                if (drawableWidth > 0) {
                    int scaledWidth = Math.round(drawableWidth * mIconScale)
                            + 2 * mSystemIconHorizontalPadding;
                    setMeasuredDimension(
                            resolveSizeAndState(scaledWidth, widthMeasureSpec, 0),
                            measuredHeight);
                    return;
                }
            }
            // for system icons, calculated measured width from super is for image drawable real
            // width (17dp). We may scale the image with font scale, so we also need to scale the
            // measured width so that scaled measured width and image width would be fit.
            int measuredWidth = getMeasuredWidth();
            setMeasuredDimension((int) (measuredWidth * mScaleToFitNewIconSize), measuredHeight);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        // In this method, for width/height division computation we intend to discard the
        // fractional part as the original behavior.
        if (mIconAppearAmount > 0.0f) {
            canvas.save();
            int px = getWidth() / 2;
            int py = getHeight() / 2;
            canvas.scale(mIconScale * mIconAppearAmount, mIconScale * mIconAppearAmount,
                    (float) px, (float) py);
            super.onDraw(canvas);
            canvas.restore();
        }

        if (mNumberBackground != null) {
            mNumberBackground.draw(canvas);
            canvas.drawText(mNumberText, mNumberX, mNumberY, mNumberPain);
        }

        if (mDotAppearAmount != 0.0f) {
            float radius;
            float alpha = Color.alpha(mDecorColor) / 255.f;
            if (mDotAppearAmount <= 1.0f) {
                radius = mDotRadius * mDotAppearAmount;
            } else {
                float fadeOutAmount = mDotAppearAmount - 1.0f;
                alpha = alpha * (1.0f - fadeOutAmount);
                int end = getWidth() / 4;
                radius = NotificationUtils.interpolate(mDotRadius, (float) end, fadeOutAmount);
            }
            mDotPaint.setAlpha((int) (alpha * 255));
            int cx = mNewStatusBarIconSize / 2;
            int cy = getHeight() / 2;
            canvas.drawCircle(
                    (float) cx, (float) cy,
                    radius, mDotPaint);
        }
    }

    @Override
    protected void debug(int depth) {
        super.debug(depth);
        Log.d("View", debugIndent(depth) + "slot=" + mSlot);
        Log.d("View", debugIndent(depth) + "icon=" + mIcon);
    }

    void placeNumber() {
        if (mIcon == null || mNumberBackground == null) {
            return;
        }
        final String str;
        final int tooBig = getContext().getResources().getInteger(
                R.integer.status_bar_notification_info_maxnum);
        if (mIcon.number > tooBig) {
            str = getContext().getResources().getString(
                        R.string.status_bar_notification_info_overflow);
        } else {
            NumberFormat f = NumberFormat.getIntegerInstance();
            str = f.format(mIcon.number);
        }
        mNumberText = str;
        final int w = getWidth();
        final int h = getHeight();
        final Rect r = new Rect();
        mNumberPain.getTextBounds(str, 0, str.length(), r);
        final int tw = r.right - r.left;
        final int th = r.bottom - r.top;
        mNumberBackground.getPadding(r);
        int dw = r.left + tw + r.right;
        if (dw < mNumberBackground.getMinimumWidth()) {
            dw = mNumberBackground.getMinimumWidth();
        }
        mNumberX = w - r.right - ((dw - r.right - r.left) / 2);
        int dh = r.top + th + r.bottom;
        if (dh < mNumberBackground.getMinimumHeight()) {
            dh = mNumberBackground.getMinimumHeight();
        }
        mNumberY = h - r.bottom - ((dh - r.top - th - r.bottom) / 2);
        mNumberBackground.setBounds(w - dw, h - dh, w, h);
    }

    @Override
    public String toString() {
        return "StatusBarIconView("
                + "slot='" + mSlot + "' alpha=" + getAlpha() + " icon=" + mIcon
                + " visibleState=" + getVisibleStateString(getVisibleState())
                + " iconColor=#" + Integer.toHexString(mIconColor)
                + " staticDrawableColor=#" + Integer.toHexString(mDrawableColor)
                + " decorColor=#" + Integer.toHexString(mDecorColor)
                + " animationStartColor=#" + Integer.toHexString(mAnimationStartColor)
                + " currentSetColor=#" + Integer.toHexString(mCurrentSetColor)
                + " notification=" + mNotification + ')';
    }

    public StatusBarNotification getNotification() {
        return mNotification;
    }

    public String getSlot() {
        return mSlot;
    }

    /**
     * Set the color that is used to draw decoration like the overflow dot. This will not be applied
     * to the drawable.
     */
    public void setDecorColor(int iconTint) {
        mDecorColor = iconTint;
        updateDecorColor();
    }

    private void initializeDecorColor() {
        if (isShownWithNotifications()) {
            setDecorColor(getContext().getColor(mNightMode
                    ? com.android.internal.R.color.notification_default_color_dark
                    : com.android.internal.R.color.notification_default_color_light));
        }
    }

    private void updateDecorColor() {
        int color = NotificationUtils.interpolateColors(mDecorColor, Color.WHITE, mDozeAmount);
        if (mDotPaint.getColor() != color) {
            mDotPaint.setColor(color);

            if (mDotAppearAmount != 0) {
                invalidate();
            }
        }
    }

    private void reapplyColorsAfterIconChange() {
        final int savedDrawableColor = mRequestedDrawableColor;
        final int savedIconColor = mRequestedIconColor;
        if (savedDrawableColor != NO_COLOR) {
            setStaticDrawableColor(savedDrawableColor);
        } else {
            if (mColorAnimator != null) {
                mColorAnimator.cancel();
            }
            mDrawableColor = NO_COLOR;
            mIconColor = NO_COLOR;
            setColorInternal(NO_COLOR);
            updateContrastedStaticColor();
        }
        if (savedIconColor != NO_COLOR) {
            mRequestedIconColor = savedIconColor;
            setIconColor(savedIconColor, false);
        }
    }

    /**
     * Set the static color that should be used for the drawable of this icon if it's not
     * transitioning this also immediately sets the color.
     */
    public void setStaticDrawableColor(int color) {
        mRequestedDrawableColor = color;
        mRequestedIconColor = NO_COLOR;
        if (mShowingAppIcon) {
            color = NO_COLOR;
        }
        if (color == NO_COLOR && mColorAnimator != null) {
            mColorAnimator.cancel();
        }
        mDrawableColor = color;
        setColorInternal(color);
        updateContrastedStaticColor();
        mIconColor = color;
    }

    private void setColorInternal(int color) {
        mCurrentSetColor = color;
        updateIconColor();
    }

    private void updateIconColor() {
        if (mShowsConversation) {
            setColorFilter(null);
            return;
        }

        if (mShowingAppIcon) {
            setColorFilter(null);
            setImageTintList(null);
            return;
        }

        if (mCurrentSetColor != NO_COLOR) {
            if (mMatrixColorFilter == null) {
                mMatrix = new float[4 * 5];
                mMatrixColorFilter = new ColorMatrixColorFilter(mMatrix);
            }
            int color = NotificationUtils.interpolateColors(
                    mCurrentSetColor, Color.WHITE, mDozeAmount);
            updateTintMatrix(mMatrix, color, DARK_ALPHA_BOOST * mDozeAmount);
            mMatrixColorFilter.setColorMatrixArray(mMatrix);
            setColorFilter(null);  // setColorFilter only invalidates if the instance changed.
            setColorFilter(mMatrixColorFilter);
        } else {
            mDozer.updateGrayscale(this, mDozeAmount);
        }
    }

    /**
     * Updates {@code array} such that it represents a matrix that changes RGB to {@code color}
     * and multiplies the alpha channel with the color's alpha+{@code alphaBoost}.
     */
    private static void updateTintMatrix(float[] array, int color, float alphaBoost) {
        Arrays.fill(array, 0);
        array[4] = Color.red(color);
        array[9] = Color.green(color);
        array[14] = Color.blue(color);
        array[18] = Color.alpha(color) / 255f + alphaBoost;
    }

    public void setIconColor(int iconColor, boolean animate) {
        mRequestedIconColor = iconColor;
        if (mShowingAppIcon) {
            if (mColorAnimator != null) {
                mColorAnimator.cancel();
            }
            if (mIconColor != NO_COLOR || mCurrentSetColor != NO_COLOR) {
                mIconColor = NO_COLOR;
                setColorInternal(NO_COLOR);
            }
            return;
        }
        if (mIconColor != iconColor) {
            mIconColor = iconColor;
            if (mColorAnimator != null) {
                mColorAnimator.cancel();
            }
            if (mCurrentSetColor == iconColor) {
                return;
            }
            if (animate && mCurrentSetColor != NO_COLOR) {
                mAnimationStartColor = mCurrentSetColor;
                mColorAnimator = ValueAnimator.ofFloat(0.0f, 1.0f);
                mColorAnimator.setInterpolator(Interpolators.FAST_OUT_SLOW_IN);
                mColorAnimator.setDuration(ANIMATION_DURATION_FAST);
                mColorAnimator.addUpdateListener(mColorUpdater);
                mColorAnimator.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        mColorAnimator = null;
                        mAnimationStartColor = NO_COLOR;
                    }
                });
                mColorAnimator.start();
            } else {
                setColorInternal(iconColor);
            }
        }
    }

    public int getStaticDrawableColor() {
        return mDrawableColor;
    }

    /**
     * A drawable color that passes GAR on a specific background.
     * This value is cached.
     *
     * @param backgroundColor Background to test against.
     * @return GAR safe version of {@link StatusBarIconView#getStaticDrawableColor()}.
     */
    int getContrastedStaticDrawableColor(int backgroundColor) {
        if (mCachedContrastBackgroundColor != backgroundColor) {
            mCachedContrastBackgroundColor = backgroundColor;
            updateContrastedStaticColor();
        }
        return mContrastedDrawableColor;
    }

    private void updateContrastedStaticColor() {
        if (Color.alpha(mCachedContrastBackgroundColor) != 255) {
            mContrastedDrawableColor = mDrawableColor;
            return;
        }
        // We'll modify the color if it doesn't pass GAR
        int contrastedColor = mDrawableColor;
        if (!ContrastColorUtil.satisfiesTextContrast(mCachedContrastBackgroundColor,
                contrastedColor)) {
            float[] hsl = new float[3];
            ColorUtils.colorToHSL(mDrawableColor, hsl);
            // This is basically a light grey, pushing the color will only distort it.
            // Best thing to do in here is to fallback to the default color.
            if (hsl[1] < 0.2f) {
                contrastedColor = Notification.COLOR_DEFAULT;
            }
            boolean isDark = !ContrastColorUtil.isColorLight(mCachedContrastBackgroundColor);
            contrastedColor = ContrastColorUtil.resolveContrastColor(mContext,
                    contrastedColor, mCachedContrastBackgroundColor, isDark);
        }
        mContrastedDrawableColor = contrastedColor;
    }

    @Override
    public void setVisibleState(@StatusBarIconView.VisibleState int state) {
        setVisibleState(state, true /* animate */, null /* endRunnable */);
    }

    @Override
    public void setVisibleState(@StatusBarIconView.VisibleState int state, boolean animate) {
        setVisibleState(state, animate, null);
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    public void setVisibleState(int visibleState, boolean animate, Runnable endRunnable) {
        setVisibleState(visibleState, animate, endRunnable, 0);
    }

    /**
     * Set the visibleState of this view.
     *
     * @param visibleState The new state.
     * @param animate Should we animate?
     * @param endRunnable The runnable to run at the end.
     * @param duration The duration of an animation or 0 if the default should be taken.
     */
    public void setVisibleState(int visibleState, boolean animate, Runnable endRunnable,
            long duration) {
        boolean runnableAdded = false;
        if (visibleState != mVisibleState) {
            mVisibleState = visibleState;
            if (mIconAppearAnimator != null) {
                mIconAppearAnimator.cancel();
            }
            if (mDotAnimator != null) {
                mDotAnimator.cancel();
            }
            if (animate) {
                float targetAmount = 0.0f;
                Interpolator interpolator = Interpolators.FAST_OUT_LINEAR_IN;
                if (visibleState == STATE_ICON) {
                    targetAmount = 1.0f;
                    interpolator = Interpolators.LINEAR_OUT_SLOW_IN;
                }
                float currentAmount = getIconAppearAmount();
                if (targetAmount != currentAmount) {
                    mIconAppearAnimator = ObjectAnimator.ofFloat(this, ICON_APPEAR_AMOUNT,
                            currentAmount, targetAmount);
                    mIconAppearAnimator.setInterpolator(interpolator);
                    mIconAppearAnimator.setDuration(duration == 0 ? ANIMATION_DURATION_FAST
                            : duration);
                    mIconAppearAnimator.addListener(new AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(Animator animation) {
                            mIconAppearAnimator = null;
                            runRunnable(endRunnable);
                        }
                    });
                    mIconAppearAnimator.start();
                    runnableAdded = true;
                }

                targetAmount = visibleState == STATE_ICON ? 2.0f : 0.0f;
                interpolator = Interpolators.FAST_OUT_LINEAR_IN;
                if (visibleState == STATE_DOT) {
                    targetAmount = 1.0f;
                    interpolator = Interpolators.LINEAR_OUT_SLOW_IN;
                }
                currentAmount = getDotAppearAmount();
                if (targetAmount != currentAmount) {
                    mDotAnimator = ObjectAnimator.ofFloat(this, DOT_APPEAR_AMOUNT,
                            currentAmount, targetAmount);
                    mDotAnimator.setInterpolator(interpolator);
                    mDotAnimator.setDuration(duration == 0 ? ANIMATION_DURATION_FAST
                            : duration);
                    final boolean runRunnable = !runnableAdded;
                    mDotAnimator.addListener(new AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(Animator animation) {
                            mDotAnimator = null;
                            if (runRunnable) {
                                runRunnable(endRunnable);
                            }
                        }
                    });
                    mDotAnimator.start();
                    runnableAdded = true;
                }
            } else {
                setIconAppearAmount(visibleState == STATE_ICON ? 1.0f : 0.0f);
                setDotAppearAmount(visibleState == STATE_DOT ? 1.0f
                        : visibleState == STATE_ICON ? 2.0f
                        : 0.0f);
            }
        }
        if (!runnableAdded) {
            runRunnable(endRunnable);
        }
    }

    private void runRunnable(Runnable runnable) {
        if (runnable != null) {
            runnable.run();
        }
    }

    public void setIconAppearAmount(float iconAppearAmount) {
        if (mIconAppearAmount != iconAppearAmount) {
            mIconAppearAmount = iconAppearAmount;
            invalidate();
        }
    }

    public float getIconAppearAmount() {
        return mIconAppearAmount;
    }

    @StatusBarIconView.VisibleState
    public int getVisibleState() {
        return mVisibleState;
    }

    public void setDotAppearAmount(float dotAppearAmount) {
        if (mDotAppearAmount != dotAppearAmount) {
            mDotAppearAmount = dotAppearAmount;
            invalidate();
        }
    }

    public float getDotAppearAmount() {
        return mDotAppearAmount;
    }

    public void setTintAlpha(float tintAlpha) {
        setDozeAmount(tintAlpha);
    }

    private void setDozeAmount(float dozeAmount) {
        mDozeAmount = dozeAmount;
        updateDecorColor();
        updateIconColor();
    }

    /**
     * This method returns the drawing rect for the view which is different from the regular
     * drawing rect, since we layout all children at position 0 and usually the translation is
     * neglected. The standard implementation doesn't account for translation.
     *
     * @param outRect The (scrolled) drawing bounds of the view.
     */
    @Override
    public void getDrawingRect(Rect outRect) {
        super.getDrawingRect(outRect);
        float translationX = getTranslationX();
        float translationY = getTranslationY();
        outRect.left += translationX;
        outRect.right += translationX;
        outRect.top += translationY;
        outRect.bottom += translationY;
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (mLayoutRunnable != null) {
            mLayoutRunnable.run();
            mLayoutRunnable = null;
        }
        updatePivot();
    }

    private void updatePivot() {
        if (isLayoutRtl()) {
            setPivotX((1 + mIconScale) / 2.0f * getWidth());
        } else {
            setPivotX((1 - mIconScale) / 2.0f * getWidth());
        }
        setPivotY((getHeight() - mIconScale * getWidth()) / 2.0f);
    }

    public void executeOnLayout(Runnable runnable) {
        mLayoutRunnable = runnable;
    }

    @Override
    public void onDarkChanged(ArrayList<Rect> areas, float darkIntensity, int tint) {
        int areaTint = getTint(areas, this, tint);

        if (mNewIconStyle && isNotification()
                && mIcon != null && !TextUtils.equals(mIcon.pkg, SYSUI_PKG)) {
            setImageTintList(null);
            setColorFilter(null);
            setDecorColor(areaTint);
            return;
        }

        ColorStateList color = ColorStateList.valueOf(areaTint);
        setImageTintList(color);
        setDecorColor(areaTint);
    }

    @Override
    public boolean isIconVisible() {
        return mIcon != null && mIcon.visible;
    }

    @Override
    public boolean isIconBlocked() {
        return mBlocked;
    }

    public void setIncreasedSize(boolean increasedSize) {
        mIncreasedSize = increasedSize;
        maybeUpdateIconScaleDimens();
    }

    /**
     * Sets whether this icon shows a person and should be tinted.
     * If the state differs from the supplied setting, this
     * will update the icon colors.
     *
     * @param showsConversation Whether the icon shows a person
     */
    public void setShowsConversation(boolean showsConversation) {
        if (mShowsConversation != showsConversation) {
            mShowsConversation = showsConversation;
            updateIconColor();
        }
    }

    /**
     * @return if this icon shows a conversation
     */
    public boolean showsConversation() {
        return mShowsConversation;
    }
}
