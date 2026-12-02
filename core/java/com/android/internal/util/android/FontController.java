/*
 * Copyright (C) 2025 AxionOS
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
package com.android.internal.util.android;

import android.app.ActivityThread;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.os.SystemProperties;
import android.text.TextUtils;
import android.util.ArrayMap;
import android.util.Log;

import com.android.internal.R;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public class FontController {

    private static final String TAG = "FontController";

    private static final FontController sInstance = new FontController();

    private static volatile boolean sDebug =
            SystemProperties.getBoolean("persist.sys.ax_font_debug", false);

    private static final class FontState {
        final String family;
        final Pattern rootPattern;

        FontState(String family) {
            this.family = family;
            this.rootPattern = Pattern.compile("^" + Pattern.quote(family) + "(-.*)?$");
        }
    }

    private volatile Resources sResources = null;

    private volatile FontState mFontState = new FontState("sans-serif");
    private volatile boolean mFontLoaded = false;

    private static final String DEFAULT_FONT_ROOT = "google-sans-flex";

    private static final String[] DEFAULT_FONT_FALLBACKS = {
            "google-sans-flex",
            "google-sans",
            "sans-serif"
    };

    private static final String[] OVERRIDE_FONTS = {
            "google", "sans-serif", "gsf-", "variable"
    };

    private static final String[] SYS_OVERRIDE_FONTS = {
            "serif", "monospace"
    };

    private static final Set<String> EXCLUDED_APPS = new HashSet<>(Arrays.asList(
            "it.subito",
            "tv.arte.plus7",
            "com.google.android.gm"
    ));

    private static final Set<String> SYS_OVERRIDE_APPS = new HashSet<>(Arrays.asList(
            "com.android.settings",
            "com.android.systemui",
            "com.android.launcher3",
            "dev.launcher.expressive.l3",
            "org.expressiveos.evolver",
            "android"
    ));

    private static final Map<String, Integer> WEIGHT_MAP = new ArrayMap<>();
    static {
        WEIGHT_MAP.put("thin", 100);
        WEIGHT_MAP.put("extralight", 200);
        WEIGHT_MAP.put("light", 300);
        WEIGHT_MAP.put("normal", 400);
        WEIGHT_MAP.put("regular", 400);
        WEIGHT_MAP.put("medium", 500);
        WEIGHT_MAP.put("semibold", 600);
        WEIGHT_MAP.put("bold", 700);
        WEIGHT_MAP.put("extrabold", 800);
        WEIGHT_MAP.put("black", 900);

        WEIGHT_MAP.put("variable-display-large-emphasized", 500);
        WEIGHT_MAP.put("variable-display-medium-emphasized", 500);
        WEIGHT_MAP.put("variable-display-small-emphasized", 500);
        WEIGHT_MAP.put("variable-headline-large-emphasized", 500);
        WEIGHT_MAP.put("variable-headline-medium-emphasized", 500);
        WEIGHT_MAP.put("variable-headline-small-emphasized", 500);
        WEIGHT_MAP.put("variable-title-large-emphasized", 500);
        WEIGHT_MAP.put("variable-title-medium-emphasized", 600);
        WEIGHT_MAP.put("variable-title-small-emphasized", 600);
        WEIGHT_MAP.put("variable-label-large-emphasized", 600);
        WEIGHT_MAP.put("variable-label-medium-emphasized", 600);
        WEIGHT_MAP.put("variable-label-small-emphasized", 600);
        WEIGHT_MAP.put("variable-body-large-emphasized", 500);
        WEIGHT_MAP.put("variable-body-medium-emphasized", 500);
        WEIGHT_MAP.put("variable-body-small-emphasized", 500);

        WEIGHT_MAP.put("variable-display-large", 400);
        WEIGHT_MAP.put("variable-display-medium", 400);
        WEIGHT_MAP.put("variable-display-small", 400);
        WEIGHT_MAP.put("variable-headline-large", 400);
        WEIGHT_MAP.put("variable-headline-medium", 400);
        WEIGHT_MAP.put("variable-headline-small", 400);
        WEIGHT_MAP.put("variable-title-large", 400);
        WEIGHT_MAP.put("variable-title-medium", 500);
        WEIGHT_MAP.put("variable-title-small", 500);
        WEIGHT_MAP.put("variable-label-large", 500);
        WEIGHT_MAP.put("variable-label-medium", 500);
        WEIGHT_MAP.put("variable-label-small", 500);
        WEIGHT_MAP.put("variable-body-large", 400);
        WEIGHT_MAP.put("variable-body-medium", 400);
        WEIGHT_MAP.put("variable-body-small", 400);
    }

    public static FontController get() {
        return sInstance;
    }

    private FontController() {}

    public static void OnConfigurationChanged(Resources res) {
        get().handleOnConfiguration(res);
    }

    public static Typeface getOverrideTypeface(String fontToOverride) {
        return get().getOverrideTypefaceInternal(fontToOverride);
    }

    public static String getCurrentFontFamily() {
        return get().getCurrentFont();
    }

    private void refreshCurrentFont(Resources res) {
        if (res == null) return;
        try {
            String currFont = res.getString(R.string.config_bodyFontFamily);
            if (!TextUtils.isEmpty(currFont) && !TextUtils.equals(mFontState.family, currFont)) {
                mFontState = new FontState(currFont);
                if (sDebug) logger("Font changed to: " + currFont);
            }
            mFontLoaded = true;
        } catch (Exception e) {
            if (sDebug) logger("refreshCurrentFont failed: " + e.getMessage());
        }
    }

    private FontState getCurrentFontState() {
        if (!mFontLoaded && sResources != null) {
            refreshCurrentFont(sResources);
        }
        return mFontState;
    }

    private String getCurrentFont() {
        return getCurrentFontState().family;
    }

    private static boolean containsAny(String target, String[] needles) {
        for (String needle : needles) {
            if (target.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private Typeface getOverrideTypefaceInternal(String fontToOverride) {
        if (fontToOverride == null) return null;

        String pkgName = getCurrentPackageName();

        if (pkgName == null) return null;

        final boolean isSysPkg = SYS_OVERRIDE_APPS.contains(pkgName);

        if (EXCLUDED_APPS.contains(pkgName) && !isSysPkg) {
            if (sDebug) logger("Excluded app, skipping override: " + pkgName);
            return null;
        }

        FontState state = getCurrentFontState();
        String currentFont = state.family;

        if (state.rootPattern.matcher(fontToOverride).matches()) {
            if (sDebug) {
                logger(fontToOverride + " matches current font root '" + currentFont
                        + "', skipping override!");
            }
            return null;
        }

        // Don't remap variable-* families when the default Google Sans Flex
        // font stack is active; let them pass through so optical sizing and
        // ROND axis values in fonts_customization.xml render correctly.
        if (fontToOverride.contains("variable") && isDefaultFont(currentFont)) {
            if (sDebug) {
                logger("Default font active, passing through variable family: " + fontToOverride);
            }
            return null;
        }

        boolean override = containsAny(fontToOverride, OVERRIDE_FONTS)
                || (isSysPkg && containsAny(fontToOverride, SYS_OVERRIDE_FONTS));
        if (!override) {
            if (sDebug) logger("Not on override list, skipping override: " + fontToOverride);
            return null;
        }

        int adjustment = getFontWeightAdjustment();
        Typeface resolvedBase = resolveDefaultTypeface();
        return TypefaceFactory.create(fontToOverride, resolvedBase, adjustment);
    }

    public static Typeface resolveBaseTypeface() {
        return get().resolveDefaultTypeface();
    }

    public static boolean isDefaultFont(String fontFamily) {
        return fontFamily != null && fontFamily.contains(DEFAULT_FONT_ROOT);
    }

    private Typeface resolveDefaultTypeface() {
        // First try to resolve the currently active custom font directly
        String currentFont = getCurrentFont();
        if (currentFont != null && !currentFont.isEmpty()) {
            Typeface tf = Typeface.getSystemTypeface(currentFont);
            if (tf != null) {
                if (sDebug) {
                    logger("resolveDefaultTypeface: resolved current font '" + currentFont + "'");
                }
                return tf;
            }
        }
        // Fall back through known default font aliases
        for (String family : DEFAULT_FONT_FALLBACKS) {
            Typeface tf = Typeface.getSystemDefaultTypeface(family);
            if (tf != null && tf != Typeface.DEFAULT) {
                if (sDebug) logger("resolveDefaultTypeface: resolved via fallback '" + family + "'");
                return tf;
            }
        }
        if (sDebug) logger("resolveDefaultTypeface: all fallbacks failed, using DEFAULT");
        return Typeface.DEFAULT;
    }

    private void handleOnConfiguration(Resources res) {
        sResources = res;
        sDebug = SystemProperties.getBoolean("persist.sys.ax_font_debug", false);
        refreshCurrentFont(res);
        String pkgName = getCurrentPackageName();
        if (pkgName == null || EXCLUDED_APPS.contains(pkgName)) return;
        if (sDebug) logger("handleOnConfiguration: Changing default font to: " + Typeface.getFontName());
        Typeface.changeFont();
    }

    private String getCurrentPackageName() {
        try {
            return ActivityThread.currentPackageName();
        } catch (Exception e) {
            if (sDebug) logger("getCurrentPackageName failed: " + e.getMessage());
            return null;
        }
    }

    private int getFontWeightAdjustment() {
        try {
            Resources res = sResources;
            if (res == null) return 0;
            Configuration cfg = res.getConfiguration();
            return cfg != null ? cfg.fontWeightAdjustment : 0;
        } catch (Exception e) {
            if (sDebug) logger("getFontWeightAdjustment failed: " + e.getMessage());
            return 0;
        }
    }

    private static void logger(String msg) {
        if (sDebug) {
            Log.d(TAG, msg);
        }
    }

    private static class TypefaceFactory {

        private static final String[] SUFFIXES_BOLD = { "-bold", "-extra-bold" };
        private static final String[] SUFFIXES_SEMIBOLD = { "-semi-bold", "-bold" };
        private static final String[] SUFFIXES_MEDIUM = { "-medium", "-semi-bold" };
        private static final String[] SUFFIXES_REGULAR = { "", "-light" };

        public static Typeface create(String fontToOverride, Typeface base, int fontWeightAdjustment) {
            int weight = resolveWeightByName(fontToOverride);

            if (fontWeightAdjustment != 0) {
                weight = Math.min(1000, Math.max(100, weight + fontWeightAdjustment));
            }

            boolean isItalic = fontToOverride.contains("italic");
            boolean isBold = weight >= 700;

            int style = Typeface.NORMAL;
            if (isBold && isItalic) style = Typeface.BOLD_ITALIC;
            else if (isBold) style = Typeface.BOLD;
            else if (isItalic) style = Typeface.ITALIC;

            if (base == null) base = Typeface.DEFAULT;

            // Try to resolve a named weight variant of the current font first
            // (e.g. aclonica-semi-bold, nunito-medium) before falling back to
            // dynamic weight building on the base typeface. This gives correct
            // results for fonts that have proper weight files defined.
            String currentFont = FontController.get().getCurrentFont();
            Typeface named = resolveNamedVariant(currentFont, weight, isItalic);
            if (named != null) {
                if (sDebug) {
                    logger("TypefaceFactory.create: resolved named variant for '"
                            + currentFont + "' weight=" + weight + " italic=" + isItalic);
                }
                return named;
            }

            Typeface result = Typeface.create(base, style);
            result = Typeface.create(result, weight, isItalic);

            if (sDebug) {
                logger("TypefaceFactory.create: fontToOverride=" + fontToOverride
                        + ", style=" + style
                        + ", weight=" + weight
                        + ", adj=" + fontWeightAdjustment
                        + ", isItalic=" + isItalic
                        + ", success=" + (result != null));
            }

            return result;
        }

        private static Typeface resolveNamedVariant(String fontName, int weight, boolean isItalic) {
            if (fontName == null) return null;

            // Map weight to suffix candidates in priority order
            String[] suffixes;
            if (weight >= 700) {
                suffixes = SUFFIXES_BOLD;
            } else if (weight >= 600) {
                suffixes = SUFFIXES_SEMIBOLD;
            } else if (weight >= 500) {
                suffixes = SUFFIXES_MEDIUM;
            } else {
                suffixes = SUFFIXES_REGULAR;
            }

            if (isItalic) {
                for (String suffix : suffixes) {
                    String italicCandidate = fontName + suffix + "-italic";
                    Typeface tf = Typeface.getSystemTypeface(italicCandidate);
                    if (tf != null) {
                        if (sDebug) logger("resolveNamedVariant: matched '" + italicCandidate + "'");
                        return tf;
                    }
                }
            }

            for (String suffix : suffixes) {
                String candidate = fontName + suffix;
                Typeface tf = Typeface.getSystemTypeface(candidate);
                if (tf != null) {
                    if (sDebug) logger("resolveNamedVariant: matched '" + candidate + "'");
                    return isItalic ? Typeface.create(tf, weight, true) : tf;
                }
            }
            return null;
        }

        private static int resolveWeightByName(String familyName) {
            Integer exactMatch = WEIGHT_MAP.get(familyName);
            if (exactMatch != null) {
                return exactMatch;
            }
            for (Map.Entry<String, Integer> entry : WEIGHT_MAP.entrySet()) {
                if (familyName.contains(entry.getKey())) {
                    return entry.getValue();
                }
            }
            return 400;
        }
    }
}
