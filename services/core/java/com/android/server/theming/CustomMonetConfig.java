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

package com.android.server.theming;

import android.annotation.Hide;
import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.theming.ThemeStyle;
import android.graphics.Color;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Slog;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.graphics.ColorUtils;
import com.android.internal.graphics.cam.Cam;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable representation of ExpressiveOS Custom Monet engine parameters stored inside
 * {@link Settings.Secure#THEME_CUSTOMIZATION_OVERLAY_PACKAGES}.
 */
@Hide
@VisibleForTesting(visibility = VisibleForTesting.Visibility.PACKAGE)
public record CustomMonetConfig(
        boolean hasContrastOverride,
        float contrastOverride,
        boolean fidelityEnabled,
        double chromaBoost,
        double chromaAccent1,
        double chromaAccent2,
        double chromaAccent3,
        double chromaNeutral1,
        double chromaNeutral2,
        @Nullable Integer secondarySeedColor,
        double hueShift,
        double toneShiftLight,
        double toneShiftDark
) {
    private static final String TAG = "CustomMonetConfig";

    public static final CustomMonetConfig DEFAULT = new CustomMonetConfig(
            false, 0f, false, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, null, 0.0, 0.0, 0.0);

    public boolean isDefault() {
        return this.equals(DEFAULT);
    }

    public static CustomMonetConfig fromResolver(ContentResolver resolver, int userId) {
        if (resolver == null) {
            return DEFAULT;
        }
        final String json = Settings.Secure.getStringForUser(
                resolver, Settings.Secure.THEME_CUSTOMIZATION_OVERLAY_PACKAGES, userId);
        return fromJson(json);
    }

    public static CustomMonetConfig fromJson(@Nullable String overlayPackageJson) {
        if (TextUtils.isEmpty(overlayPackageJson)) {
            return DEFAULT;
        }
        try {
            JSONObject object = new JSONObject(overlayPackageJson);
            boolean hasContrast = object.has("_contrast_level");
            float contrast = hasContrast
                    ? (float) Math.max(-1.0, Math.min(1.0, object.optDouble("_contrast_level", 0.0)))
                    : 0f;
            boolean fidelity = object.optBoolean("_fidelity_enabled", false);
            double chromaBoost = object.optDouble("_chroma_boost", 0.0);
            double chromaA1 = object.optDouble("_chroma_accent1", 0.0);
            double chromaA2 = object.optDouble("_chroma_accent2", 0.0);
            double chromaA3 = object.optDouble("_chroma_accent3", 0.0);
            double chromaN1 = object.optDouble("_chroma_neutral1", 0.0);
            double chromaN2 = object.optDouble("_chroma_neutral2", 0.0);

            Integer secondarySeed = null;
            String secondarySeedHex = object.optString("_secondary_seed_color", "");
            if (!secondarySeedHex.isEmpty()) {
                try {
                    String colorStr = secondarySeedHex.startsWith("#")
                            ? secondarySeedHex : "#" + secondarySeedHex;
                    secondarySeed = Color.parseColor(colorStr);
                } catch (IllegalArgumentException e) {
                    Slog.w(TAG, "Invalid _secondary_seed_color: " + secondarySeedHex);
                }
            }

            double hueShift = object.optDouble("_hue_shift", 0.0);
            double toneShiftLight = object.optDouble("_tone_shift_light", 0.0);
            double toneShiftDark = object.optDouble("_tone_shift_dark", 0.0);

            return new CustomMonetConfig(
                    hasContrast,
                    contrast,
                    fidelity,
                    chromaBoost,
                    chromaA1,
                    chromaA2,
                    chromaA3,
                    chromaN1,
                    chromaN2,
                    secondarySeed,
                    hueShift,
                    toneShiftLight,
                    toneShiftDark);
        } catch (JSONException e) {
            Slog.w(TAG, "Failed to parse custom Monet settings", e);
            return DEFAULT;
        }
    }

    public int resolveStyle(int baseStyle) {
        return fidelityEnabled ? ThemeStyle.CONTENT : baseStyle;
    }

    public float resolveContrast(float baseContrast) {
        return hasContrastOverride ? contrastOverride : baseContrast;
    }

    public List<Integer> resolvePrimarySeeds(List<Integer> seedArgb) {
        if (hueShift == 0.0 || seedArgb == null || seedArgb.isEmpty()) {
            return seedArgb;
        }
        List<Integer> shifted = new ArrayList<>(seedArgb.size());
        for (int color : seedArgb) {
            shifted.add(applyHueShift(color, hueShift));
        }
        return shifted;
    }

    public boolean isSecondaryToken(String tokenName) {
        if (secondarySeedColor == null || tokenName == null) {
            return false;
        }
        return tokenName.startsWith("accent2")
                || tokenName.startsWith("accent3")
                || tokenName.startsWith("secondary")
                || tokenName.startsWith("on_secondary")
                || tokenName.startsWith("tertiary")
                || tokenName.startsWith("on_tertiary");
    }

    public int transformColor(int argb, String tokenName, boolean isDark) {
        int boosted = boostChromaWith(argb, resolveChromaBoost(tokenName));
        double toneShift = isDark ? toneShiftDark : toneShiftLight;
        return applyToneShift(boosted, toneShift);
    }

    public static int applyHueShift(int argb, double degrees) {
        if (degrees == 0.0) return argb;
        Cam cam = Cam.fromInt(argb);
        float newHue = (float) (((cam.getHue() + degrees) % 360.0 + 360.0) % 360.0);
        int shifted = ColorUtils.CAMToColor(newHue, cam.getChroma(), cam.getJ());
        return ColorUtils.setAlphaComponent(shifted, Color.alpha(argb));
    }

    public static int applyToneShift(int argb, double toneShift) {
        if (toneShift == 0.0) return argb;
        Cam cam = Cam.fromInt(argb);
        float newJ = (float) Math.max(0.0, Math.min(100.0, cam.getJ() + toneShift));
        int shifted = ColorUtils.CAMToColor(cam.getHue(), cam.getChroma(), newJ);
        return ColorUtils.setAlphaComponent(shifted, Color.alpha(argb));
    }

    public static int boostChromaWith(int argb, double chromaBoost) {
        if (chromaBoost == 0.0) return argb;
        Cam cam = Cam.fromInt(argb);
        float boostedChroma = cam.getChroma() * (1f + (float) chromaBoost / 100f);
        boostedChroma = Math.max(0f, Math.min(boostedChroma, 150f));
        int boosted = ColorUtils.CAMToColor(cam.getHue(), boostedChroma, cam.getJ());
        return ColorUtils.setAlphaComponent(boosted, Color.alpha(argb));
    }

    private double resolveChromaBoost(String tokenName) {
        if (tokenName == null) return chromaBoost;
        if (tokenName.startsWith("accent1")) {
            return chromaAccent1 != 0.0 ? chromaAccent1 : chromaBoost;
        } else if (tokenName.startsWith("accent2")) {
            return chromaAccent2 != 0.0 ? chromaAccent2 : chromaBoost;
        } else if (tokenName.startsWith("accent3")) {
            return chromaAccent3 != 0.0 ? chromaAccent3 : chromaBoost;
        } else if (tokenName.startsWith("neutral1")) {
            return chromaNeutral1 != 0.0 ? chromaNeutral1 : chromaBoost;
        } else if (tokenName.startsWith("neutral2")) {
            return chromaNeutral2 != 0.0 ? chromaNeutral2 : chromaBoost;
        }
        if (tokenName.startsWith("primary")
                || tokenName.startsWith("on_primary")
                || tokenName.startsWith("inverse_primary")) {
            return chromaAccent1 != 0.0 ? chromaAccent1 : chromaBoost;
        }
        if (tokenName.startsWith("secondary")
                || tokenName.startsWith("on_secondary")) {
            return chromaAccent2 != 0.0 ? chromaAccent2 : chromaBoost;
        }
        if (tokenName.startsWith("tertiary")
                || tokenName.startsWith("on_tertiary")) {
            return chromaAccent3 != 0.0 ? chromaAccent3 : chromaBoost;
        }
        if (tokenName.startsWith("background")
                || tokenName.startsWith("on_background")
                || tokenName.equals("surface")
                || tokenName.equals("on_surface")
                || tokenName.startsWith("surface_bright")
                || tokenName.startsWith("surface_container")
                || tokenName.startsWith("surface_dim")
                || tokenName.startsWith("inverse_surface")
                || tokenName.startsWith("on_inverse_surface")
                || tokenName.startsWith("outline")
                || tokenName.startsWith("scrim")) {
            return chromaNeutral1 != 0.0 ? chromaNeutral1 : chromaBoost;
        }
        if (tokenName.startsWith("surface_variant")
                || tokenName.startsWith("on_surface_variant")) {
            return chromaNeutral2 != 0.0 ? chromaNeutral2 : chromaBoost;
        }
        return chromaBoost;
    }
}
