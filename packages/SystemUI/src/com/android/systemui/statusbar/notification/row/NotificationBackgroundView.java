/*
 * Copyright (C) 2014 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.statusbar.notification.row;

import static com.android.systemui.shared.system.BlurUtils.isLockscreenBlurForNotificationsEnabled;
import static com.android.systemui.util.ColorUtilKt.hexColorString;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewOutlineProvider;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.android.internal.graphics.drawable.BackgroundBlurDrawable;
import com.android.internal.util.ContrastColorUtil;
import com.android.systemui.Dumpable;
import com.android.systemui.common.shared.colors.SurfaceEffectColors;
import com.android.systemui.eos.glass.data.ExpressiveGlassRepository;
import com.android.systemui.eos.glass.domain.GlassLightTiltTracker;
import com.android.systemui.eos.glass.model.ExpressiveGlassSpec;
import com.android.systemui.eos.glass.model.GlassSurface;
import com.android.systemui.eos.glass.ui.ExpressiveGlassShader;
import com.android.systemui.eos.glass.ui.GlassShaderRenderer;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.notification.shared.AlphaPropagationHelper;
import com.android.systemui.statusbar.notification.shared.NotificationAddXOnHoverToDismiss;
import com.android.systemui.statusbar.notification.shared.ParentAlphaListener;
import com.android.systemui.util.DrawableDumpKt;

import com.google.android.material.focus.FocusRingDrawable;

import java.io.PrintWriter;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * A view that can be used for both the dimmed and normal background of an notification.
 */
public class NotificationBackgroundView extends View implements Dumpable,
        ExpandableNotificationRow.DismissButtonTargetVisibilityListener, ParentAlphaListener {

    private final boolean mDontModifyCorners;
    private Drawable mBackground;
    private int mClipTopAmount;
    private int mTopOverlap;
    private int mBottomOverlap;
    private int mClipBottomAmount;
    private int mTintColor;
    @Nullable private Integer mRippleColor;
    private final float[] mCornerRadii = new float[8];
    private final float[] mFocusOverlayCornerRadii = new float[8];
    private boolean mBottomIsRounded;
    private boolean mBottomAmountClips = true;
    private int mActualHeight = -1;
    private int mActualWidth = -1;
    private boolean mExpandAnimationRunning;
    private int mExpandAnimationWidth = -1;
    private int mExpandAnimationHeight = -1;
    private int mDrawableAlpha = 255;
    private final ColorStateList mLightColoredStatefulColors;
    private final ColorStateList mDarkColoredStatefulColors;
    private int mNormalColor;
    private final int convexR = 9;
    private final int concaveR = 22;

    // True only if the dismiss button is visible.
    private boolean mDrawDismissButtonCutout = false;

    // For rendering lockscreen notification blur
    private final int mBlurRadius;
    private BackgroundBlurDrawable mBlurDrawable;
    private boolean mShouldBlurBehind;
    private boolean mFocused;
    private int mBlurDrawableAlpha = 255;
    private final AlphaPropagationHelper mAlphaPropagationHelper = new AlphaPropagationHelper(
            combinedAlpha -> {
                mBlurDrawableAlpha = (int) (255 * combinedAlpha);

                if (mBlurDrawable != null) {
                    boolean needsToRefresh = mBlurDrawableAlpha > 0
                            && mBlurDrawable.getAlpha() == 0;

                    mBlurDrawable.setAlpha(mBlurDrawableAlpha);

                    // Force invalidate so that BackgroundBlurDrawable can get its dummy
                    // RenderNode to redraw and then trigger its internal position update
                    // listener to get the render node bounds to send to SF. Without this,
                    // the position update listener stops listening when alpha is set to 0.
                    // Without any redraw that involves a position update, the internal bounds
                    // don't get updated.
                    if (needsToRefresh) {
                        invalidate();
                    }
                }
            });

    private static final int MAX_INTRA_BLUR_RADIUS_PX = 32;
    private static final float MAX_GLASS_RIM_DP = 3.5f;
    private static final float MIN_POSITIVE_GLASS_CORNER_DP = 6.0f;

    private boolean mIsBlurSupported = false;
    @Nullable private GlassShaderRenderer mGlassRenderer;
    @Nullable private ExpressiveGlassSpec mGlassSpec;
    private volatile float mGlassLightX = ExpressiveGlassShader.DEFAULT_LIGHT_DIR_X;
    private volatile float mGlassLightY = ExpressiveGlassShader.DEFAULT_LIGHT_DIR_Y;
    private boolean mGlassSpecRegistered = false;
    private boolean mGlassTiltListenerRegistered = false;
    private boolean mIsAggregatedVisible = false;
    private boolean mModifiedBlurDrawableRadius = false;
    private boolean mUsingIntraBackdropBlur = false;
    private int mAppliedIntraBlurRadius = -1;
    @Nullable private ViewOutlineProvider mSavedOutlineProvider;
    private boolean mSavedClipToOutline = false;
    private final Rect mGlassOutlineBounds = new Rect();
    private final Path mGlassOutlinePath = new Path();
    private final float[] mFlooredGlassRadii = new float[8];
    private final float[] mFlooredBackgroundRadii = new float[8];
    private boolean mAppliedFlooredBackgroundRadii = false;
    private final ViewOutlineProvider mGlassOutlineProvider = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            if (mGlassOutlineBounds.isEmpty()) {
                outline.setEmpty();
                return;
            }
            float minCornerPx =
                    MIN_POSITIVE_GLASS_CORNER_DP * view.getResources().getDisplayMetrics().density;
            float topR = floorPositiveCornerRadius(mCornerRadii[0], minCornerPx);
            float bottomR = floorPositiveCornerRadius(mCornerRadii[4], minCornerPx);
            if (Math.abs(topR - bottomR) <= 0.5f) {
                outline.setRoundRect(mGlassOutlineBounds, Math.max(0f, topR));
            } else {
                for (int i = 0; i < 8; i++) {
                    mFlooredGlassRadii[i] =
                            floorPositiveCornerRadius(mCornerRadii[i], minCornerPx);
                }
                mGlassOutlinePath.reset();
                mGlassOutlinePath.addRoundRect(
                        mGlassOutlineBounds.left,
                        mGlassOutlineBounds.top,
                        mGlassOutlineBounds.right,
                        mGlassOutlineBounds.bottom,
                        mFlooredGlassRadii,
                        Path.Direction.CW);
                outline.setPath(mGlassOutlinePath);
            }
        }
    };
    private final Consumer<ExpressiveGlassSpec> mGlassSpecListener = spec -> {
        mGlassSpec = spec;
        syncGlassState();
        invalidate();
    };
    private final GlassLightTiltTracker.TiltFloatListener mGlassTiltListener = (lx, ly) -> {
        mGlassLightX = lx;
        mGlassLightY = ly;
        if (isNotifGlassVisible()) {
            invalidate();
        }
    };

    public NotificationBackgroundView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDontModifyCorners = getResources().getBoolean(R.bool.config_clipNotificationsToOutline);
        mLightColoredStatefulColors = getResources().getColorStateList(
                R.color.notification_state_color_light);
        mDarkColoredStatefulColors = getResources().getColorStateList(
                R.color.notification_state_color_dark);
        updateNormalColor();
        mBlurRadius = getResources().getDimensionPixelSize(
                R.dimen.notification_background_blur_radius);
    }

    private void updateNormalColor() {
        if (mIsBlurSupported) {
            mNormalColor = SurfaceEffectColors.surfaceEffect1(getContext());
        } else {
            mNormalColor = mContext.getColor(
                    com.android.internal.R.color.materialColorSurfaceContainerHigh);
        }
    }

    /** Sets whether blur/translucency is supported for notification rows. */
    public void setIsBlurSupported(boolean isBlurSupported) {
        if (mIsBlurSupported != isBlurSupported) {
            mIsBlurSupported = isBlurSupported;
            updateNormalColor();
            setStatefulColors();
            if (isNotifGlassActive() || mUsingIntraBackdropBlur) {
                syncGlassState();
            }
            invalidate();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        createBlurDrawableIfNull();
        updateBlurDrawableVisibility();
        mIsAggregatedVisible = getWindowVisibility() == VISIBLE && isShown();
        registerGlassSpecListener();
    }

    @Override
    protected void onDetachedFromWindow() {
        mIsAggregatedVisible = false;
        unregisterGlassListeners();
        clearIntraBackdropBlur();
        if (mBlurDrawable != null) {
            // Setting the blur drawable to invisible so that BackgroundBlurDrawable.Aggregator
            // stops holding a reference to this drawable in order to be garbage collected.
            mBlurDrawable.setVisible(false /* visible */, false /* restart */);
        }
        mBlurDrawable = null;

        super.onDetachedFromWindow();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (mIsAggregatedVisible != isVisible || !mGlassSpecRegistered) {
            mIsAggregatedVisible = isVisible;
            syncGlassState();
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed) {
            if (isNotifGlassActive() || mUsingIntraBackdropBlur) {
                syncGlassState();
            }
            if (mUsingIntraBackdropBlur) {
                updateIntraBackdropOutline();
            }
        }
    }

    private boolean isBackgroundDrawableVisible() {
        return mBackground != null
                && mDrawableAlpha > 0
                && (getActualHeight()
                        - Math.max(mClipTopAmount, mTopOverlap)
                        - Math.max(mClipBottomAmount, mBottomOverlap)) > 2;
    }

    @VisibleForTesting
    public boolean shouldDrawNotificationGlassForTest() {
        return isNotifGlassActive() && !mExpandAnimationRunning && isBackgroundDrawableVisible();
    }

    @VisibleForTesting
    public float getLastGlassRimWidthPxForTest() {
        return mGlassRenderer != null ? mGlassRenderer.getLastRimWidthPx() : 0f;
    }

    private boolean isNotifGlassActive() {
        return mGlassSpec != null
                && mGlassSpec.isSurfaceActive(GlassSurface.SHADE_NOTIFICATIONS);
    }

    private boolean isNotifGlassVisible() {
        return isNotifGlassActive()
                && mIsAggregatedVisible
                && isShown()
                && getWindowVisibility() == VISIBLE;
    }

    private boolean tryRegisterGlassSpecListener() {
        if (mGlassSpecRegistered || !isAttachedToWindow()) {
            return mGlassSpecRegistered;
        }
        ExpressiveGlassRepository repo = ExpressiveGlassRepository.getOrNull();
        if (repo != null) {
            mGlassSpecRegistered = true;
            mGlassSpec = repo.getSpec().getValue();
            repo.addSpecListener(mGlassSpecListener, false);
            return true;
        }
        return false;
    }

    private void registerGlassSpecListener() {
        tryRegisterGlassSpecListener();
        syncGlassState();
    }

    private void unregisterGlassListeners() {
        if (mGlassSpecRegistered) {
            mGlassSpecRegistered = false;
            ExpressiveGlassRepository repo = ExpressiveGlassRepository.getOrNull();
            if (repo != null) {
                repo.removeSpecListener(mGlassSpecListener);
            }
        }
        unregisterTiltListener();
    }

    private void unregisterTiltListener() {
        if (!mGlassTiltListenerRegistered) {
            return;
        }
        mGlassTiltListenerRegistered = false;
        GlassLightTiltTracker tracker = GlassLightTiltTracker.getOrNull();
        if (tracker != null) {
            tracker.removeTiltFloatListener(mGlassTiltListener);
        }
    }

    private void syncGlassState() {
        if (!mGlassSpecRegistered) {
            tryRegisterGlassSpecListener();
        }
        boolean active = isNotifGlassActive();
        if (active && mGlassRenderer == null) {
            mGlassRenderer = new GlassShaderRenderer();
        }
        boolean visibleGlass = isNotifGlassVisible();
        GlassLightTiltTracker tracker = GlassLightTiltTracker.getOrNull();
        if (visibleGlass && mGlassSpec != null && mGlassSpec.getTiltEnabled()) {
            if (!mGlassTiltListenerRegistered && tracker != null) {
                mGlassTiltListenerRegistered = true;
                tracker.addTiltFloatListener(mGlassTiltListener);
            }
        } else {
            unregisterTiltListener();
        }

        if (mBlurDrawable != null && mShouldBlurBehind) {
            if (active && mGlassSpec != null) {
                int scaled = mGlassSpec.scaledBlurRadiusPx(mBlurRadius);
                if (scaled > 0) {
                    mBlurDrawable.setBlurRadius(scaled);
                    mModifiedBlurDrawableRadius = true;
                }
            } else if (mModifiedBlurDrawableRadius) {
                mBlurDrawable.setBlurRadius(mBlurRadius);
                mModifiedBlurDrawableRadius = false;
            }
        }

        boolean crossWindowBlurActive = mIsBlurSupported
                || (isLockscreenBlurForNotificationsEnabled()
                        && mBlurDrawable != null
                        && mShouldBlurBehind);
        boolean wantFlooredRadii = active
                && !mExpandAnimationRunning
                && isBackgroundDrawableVisible();
        if (wantFlooredRadii != mAppliedFlooredBackgroundRadii) {
            updateBackgroundRadii();
        }
        boolean focusActive = mFocused || isFocused();
        boolean wantIntraBackdrop = visibleGlass
                && !mExpandAnimationRunning
                && isBackgroundDrawableVisible()
                && !crossWindowBlurActive
                && !focusActive;
        if (wantIntraBackdrop && mGlassSpec != null) {
            int radius = Math.min(
                    MAX_INTRA_BLUR_RADIUS_PX,
                    mGlassSpec.scaledBlurRadiusPx(mBlurRadius));
            if (radius > 0) {
                applyIntraBackdropBlur(radius);
            } else {
                clearIntraBackdropBlur();
            }
        } else {
            clearIntraBackdropBlur();
        }
    }

    @VisibleForTesting
    public int getAppliedIntraBlurRadiusForTest() {
        return mAppliedIntraBlurRadius;
    }

    private void applyIntraBackdropBlur(int radiusPx) {
        if (!mUsingIntraBackdropBlur) {
            mSavedOutlineProvider = getOutlineProvider();
            mSavedClipToOutline = getClipToOutline();
            setOutlineProvider(mGlassOutlineProvider);
            setClipToOutline(true);
            mUsingIntraBackdropBlur = true;
        }
        updateIntraBackdropOutline();
        if (mAppliedIntraBlurRadius != radiusPx) {
            mAppliedIntraBlurRadius = radiusPx;
            RenderEffect effect = ExpressiveGlassShader.INSTANCE.createBackdropEffect(radiusPx);
            setBackdropRenderEffect(effect);
        }
    }

    private void clearIntraBackdropBlur() {
        if (!mUsingIntraBackdropBlur) {
            return;
        }
        mUsingIntraBackdropBlur = false;
        mAppliedIntraBlurRadius = -1;
        setBackdropRenderEffect(null);
        setClipToOutline(mSavedClipToOutline);
        setOutlineProvider(mSavedOutlineProvider);
        mSavedOutlineProvider = null;
        mGlassOutlineBounds.setEmpty();
    }

    private void updateIntraBackdropOutline() {
        int top = Math.max(mClipTopAmount, mTopOverlap);
        int clipBottom = Math.max(mClipBottomAmount, mBottomOverlap);
        int bottom = Math.max(top, getActualHeight() - clipBottom);
        int w = getActualWidth();
        if (w <= 0) {
            w = getWidth();
        }
        if (bottom <= top) {
            bottom = Math.max(top, getHeight());
        }
        boolean alignedRight = isAlignedToRight();
        int viewW = getWidth();
        int left = (alignedRight && viewW > w) ? viewW - w : 0;
        int right = left + w;
        if (mGlassOutlineBounds.left != left
                || mGlassOutlineBounds.top != top
                || mGlassOutlineBounds.right != right
                || mGlassOutlineBounds.bottom != bottom) {
            mGlassOutlineBounds.set(left, top, right, bottom);
            invalidateOutline();
        }
    }

    private static float floorPositiveCornerRadius(float radiusPx, float minPositiveRadiusPx) {
        return radiusPx > 0.5f ? Math.max(radiusPx, minPositiveRadiusPx) : Math.max(0f, radiusPx);
    }

    private void drawGlassOverlayIfActive(Canvas canvas, @Nullable Rect bounds) {
        if (!isNotifGlassActive()
                || mExpandAnimationRunning
                || !isBackgroundDrawableVisible()
                || bounds == null
                || mGlassRenderer == null) {
            return;
        }
        int w = bounds.width();
        int h = bounds.height();
        if (w <= 1 || h <= 1) {
            return;
        }
        int alpha = Math.max(0, Math.min(255, mDrawableAlpha));
        if (alpha == 0) {
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        float minCornerPx = MIN_POSITIVE_GLASS_CORNER_DP * density;
        float rTL = floorPositiveCornerRadius(mCornerRadii[0], minCornerPx);
        float rTR = floorPositiveCornerRadius(mCornerRadii[2], minCornerPx);
        float rBR = floorPositiveCornerRadius(mCornerRadii[4], minCornerPx);
        float rBL = floorPositiveCornerRadius(mCornerRadii[6], minCornerPx);
        boolean lightTheme = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES;
        // setDrawableAlpha() mutates only mBackground.setAlpha() and mBlurDrawable alpha (via
        // mAlphaPropagationHelper.setSelfAlpha), never View.setAlpha() or RenderNode alpha, so
        // saveLayerAlpha attenuates the glass rim overlay strictly once (linear alpha, no alpha^2).
        int save = (alpha < 255)
                ? canvas.saveLayerAlpha(
                        bounds.left, bounds.top, bounds.right, bounds.bottom, alpha)
                : canvas.save();
        canvas.translate(bounds.left, bounds.top);
        mGlassRenderer.draw(
                canvas,
                w,
                h,
                rTL,
                rTR,
                rBR,
                rBL,
                mGlassSpec,
                density,
                mGlassLightX,
                mGlassLightY,
                w * 0.5f,
                h * 0.5f,
                0f,
                lightTheme,
                0f,
                MAX_GLASS_RIM_DP * density);
        canvas.restoreToCount(save);
    }

    @Override
    public void onTargetVisibilityChanged(boolean targetVisible) {
        if (NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode()) {
            return;
        }

        if (mDrawDismissButtonCutout != targetVisible) {
            mDrawDismissButtonCutout = targetVisible;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float clipTop = Math.max(mClipTopAmount, mTopOverlap);
        int clipBottomAmount = Math.max(mClipBottomAmount, mBottomOverlap);
        if (clipTop + clipBottomAmount < getActualHeight() || mExpandAnimationRunning) {
            canvas.save();
            if (!mExpandAnimationRunning) {
                canvas.clipRect(0, clipTop, getWidth(),
                        getActualHeight() - clipBottomAmount);
            }

            if (!NotificationAddXOnHoverToDismiss.isEnabled()) {
                if (mBackground != null) {
                    Rect bounds = calculateBackgroundBoundsInLegacyMode();
                    if (isLockscreenBlurForNotificationsEnabled() && mBlurDrawable != null
                            && mShouldBlurBehind) {
                        mBlurDrawable.setBounds(bounds.left, bounds.top, bounds.right,
                                bounds.bottom);
                        updateBlurDrawableCornerRadii();
                        mBlurDrawable.draw(canvas);
                    }

                    mBackground.setBounds(bounds);
                    mBackground.draw(canvas);
                    drawGlassOverlayIfActive(canvas, bounds);
                }
                canvas.restore();
                return;
            }

            Rect backgroundBounds = null;
            if (mBackground != null || mDrawDismissButtonCutout) {
                backgroundBounds = calculateBackgroundBounds();
            }

            if (mDrawDismissButtonCutout) {
                canvas.clipPath(calculateDismissButtonCutoutPath(backgroundBounds));
            }
            if (isLockscreenBlurForNotificationsEnabled() && mBlurDrawable != null
                    && mShouldBlurBehind) {
                mBlurDrawable.setBounds(backgroundBounds);
                updateBlurDrawableCornerRadii();
                mBlurDrawable.draw(canvas);
            }
            if (mBackground != null) {
                mBackground.setBounds(backgroundBounds);
                mBackground.draw(canvas);
                drawGlassOverlayIfActive(canvas, backgroundBounds);
            }

            canvas.restore();
        }
    }

    @Override
    public void onParentAlphaChanged(float alpha) {
        mAlphaPropagationHelper.setParentAlpha(alpha);
    }

    private Path calculateDismissButtonCutoutPath(Rect backgroundBounds) {
        // TODO(b/365585705): Adapt to RTL after the UX design is finalized.

        NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode();

        Path path = new Path();

        final int left = backgroundBounds.left;
        final int right = backgroundBounds.right;
        final int top = backgroundBounds.top;
        final int bottom = backgroundBounds.bottom;

        // Generate the path clockwise from the left-top corner.
        path.moveTo(left, top);
        path.lineTo(right - 2 * convexR - concaveR, top);
        path.quadTo(right - convexR - concaveR, top, right - convexR - concaveR,
                top + convexR);
        path.quadTo(right - convexR - concaveR, top + convexR + concaveR, right - convexR,
                top + convexR + concaveR);
        path.quadTo(right, top + convexR + concaveR, right, top + 2 * convexR + concaveR);
        path.lineTo(right, bottom);
        path.lineTo(left, bottom);
        path.lineTo(left, top);

        return path;
    }

    private Rect calculateBackgroundBounds() {
        NotificationAddXOnHoverToDismiss.isUnexpectedlyInLegacyMode();

        int top = 0;
        int bottom = getActualHeight();
        if (mBottomIsRounded
                && mBottomAmountClips
                && !mExpandAnimationRunning) {
            bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
        }
        final boolean alignedToRight = isAlignedToRight();
        final int width = getWidth();
        final int actualWidth = getActualWidth();

        int left = alignedToRight ? width - actualWidth : 0;
        int right = alignedToRight ? width : actualWidth;

        if (mExpandAnimationRunning) {
            // Horizontally center this background view inside of the container
            left = (int) ((width - actualWidth) / 2.0f);
            right = (int) (left + actualWidth);
        }

        return new Rect(left, top, right, bottom);
    }

    /**
     * @return Whether the background view should be right-aligned. This only matters if the
     * actualWidth is different than the full (measured) width. In other words, this is used to
     * define the short-shelf alignment.
     */
    protected boolean isAlignedToRight() {
        return isLayoutRtl();
    }

    private Rect calculateBackgroundBoundsInLegacyMode() {
        NotificationAddXOnHoverToDismiss.assertInLegacyMode();

        int top = 0;
        int bottom = getActualHeight();
        if (mBottomIsRounded
                && mBottomAmountClips
                && !mExpandAnimationRunning) {
            bottom -= Math.max(mClipBottomAmount, mBottomOverlap);
        }

        final boolean alignedToRight = isAlignedToRight();
        final int width = getWidth();
        final int actualWidth = getActualWidth();

        int left = alignedToRight ? width - actualWidth : 0;
        int right = alignedToRight ? width : actualWidth;

        if (mExpandAnimationRunning) {
            // Horizontally center this background view inside of the container
            left = (int) ((width - actualWidth) / 2.0f);
            right = (int) (left + actualWidth);
        }

        return new Rect(left, top, right, bottom);
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return super.verifyDrawable(who) || who == mBackground;
    }

    @Override
    protected void drawableStateChanged() {
        setState(getDrawableState());
        // Force a redraw to clear the focus ring when focus is lost.
        invalidate();
    }

    @Override
    public void drawableHotspotChanged(float x, float y) {
        if (mBackground != null) {
            mBackground.setHotspot(x, y);
        }
    }

    public void setShouldBlurBehind(boolean shouldBlurBehind) {
        if (!isLockscreenBlurForNotificationsEnabled() || mShouldBlurBehind == shouldBlurBehind) {
            return;
        }

        mShouldBlurBehind = shouldBlurBehind;

        if (isAttachedToWindow()) {
            createBlurDrawableIfNull();
            updateBlurDrawableVisibility();
            syncGlassState();
        }
    }

    private void createBlurDrawableIfNull() {
        if (mShouldBlurBehind && mBlurDrawable == null) {
            mBlurDrawable = getViewRootImpl().createBackgroundBlurDrawable();
            int initialBlur = isNotifGlassActive()
                    ? mGlassSpec.scaledBlurRadiusPx(mBlurRadius)
                    : mBlurRadius;
            mBlurDrawable.setBlurRadius(initialBlur > 0 ? initialBlur : mBlurRadius);
            mBlurDrawable.setXfermode(null);
            updateBackgroundRadii();
            mBlurDrawable.setVisible(false, false);
            mBlurDrawable.setAlpha(mBlurDrawableAlpha);
        }
    }

    private void updateBlurDrawableVisibility() {
        if (mBlurDrawable != null) {
            // If we don't need to render blur, making the drawable invisible will stop ViewRootImpl
            // from dispatching its bounds to SF.
            mBlurDrawable.setVisible(mShouldBlurBehind, false);
            if (!mShouldBlurBehind) {
                mBlurDrawable.setBounds(0, 0, 0, 0);
            } else {
                // TODO(b/549753760): Best thing we can do right now to fetch the blur drawable
                // bounds to send to SF when it becomes visible. BackgroundBlurDrawble stops
                // tracking its position when it's made invisible. We should change that logic in
                // the future to continue tracking, while only dispatching when it's visible, but
                // for now this is the best we can do.
                invalidate();
            }
        }
    }

    private void updateFocusRingAppearanceIfFocused(@Nullable FocusRingDrawable focusRingDrawable) {
        if (focusRingDrawable != null && mFocused) {
            focusRingDrawable.updateFocusRingShapeAppearanceFromWrappedDrawable();
        }
    }

    /**
     * Stateful colors are colors that will overlay on the notification original color when one of
     * hover states, pressed states or other similar states is activated.
     */
    private void setStatefulColors() {
        Drawable statefulLayer = getStatefulBackgroundLayer();
        if (statefulLayer == null) {
            return;
        }
        if (mTintColor != mNormalColor) {
            ColorStateList newColor = ContrastColorUtil.isColorDark(mTintColor)
                    ? mDarkColoredStatefulColors : mLightColoredStatefulColors;
            ((GradientDrawable) statefulLayer.mutate()).setColor(newColor);
        }
    }

    /**
     * Sets a background drawable. As we need to change our bounds independently of layout, we need
     * the notion of a background independently of the regular View background..
     */
    public void setCustomBackground(Drawable background) {
        if (mBackground != null) {
            mBackground.setCallback(null);
            unscheduleDrawable(mBackground);
        }
        mBackground = background;
        mRippleColor = null;
        mBackground.mutate();
        if (mBackground != null) {
            mBackground.setCallback(this);
            setTint(mTintColor);
        }
        if (mBackground instanceof RippleDrawable) {
            ((RippleDrawable) mBackground).setForceSoftware(true);
        }
        updateBackgroundRadii();
        if (isNotifGlassActive() || mUsingIntraBackdropBlur) {
            syncGlassState();
        }
        invalidate();
    }

    public void setCustomBackground(int drawableResId) {
        final Drawable d = mContext.getDrawable(drawableResId);
        setCustomBackground(d);
    }

    public Drawable getBaseBackgroundLayer() {
        return ((LayerDrawable) mBackground).getDrawable(0);
    }

    private Drawable getStatefulBackgroundLayer() {
        Drawable layer = ((LayerDrawable) mBackground).getDrawable(1);
        if (layer instanceof DrawableWrapper wrapper) {
            return wrapper.getDrawable();
        }
        return layer;
    }

    public void setTint(int tintColor) {
        Drawable baseLayer = getBaseBackgroundLayer();
        if (mIsBlurSupported) {
            ((GradientDrawable) baseLayer.mutate()).setColor(tintColor);
        } else {
            baseLayer.mutate().setTintMode(PorterDuff.Mode.SRC_ATOP);
            baseLayer.setTint(tintColor);
        }
        mTintColor = tintColor;
        setStatefulColors();
        invalidate();
    }

    public void setActualHeight(int actualHeight) {
        if (mExpandAnimationRunning) {
            return;
        }
        boolean wasVisible = isBackgroundDrawableVisible();
        mActualHeight = actualHeight;
        if (wasVisible != isBackgroundDrawableVisible()
                && (isNotifGlassActive() || mUsingIntraBackdropBlur)) {
            syncGlassState();
        } else if (mUsingIntraBackdropBlur) {
            updateIntraBackdropOutline();
        }
        invalidate();
    }

    private int getActualHeight() {
        if (mExpandAnimationRunning && mExpandAnimationHeight > -1) {
            return mExpandAnimationHeight;
        } else if (mActualHeight > -1) {
            return mActualHeight;
        }
        return getHeight();
    }

    public void setActualWidth(int actualWidth) {
        mActualWidth = actualWidth;
    }

    private int getActualWidth() {
        if (mExpandAnimationRunning && mExpandAnimationWidth > -1) {
            return mExpandAnimationWidth;
        } else if (mActualWidth > -1) {
            return mActualWidth;
        }
        return getWidth();
    }

    public void setClipTopAmount(int clipTopAmount) {
        boolean wasVisible = isBackgroundDrawableVisible();
        mClipTopAmount = clipTopAmount;
        if (wasVisible != isBackgroundDrawableVisible()
                && (isNotifGlassActive() || mUsingIntraBackdropBlur)) {
            syncGlassState();
        } else if (mUsingIntraBackdropBlur) {
            updateIntraBackdropOutline();
        }
        invalidate();
    }

    /**
     * Sets the overlap on the top of the view with other views. As a result we should clip the
     * background and content such that no overlap is visible anymore.
     * This is related to setClipTopAmount, however it is a separate way to clip which is usually
     * then combined with the clipTopAmount to take the maximum.
     */
    public void setTopOverlap(int topOverlap) {
        boolean wasVisible = isBackgroundDrawableVisible();
        mTopOverlap = topOverlap;
        if (wasVisible != isBackgroundDrawableVisible()
                && (isNotifGlassActive() || mUsingIntraBackdropBlur)) {
            syncGlassState();
        } else if (mUsingIntraBackdropBlur) {
            updateIntraBackdropOutline();
        }
        invalidate();
    }

    /**
     * Sets the overlap on the bottom of the view with other views. As a result we should clip the
     * background and content such that no overlap is visible anymore.
     * This is related to setClipBottomAmount, however it is a separate way to clip which is usually
     * then combined with the clipBottomAmount to take the maximum.
     */
    public void setBottomOverlap(int bottomOverlap) {
        boolean wasVisible = isBackgroundDrawableVisible();
        mBottomOverlap = bottomOverlap;
        if (wasVisible != isBackgroundDrawableVisible()
                && (isNotifGlassActive() || mUsingIntraBackdropBlur)) {
            syncGlassState();
        } else if (mUsingIntraBackdropBlur) {
            updateIntraBackdropOutline();
        }
        invalidate();
    }

    public void setClipBottomAmount(int clipBottomAmount) {
        boolean wasVisible = isBackgroundDrawableVisible();
        mClipBottomAmount = clipBottomAmount;
        if (wasVisible != isBackgroundDrawableVisible()
                && (isNotifGlassActive() || mUsingIntraBackdropBlur)) {
            syncGlassState();
        } else if (mUsingIntraBackdropBlur) {
            updateIntraBackdropOutline();
        }
        invalidate();
    }

    @Override
    public boolean hasOverlappingRendering() {

        // Prevents this view from creating a layer when alpha is animating.
        return false;
    }

    private boolean isFocused(int[] drawableState) {
        if (drawableState != null) {
            for (int state : drawableState) {
                if (state == android.R.attr.state_focused) {
                    return true;
                }
            }
        }
        return false;
    }

    public void setState(int[] drawableState) {
        if (mBackground != null && mBackground.isStateful()) {
            mBackground.setState(drawableState);
        }
        boolean focused = isFocused(drawableState);
        if (mFocused != focused) {
            mFocused = focused;
            updateFocusRingAppearanceIfFocused(FocusRingDrawable.find(mBackground));
            if (isNotifGlassActive() || mUsingIntraBackdropBlur) {
                syncGlassState();
            }
        }
    }

    public void setRippleColor(int color) {
        if (mBackground instanceof RippleDrawable) {
            RippleDrawable ripple = (RippleDrawable) mBackground;
            ripple.setColor(ColorStateList.valueOf(color));
            mRippleColor = color;
        } else {
            mRippleColor = null;
        }
    }

    public void setDrawableAlpha(int drawableAlpha) {
        boolean wasVisible = isBackgroundDrawableVisible();
        mDrawableAlpha = drawableAlpha;
        if (mExpandAnimationRunning) {
            return;
        }
        if (mBackground != null) {
            mBackground.setAlpha(drawableAlpha);
        }
        mAlphaPropagationHelper.setSelfAlpha(drawableAlpha / 255.0f);
        if (wasVisible != isBackgroundDrawableVisible()
                && (isNotifGlassActive() || mUsingIntraBackdropBlur)) {
            syncGlassState();
        }
        if (isNotifGlassActive()) {
            invalidate();
        }
    }

    /**
     * Sets the current top and bottom radius for this background.
     */
    public void setRadius(float topRoundness, float bottomRoundness) {
        if (topRoundness == mCornerRadii[0] && bottomRoundness == mCornerRadii[4]) {
            return;
        }
        mBottomIsRounded = bottomRoundness != 0.0f;
        mCornerRadii[0] = topRoundness;
        mCornerRadii[1] = topRoundness;
        mCornerRadii[2] = topRoundness;
        mCornerRadii[3] = topRoundness;
        mCornerRadii[4] = bottomRoundness;
        mCornerRadii[5] = bottomRoundness;
        mCornerRadii[6] = bottomRoundness;
        mCornerRadii[7] = bottomRoundness;
        updateBackgroundRadii();
        if (mUsingIntraBackdropBlur) {
            updateIntraBackdropOutline();
            invalidateOutline();
        }
    }

    public void setBottomAmountClips(boolean clips) {
        if (clips != mBottomAmountClips) {
            mBottomAmountClips = clips;
            invalidate();
        }
    }

    @VisibleForTesting
    protected boolean isBlurEnabled() {
        return mBlurDrawable != null;
    }

    private float[] resolveEffectiveBackgroundRadii(boolean floorForGlass) {
        if (!floorForGlass) {
            return mCornerRadii;
        }
        float minCornerPx =
                MIN_POSITIVE_GLASS_CORNER_DP * getResources().getDisplayMetrics().density;
        for (int i = 0; i < 8; i++) {
            mFlooredBackgroundRadii[i] = floorPositiveCornerRadius(mCornerRadii[i], minCornerPx);
        }
        return mFlooredBackgroundRadii;
    }

    private void updateBackgroundRadii() {
        if (mDontModifyCorners) {
            return;
        }
        boolean floorForGlass = isNotifGlassActive()
                && !mExpandAnimationRunning
                && isBackgroundDrawableVisible();
        mAppliedFlooredBackgroundRadii = floorForGlass;
        float[] targetRadii = resolveEffectiveBackgroundRadii(floorForGlass);
        if (mBackground instanceof LayerDrawable layerDrawable) {
            int numberOfLayers = layerDrawable.getNumberOfLayers();
            for (int i = 0; i < numberOfLayers; i++) {
                Drawable layer = layerDrawable.getDrawable(i);
                Drawable drawable =
                        layer instanceof DrawableWrapper
                                ? ((DrawableWrapper) layer).getDrawable()
                                : layer;
                if (drawable instanceof GradientDrawable gradient) {
                    gradient.setCornerRadii(targetRadii);
                    if (layer instanceof FocusRingDrawable focusRingDrawable) {
                        updateFocusRingAppearanceIfFocused(focusRingDrawable);
                    }
                }
            }
        }
        if (mUsingIntraBackdropBlur) {
            invalidateOutline();
        }
        updateBlurDrawableCornerRadii();
    }

    private void updateBlurDrawableCornerRadii() {
        if (mBlurDrawable != null && mShouldBlurBehind) {
            float[] r = resolveEffectiveBackgroundRadii(mAppliedFlooredBackgroundRadii);
            mBlurDrawable.setCornerRadius(r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7]);
        }
    }

    /** Set the current expand animation size. */
    public void setExpandAnimationSize(int width, int height) {
        mExpandAnimationHeight = height;
        mExpandAnimationWidth = width;
        invalidate();
    }

    public void setExpandAnimationRunning(boolean running) {
        mExpandAnimationRunning = running;
        if (mBackground instanceof LayerDrawable) {
            GradientDrawable gradientDrawable =
                    (GradientDrawable) ((LayerDrawable) mBackground).getDrawable(0);
            // Speed optimization: disable AA if transfer mode is not SRC_OVER. AA is not easy to
            // spot during animation anyways.
            gradientDrawable.setAntiAlias(!running);
        }
        if (!mExpandAnimationRunning) {
            setDrawableAlpha(mDrawableAlpha);
        }
        if (isNotifGlassActive() || mUsingIntraBackdropBlur) syncGlassState();
        invalidate();
    }

    @Override
    public void dump(PrintWriter pw, @NonNull String[] args) {
        pw.println("mDontModifyCorners: " + mDontModifyCorners);
        pw.println("mClipTopAmount: " + mClipTopAmount);
        pw.println("mClipBottomAmount: " + mClipBottomAmount);
        pw.println("mTopOverlap: " + mTopOverlap);
        pw.println("mBottomOverlap: " + mBottomOverlap);
        pw.println("mCornerRadii: " + Arrays.toString(mCornerRadii));
        pw.println("mBottomIsRounded: " + mBottomIsRounded);
        pw.println("mBottomAmountClips: " + mBottomAmountClips);
        pw.println("mActualWidth: " + mActualWidth);
        pw.println("mActualHeight: " + mActualHeight);
        pw.println("mTintColor: " + hexColorString(mTintColor));
        pw.println("mRippleColor: " + hexColorString(mRippleColor));
        pw.println("mBackground: " + DrawableDumpKt.dumpToString(mBackground));
        pw.println("mBlurDrawable: " + DrawableDumpKt.dumpToString(mBlurDrawable));
    }

    /** create a concise dump of this view's colors */
    public String toDumpString() {
        return "<NotificationBackgroundView"
                + " tintColor=" + hexColorString(mTintColor)
                + " rippleColor=" + hexColorString(mRippleColor)
                + " bgColor=" + DrawableDumpKt.getSolidColor(mBackground)
                + " blurEnabled=" + (mBlurDrawable != null)
                + ">";

    }
}
