/*
 * Copyright (C) 2025 The Android Open Source Project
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

package com.android.server.theming;

import static android.util.TypedValue.TYPE_INT_COLOR_ARGB8;

import android.annotation.Hide;
import android.annotation.Nullable;
import android.content.Context;
import android.content.om.FabricatedOverlay;
import android.content.om.OverlayIdentifier;
import android.content.om.OverlayInfo;
import android.content.om.OverlayManagerTransaction;
import android.content.res.Resources;
import android.os.Trace;
import android.os.UserHandle;
import android.util.Slog;

import com.android.internal.R;
import com.android.internal.annotations.VisibleForTesting;
import com.android.server.LocalServices;
import com.android.server.om.OverlayManagerInternal;
import com.android.systemui.monet.ColorScheme;
import com.android.systemui.monet.DynamicColors;

import com.google.ux.material.libmonet.dynamiccolor.DynamicColor;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * A utility class responsible for creating and applying color-based theme overlays.
 * <p>
 * This class encapsulates the logic for generating {@link FabricatedOverlay} instances
 * from a {@link ColorScheme} and committing them to the {@link OverlayManagerInternal}.
 */
@Hide
@VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
public class ThemeOverlayHelper {
    private static final String TAG = "ThemeOverlayHelper";
    private static final String ANDROID_PACKAGE = "android";
    private static final String OVERLAY_BLACK_THEME = "org.expressiveos.overlay.blacktheme";

    private static final String OVERLAY_NAME_DYNAMIC = "dynamic";

    // Unified ExpressiveOS Pure Black zero-chroma dark ramp (matching AndroidBlackTheme).
    private static final int BLACK_SURFACE_DARK = 0xFF000000;
    private static final int BLACK_SURFACE_CONTAINER_LOW_DARK = 0xFF101012;
    private static final int BLACK_SURFACE_CONTAINER_DARK = 0xFF141416;
    private static final int BLACK_SURFACE_CONTAINER_HIGH_DARK = 0xFF18181B;
    private static final int BLACK_SURFACE_CONTAINER_HIGHEST_DARK = 0xFF1C1C1F;
    private static final int BLACK_SURFACE_BRIGHT_DARK = 0xFF222226;
    private static final int BLACK_OUTLINE_DARK = 0xFF8E9099;
    private static final int BLACK_OUTLINE_VARIANT_DARK = 0xFF34343A;
    private static final int BLACK_SHADE_DISABLED_DARK = 0xFF0C0C0E;
    private static final int BLACK_SURFACE_EFFECT_0_DARK = 0xF2101012;

    private final OverlayManagerInternal mOverlayManager;

    ThemeOverlayHelper() {
        mOverlayManager = LocalServices.getService(OverlayManagerInternal.class);
    }

    /**
     * Applies color overlays for a given user based on their current theme state.
     *
     * @param snapshot       The snapshot containing all necessary user, profile, and color info.
     * @param applyToSystem  Whether to apply overlays to the system user as well.
     * @param shouldRegister Whether to register the overlays (true) or just enable them (false).
     */
    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public void applyCurrentStateOverlays(ThemeStatePair.OverlaySnapshot snapshot,
            boolean applyToSystem, boolean shouldRegister) throws CancellationException {
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: applyCurrentStateOverlays");
        try {
            if (shouldRegister || areOverlaysMissing(snapshot.userId())) {
                registerAndEnableOverlays(snapshot, applyToSystem);
            } else if (applyToSystem) {
                enableOverlaysOnly(snapshot);
            }
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);
        }
    }

    private boolean areOverlaysMissing(int userId) {
        final OverlayIdentifier identifier = new OverlayIdentifier(ANDROID_PACKAGE,
                OVERLAY_NAME_DYNAMIC + "_" + userId);
        try {
            if (mOverlayManager.getOverlayInfo(identifier, UserHandle.of(userId)) == null) {
                return true;
            }
        } catch (Exception e) {
            Slog.w(TAG, "Failed to check if overlay exists: " + identifier, e);
            return true;
        }

        return false;
    }

    /**
     * Checks if the dynamic overlay for the given user is correctly enabled in OMS.
     *
     * @param userId The user ID to check.
     * @return {@code true} if the overlay is registered and enabled for the user.
     */
    public boolean isOverlayEnabled(int userId) {
        final OverlayIdentifier identifier = new OverlayIdentifier(ANDROID_PACKAGE,
                OVERLAY_NAME_DYNAMIC + "_" + userId);
        try {
            OverlayInfo info = mOverlayManager.getOverlayInfo(identifier, UserHandle.of(userId));
            return info != null && info.isEnabled();
        } catch (Exception e) {
            Slog.w(TAG, "Failed to check if overlay is enabled: " + identifier, e);
            return false;
        }
    }

    /**
     * Checks if the given ColorSchemes are correctly applied to the user's resources.
     * <p>
     * Note: This is a heuristic check and does not verify every single color. It checks a
     * representative subset of colors to determine if the ColorScheme is generally applied.
     *
     * @param context     The system context.
     * @param userId      The user ID to check.
     * @param darkScheme  The expected dark color scheme.
     * @param lightScheme The expected light color scheme.
     * @return {@code true} if the colors match the expected schemes.
     */
    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public boolean isColorSchemeApplied(Context context, int userId, ColorScheme darkScheme,
            ColorScheme lightScheme) {
        return isColorSchemeApplied(context, userId, darkScheme, lightScheme, false);
    }

    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public boolean isColorSchemeApplied(Context context, int userId, ColorScheme darkScheme,
            ColorScheme lightScheme, boolean blackTheme) {
        return isColorSchemeApplied(context, userId, darkScheme, lightScheme, blackTheme,
                CustomMonetConfig.DEFAULT, null, null);
    }

    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public boolean isColorSchemeApplied(Context context, int userId, ColorScheme darkScheme,
            ColorScheme lightScheme, boolean blackTheme, CustomMonetConfig customMonet,
            @Nullable ColorScheme secondaryDarkScheme,
            @Nullable ColorScheme secondaryLightScheme) {
        Resources res = context.createContextAsUser(UserHandle.of(userId), 0).getResources();

        CustomMonetConfig monet = customMonet == null ? CustomMonetConfig.DEFAULT : customMonet;
        ColorScheme secDark = (monet.secondarySeedColor() != null && secondaryDarkScheme != null)
                ? secondaryDarkScheme : darkScheme;
        ColorScheme secLight = (monet.secondarySeedColor() != null && secondaryLightScheme != null)
                ? secondaryLightScheme : lightScheme;
        try {
            boolean result = checkColorMatch(res, R.color.system_accent1_500_dark,
                    monet.transformColor(darkScheme.getAccent1().getS500(), "accent1_500", true))
                    && checkColorMatch(res, R.color.system_accent1_500_light,
                    monet.transformColor(lightScheme.getAccent1().getS500(), "accent1_500", false))

                    && checkColorMatch(res, R.color.system_accent2_500_dark,
                    monet.transformColor(secDark.getAccent2().getS500(), "accent2_500", true))
                    && checkColorMatch(res, R.color.system_accent2_500_light,
                    monet.transformColor(secLight.getAccent2().getS500(), "accent2_500", false))

                    && checkColorMatch(res, R.color.system_accent3_500_dark,
                    monet.transformColor(secDark.getAccent3().getS500(), "accent3_500", true))
                    && checkColorMatch(res, R.color.system_accent3_500_light,
                    monet.transformColor(secLight.getAccent3().getS500(), "accent3_500", false))

                    && checkColorMatch(res, R.color.system_neutral1_500_dark,
                    blackTheme ? 0xFF74767F : monet.transformColor(
                            darkScheme.getNeutral1().getS500(), "neutral1_500", true))
                    && checkColorMatch(res, R.color.system_neutral1_500_light,
                    monet.transformColor(lightScheme.getNeutral1().getS500(), "neutral1_500",
                            false))

                    && checkColorMatch(res, R.color.system_neutral2_500_dark,
                    blackTheme ? 0xFF74767F : monet.transformColor(
                            darkScheme.getNeutral2().getS500(), "neutral2_500", true))
                    && checkColorMatch(res, R.color.system_neutral2_500_light,
                    monet.transformColor(lightScheme.getNeutral2().getS500(), "neutral2_500",
                            false))

                    && checkColorMatch(res, android.R.color.system_surface_dark,
                    blackTheme ? BLACK_SURFACE_DARK
                            : monet.transformColor(darkScheme.getMaterialScheme().getSurface(),
                                    "surface", true))
                    && checkColorMatch(res, android.R.color.system_outline_variant_dark,
                    blackTheme ? BLACK_OUTLINE_VARIANT_DARK
                            : monet.transformColor(
                                    darkScheme.getMaterialScheme().getOutlineVariant(),
                                    "outline_variant", true))
                    && checkColorMatch(res,
                    android.R.color.system_outline_variant_light,
                    monet.transformColor(lightScheme.getMaterialScheme().getOutlineVariant(),
                            "outline_variant", false))

                    && checkColorMatch(res, android.R.color.system_primary_container_dark,
                    monet.transformColor(darkScheme.getMaterialScheme().getPrimaryContainer(),
                            "primary_container", true))
                    && checkColorMatch(res, android.R.color.system_primary_container_light,
                    monet.transformColor(lightScheme.getMaterialScheme().getPrimaryContainer(),
                            "primary_container", false));

            return result;
        } catch (Resources.NotFoundException e) {
            Slog.w(TAG, "Resource not found while checking if ColorScheme is applied", e);
            return false;
        }
    }

    private boolean checkColorMatch(Resources res, int resId, int schemeValue) {
        int resValue = res.getColor(resId);
        boolean matches = resValue == schemeValue;
        if (!matches) {
            Slog.d(TAG, "Color mismatch for " + res.getResourceName(resId) + ": resValue=0x"
                    + Integer.toHexString(resValue) + ", schemeValue=0x" + Integer.toHexString(
                    schemeValue));
        }
        return matches;
    }

    /**
     * Checks if the dynamic overlay for the given user is registered.
     *
     * @param userId The user ID to check.
     * @return {@code true} if the overlay is registered, {@code false} otherwise.
     */
    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public boolean isOverlayRegistered(int userId) {
        OverlayIdentifier identifier = new OverlayIdentifier(ANDROID_PACKAGE,
                OVERLAY_NAME_DYNAMIC + "_" + userId);
        return mOverlayManager.getOverlayInfo(identifier, UserHandle.of(userId)) != null;
    }

    /**
     * The "Light" path: Only enables existing overlays.
     * Avoids expensive color calculation and object allocation.
     */
    private void enableOverlaysOnly(ThemeStatePair.OverlaySnapshot snapshot) {
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: enableOverlaysOnly");
        try {
            final int userId = snapshot.userId();

            Slog.d(TAG, "Enabling existing overlays for user " + userId);
            if (userId != UserHandle.SYSTEM.getIdentifier()) {
                Slog.d(TAG, "Enabling existing overlays for System User");
            }

            final OverlayManagerTransaction.Builder transaction =
                    new OverlayManagerTransaction.Builder();

            final OverlayIdentifier identifier = new OverlayIdentifier(ANDROID_PACKAGE,
                    OVERLAY_NAME_DYNAMIC + "_" + userId);
            addToTransaction(transaction, identifier, userId, /* applyToSystem */ true,
                    snapshot.profiles());
            addBlackThemeOverlayToTransaction(transaction, snapshot.blackTheme(), userId,
                    /* applyToSystem */ true, snapshot.profiles());
            checkCancellation();

            commitTransaction(transaction);
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);
        }
    }

    /**
     * The "Heavy" path: Creates, Registers, and Enables overlays.
     */
    private void registerAndEnableOverlays(ThemeStatePair.OverlaySnapshot snapshot,
            boolean applyToSystem) {
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: registerAndEnableOverlays");
        try {
            final int userId = snapshot.userId();
            final FabricatedOverlay overlay;
            if (!snapshot.customMonet().isDefault()) {
                overlay = createDynamicOverlay(snapshot.lightScheme(), snapshot.darkScheme(),
                        userId, snapshot.blackTheme(), snapshot.customMonet(),
                        snapshot.secondaryLightScheme(), snapshot.secondaryDarkScheme());
            } else {
                overlay = snapshot.blackTheme()
                        ? createDynamicOverlay(snapshot.lightScheme(), snapshot.darkScheme(),
                                userId, true)
                        : createDynamicOverlay(snapshot.lightScheme(), snapshot.darkScheme(),
                                userId);
            }

            Slog.d(TAG, "Registering and Enabling overlay " + OVERLAY_NAME_DYNAMIC + " for user "
                    + userId + " (blackTheme=" + snapshot.blackTheme() + ")");

            final OverlayManagerTransaction.Builder transaction =
                    new OverlayManagerTransaction.Builder();

            transaction.registerFabricatedOverlay(overlay);
            addToTransaction(transaction, overlay.getIdentifier(), userId, applyToSystem,
                    snapshot.profiles());
            addBlackThemeOverlayToTransaction(transaction, snapshot.blackTheme(), userId,
                    applyToSystem, snapshot.profiles());
            checkCancellation();

            commitTransaction(transaction);
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);
        }
    }

    private void addToTransaction(OverlayManagerTransaction.Builder transaction,
            OverlayIdentifier identifier, int userId, boolean applyToSystem,
            Set<Integer> profileIds) {
        transaction.setEnabled(identifier, true, userId);

        // All generated color overlays must also be applied to the system user for SystemUI.
        if (applyToSystem && userId != UserHandle.SYSTEM.getIdentifier()) {
            transaction.setEnabled(identifier, true, UserHandle.SYSTEM.getIdentifier());
        }

        // And to all associated managed profiles.
        for (int profileId : profileIds) {
            transaction.setEnabled(identifier, true, profileId);
        }
    }

    private void addBlackThemeOverlayToTransaction(OverlayManagerTransaction.Builder transaction,
            boolean enabled, int userId, boolean applyToSystem, Set<Integer> profileIds) {
        if (mOverlayManager == null) {
            return;
        }
        final OverlayIdentifier blackId = new OverlayIdentifier(OVERLAY_BLACK_THEME);
        setStaticOverlayIfPresent(transaction, blackId, enabled, userId);
        if (applyToSystem && userId != UserHandle.SYSTEM.getIdentifier()) {
            setStaticOverlayIfPresent(transaction, blackId, enabled,
                    UserHandle.SYSTEM.getIdentifier());
        }
        for (int profileId : profileIds) {
            setStaticOverlayIfPresent(transaction, blackId, enabled, profileId);
        }
    }

    private void setStaticOverlayIfPresent(OverlayManagerTransaction.Builder transaction,
            OverlayIdentifier identifier, boolean enabled, int targetUserId) {
        try {
            OverlayInfo info = mOverlayManager.getOverlayInfo(identifier,
                    UserHandle.of(targetUserId));
            if (info != null && info.isEnabled() != enabled) {
                transaction.setEnabled(identifier, enabled, targetUserId);
            }
        } catch (Exception e) {
            Slog.w(TAG, "Skipping static overlay " + identifier + " for user " + targetUserId, e);
        }
    }

    private boolean commitTransaction(OverlayManagerTransaction.Builder transaction) {
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: commitTransaction");
        try {
            mOverlayManager.commit(transaction.build());
            return true;
        } catch (SecurityException | IllegalStateException e) {
            Slog.w(TAG, "Could not commit overlays to OverlayManager");
            return false;
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);
        }
    }

    /**
     * Cleans up legacy overlays from previous controllers.
     * This ensures we don't have duplicate or orphaned overlays persisting.
     *
     * @param legacyOverlays A list of legacy overlay identifiers in the format
     *                       "packageName:overlayName".
     */
    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public void cleanupLegacyOverlays(List<String> legacyOverlays) {
        if (legacyOverlays == null || legacyOverlays.isEmpty()) {
            return;
        }

        final OverlayManagerTransaction.Builder transaction =
                new OverlayManagerTransaction.Builder();
        boolean hasRemovals = false;

        for (String overlay : legacyOverlays) {
            String[] split = overlay.split("\\|");
            if (split.length != 2) {
                Slog.w(TAG, "Invalid legacy overlay format: " + overlay);
                continue;
            }

            OverlayIdentifier identifier = new OverlayIdentifier(split[0], split[1]);
            if (mOverlayManager.getOverlayInfo(identifier, UserHandle.SYSTEM) != null) {
                Slog.d(TAG, "Cleaning up legacy overlay: " + overlay);
                transaction.unregisterFabricatedOverlay(identifier);
                hasRemovals = true;
            }
        }

        if (!hasRemovals) {
            return;
        }

        try {
            mOverlayManager.commit(transaction.build());
        } catch (SecurityException | IllegalStateException e) {
            Slog.w(TAG, "Failed to cleanup legacy overlays (this is likely harmless): " + e);
        }
    }


    /**
     * Creates a fabricated overlay for dynamic colors.
     *
     * @param lightColorScheme The color scheme for light theme.
     * @param darkColorScheme  The color scheme for dark theme.
     * @return A fabricated overlay containing dynamic colors.
     */
    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public FabricatedOverlay createDynamicOverlay(ColorScheme lightColorScheme,
            ColorScheme darkColorScheme, int userId) {
        return createDynamicOverlay(lightColorScheme, darkColorScheme, userId, false);
    }

    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public FabricatedOverlay createDynamicOverlay(ColorScheme lightColorScheme,
            ColorScheme darkColorScheme, int userId, boolean blackTheme) {
        return createDynamicOverlay(lightColorScheme, darkColorScheme, userId, blackTheme,
                CustomMonetConfig.DEFAULT, null, null);
    }

    @VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
    public FabricatedOverlay createDynamicOverlay(ColorScheme lightColorScheme,
            ColorScheme darkColorScheme, int userId, boolean blackTheme,
            CustomMonetConfig customMonet,
            @Nullable ColorScheme secondaryLightScheme,
            @Nullable ColorScheme secondaryDarkScheme) {
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: createDynamicOverlay");
        try {
            FabricatedOverlay overlay = new FabricatedOverlay.Builder(ANDROID_PACKAGE,
                    OVERLAY_NAME_DYNAMIC + "_" + userId, ANDROID_PACKAGE).build();

            CustomMonetConfig monet =
                    customMonet == null ? CustomMonetConfig.DEFAULT : customMonet;

            // Neutral palette
            assignColorsToOverlay(overlay, DynamicColors.getAllNeutralPalette(),
                    lightColorScheme, darkColorScheme, "neutral", monet,
                    secondaryLightScheme, secondaryDarkScheme);

            // Accent palette
            assignColorsToOverlay(overlay, DynamicColors.getAllAccentPalette(),
                    lightColorScheme, darkColorScheme, "accent", monet,
                    secondaryLightScheme, secondaryDarkScheme);

            //Themed Colors
            assignColorsToOverlay(overlay, DynamicColors.getAllDynamicColorsMapped(),
                    lightColorScheme, darkColorScheme, "dynamic", monet,
                    secondaryLightScheme, secondaryDarkScheme);

            //Custom Colors
            assignColorsToOverlay(overlay, DynamicColors.getCustomColorsMapped(),
                    lightColorScheme, darkColorScheme, "custom", monet,
                    secondaryLightScheme, secondaryDarkScheme);

            if (blackTheme) {
                applyBlackThemeDarkRamp(overlay);
            }

            return overlay;
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);
        }
    }

    private static void setDarkColor(FabricatedOverlay overlay, String suffix, int argb) {
        overlay.setResourceValue("android:color/system_" + suffix, TYPE_INT_COLOR_ARGB8, argb,
                null);
    }

    private static void applyBlackThemeDarkRamp(FabricatedOverlay overlay) {
        // Zero-chroma neutral1 dark ramp
        setDarkColor(overlay, "neutral1_0_dark", 0xFFFFFFFF);
        setDarkColor(overlay, "neutral1_10_dark", 0xFFFCFCFC);
        setDarkColor(overlay, "neutral1_50_dark", 0xFFF2F2F2);
        setDarkColor(overlay, "neutral1_100_dark", 0xFFE6E6E9);
        setDarkColor(overlay, "neutral1_200_dark", 0xFFCBCBD0);
        setDarkColor(overlay, "neutral1_300_dark", 0xFFAFAFB6);
        setDarkColor(overlay, "neutral1_400_dark", 0xFF91929A);
        setDarkColor(overlay, "neutral1_500_dark", 0xFF74767F);
        setDarkColor(overlay, "neutral1_600_dark", BLACK_SURFACE_BRIGHT_DARK);
        setDarkColor(overlay, "neutral1_700_dark", BLACK_SURFACE_CONTAINER_HIGH_DARK);
        setDarkColor(overlay, "neutral1_800_dark", BLACK_SURFACE_CONTAINER_DARK);
        setDarkColor(overlay, "neutral1_900_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "neutral1_1000_dark", BLACK_SURFACE_DARK);

        // Zero-chroma neutral2 dark ramp
        setDarkColor(overlay, "neutral2_0_dark", 0xFFFFFFFF);
        setDarkColor(overlay, "neutral2_10_dark", 0xFFFCFCFC);
        setDarkColor(overlay, "neutral2_50_dark", 0xFFF1F1F5);
        setDarkColor(overlay, "neutral2_100_dark", 0xFFE2E3E8);
        setDarkColor(overlay, "neutral2_200_dark", 0xFFC5C6CE);
        setDarkColor(overlay, "neutral2_300_dark", 0xFFA9ABB4);
        setDarkColor(overlay, "neutral2_400_dark", BLACK_OUTLINE_DARK);
        setDarkColor(overlay, "neutral2_500_dark", 0xFF74767F);
        setDarkColor(overlay, "neutral2_600_dark", 0xFF585A62);
        setDarkColor(overlay, "neutral2_700_dark", BLACK_OUTLINE_VARIANT_DARK);
        setDarkColor(overlay, "neutral2_800_dark", BLACK_SURFACE_CONTAINER_HIGH_DARK);
        setDarkColor(overlay, "neutral2_900_dark", BLACK_SURFACE_CONTAINER_LOW_DARK);
        setDarkColor(overlay, "neutral2_1000_dark", BLACK_SURFACE_DARK);

        // Material3 dark surfaces & outlines
        setDarkColor(overlay, "background_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "on_background_dark", 0xFFE6E6E9);
        setDarkColor(overlay, "surface_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "on_surface_dark", 0xFFE6E6E9);
        setDarkColor(overlay, "surface_dim_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "surface_container_lowest_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "surface_container_low_dark", BLACK_SURFACE_CONTAINER_LOW_DARK);
        setDarkColor(overlay, "surface_container_dark", BLACK_SURFACE_CONTAINER_DARK);
        setDarkColor(overlay, "surface_container_high_dark", BLACK_SURFACE_CONTAINER_HIGH_DARK);
        setDarkColor(overlay, "surface_container_highest_dark",
                BLACK_SURFACE_CONTAINER_HIGHEST_DARK);
        setDarkColor(overlay, "surface_bright_dark", BLACK_SURFACE_BRIGHT_DARK);
        setDarkColor(overlay, "surface_variant_dark", BLACK_SURFACE_CONTAINER_HIGH_DARK);
        setDarkColor(overlay, "on_surface_variant_dark", 0xFFC5C6CE);
        setDarkColor(overlay, "outline_dark", BLACK_OUTLINE_DARK);
        setDarkColor(overlay, "outline_variant_dark", BLACK_OUTLINE_VARIANT_DARK);

        // SystemUI / Launcher / Shade custom dynamic dark tokens
        setDarkColor(overlay, "under_surface_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "overview_background_dark", BLACK_SURFACE_DARK);
        setDarkColor(overlay, "widget_background_dark", BLACK_SURFACE_CONTAINER_DARK);
        setDarkColor(overlay, "shade_inactive_dark", BLACK_SURFACE_CONTAINER_DARK);
        setDarkColor(overlay, "shade_disabled_dark", BLACK_SHADE_DISABLED_DARK);
        setDarkColor(overlay, "on_shade_inactive_dark", 0xFFE6E6E9);
        setDarkColor(overlay, "on_shade_inactive_variant_dark", 0xFFC5C6CE);
        setDarkColor(overlay, "surface_effect_0_dark", BLACK_SURFACE_EFFECT_0_DARK);
        setDarkColor(overlay, "surface_effect_0_fallback_dark", BLACK_SURFACE_CONTAINER_HIGH_DARK);
        setDarkColor(overlay, "surface_effect_1_dark", BLACK_SURFACE_CONTAINER_DARK);
        setDarkColor(overlay, "surface_effect_2_dark", 0x26FFFFFF);
        setDarkColor(overlay, "surface_effect_3_dark", 0x1AFFFFFF);
        setDarkColor(overlay, "surface_effect_4_dark", 0xD9E6E6E9);
    }

    private void assignColorsToOverlay(FabricatedOverlay overlay,
            Map<String, DynamicColor> colors, ColorScheme lightColorScheme,
            ColorScheme darkColorScheme, String category,
            CustomMonetConfig customMonet,
            @Nullable ColorScheme secondaryLightScheme,
            @Nullable ColorScheme secondaryDarkScheme) {
        final Map<String, int[]> resolvedColors = new HashMap<>(colors.size());
        final CustomMonetConfig monet =
                customMonet == null ? CustomMonetConfig.DEFAULT : customMonet;
        final boolean hasCustomTransform = !monet.isDefault();

        // 1. Calculate all Monet values
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: calculate_" + category);
        colors.forEach((name, color) -> {
            boolean useSecondary = hasCustomTransform
                    && secondaryLightScheme != null
                    && secondaryDarkScheme != null
                    && monet.isSecondaryToken(name);
            ColorScheme targetLight = useSecondary ? secondaryLightScheme : lightColorScheme;
            ColorScheme targetDark = useSecondary ? secondaryDarkScheme : darkColorScheme;
            int lightArgb = color.getArgb(targetLight.getMaterialScheme());
            int darkArgb = color.getArgb(targetDark.getMaterialScheme());
            if (hasCustomTransform) {
                lightArgb = monet.transformColor(lightArgb, name, false);
                darkArgb = monet.transformColor(darkArgb, name, true);
            }
            resolvedColors.put(name, new int[]{lightArgb, darkArgb});
        });
        Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);

        // 2. Assign values to the FabricatedOverlay
        Trace.traceBegin(Trace.TRACE_TAG_SYSTEM_SERVER, "ThemeManager: assign_" + category);
        resolvedColors.forEach((name, argbs) -> {
            String prefix = "android:color/system_" + name;
            overlay.setResourceValue(prefix + "_light", TYPE_INT_COLOR_ARGB8, argbs[0], null);
            overlay.setResourceValue(prefix + "_dark", TYPE_INT_COLOR_ARGB8, argbs[1], null);
        });
        Trace.traceEnd(Trace.TRACE_TAG_SYSTEM_SERVER);
    }

    private void checkCancellation() throws CancellationException {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Operation cancelled");
        }
    }
}
