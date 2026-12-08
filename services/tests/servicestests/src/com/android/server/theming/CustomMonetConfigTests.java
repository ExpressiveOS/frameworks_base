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

import static com.google.common.truth.Truth.assertThat;

import android.content.theming.ThemeStyle;
import android.graphics.Color;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

@SmallTest
@RunWith(AndroidJUnit4.class)
public class CustomMonetConfigTests {

    @Test
    public void fromJson_emptyOrNull_returnsDefault() {
        assertThat(CustomMonetConfig.fromJson(null)).isEqualTo(CustomMonetConfig.DEFAULT);
        assertThat(CustomMonetConfig.fromJson("")).isEqualTo(CustomMonetConfig.DEFAULT);
        assertThat(CustomMonetConfig.fromJson("{}")).isEqualTo(CustomMonetConfig.DEFAULT);
        assertThat(CustomMonetConfig.DEFAULT.isDefault()).isTrue();
    }

    @Test
    public void fromJson_parsesAllCustomMonetFields() {
        String json = "{"
                + "\"_contrast_level\": 0.45,"
                + "\"_fidelity_enabled\": true,"
                + "\"_chroma_boost\": 25.0,"
                + "\"_chroma_accent1\": 40.0,"
                + "\"_chroma_neutral1\": -15.0,"
                + "\"_secondary_seed_color\": \"FF4081\","
                + "\"_hue_shift\": 90.0,"
                + "\"_tone_shift_light\": -5.0,"
                + "\"_tone_shift_dark\": 8.0"
                + "}";
        CustomMonetConfig cfg = CustomMonetConfig.fromJson(json);
        assertThat(cfg.isDefault()).isFalse();
        assertThat(cfg.hasContrastOverride()).isTrue();
        assertThat(cfg.resolveContrast(0f)).isWithin(0.001f).of(0.45f);
        assertThat(cfg.resolveStyle(ThemeStyle.TONAL_SPOT)).isEqualTo(ThemeStyle.CONTENT);
        assertThat(cfg.secondarySeedColor()).isEqualTo(Color.parseColor("#FF4081"));
        assertThat(cfg.isSecondaryToken("accent2_500")).isTrue();
        assertThat(cfg.isSecondaryToken("tertiary_container")).isTrue();
        assertThat(cfg.isSecondaryToken("primary_container")).isFalse();

        List<Integer> shifted = cfg.resolvePrimarySeeds(List.of(0xFF3366CC));
        assertThat(shifted.get(0)).isNotEqualTo(0xFF3366CC);

        int transformedLight = cfg.transformColor(0xFF3366CC, "accent1_500", false);
        int transformedDark = cfg.transformColor(0xFF3366CC, "accent1_500", true);
        assertThat(transformedLight).isNotEqualTo(0xFF3366CC);
        assertThat(transformedDark).isNotEqualTo(transformedLight);
    }
}
