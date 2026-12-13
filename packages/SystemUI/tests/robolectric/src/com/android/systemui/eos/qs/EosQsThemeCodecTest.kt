/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.shared.model.EosQsThemeCodec
import com.android.systemui.qs.panels.shared.model.EosQsThemeSpec
import com.android.systemui.qs.panels.shared.model.QsFillStyle
import com.android.systemui.qs.panels.shared.model.QsLabelMode
import com.android.systemui.qs.panels.shared.model.SavedQsTheme
import com.android.systemui.qs.panels.shared.model.TileSpan
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class EosQsThemeCodecTest : SysuiTestCase() {

    @Rule(order = 1)
    @JvmField
    val perTestTimeout: TestRule = EosSameThreadWatchdogRule()

    @Test
    fun encodeDecode_roundTripsAllSixPresetsAndOverrides() {
        for (preset in EosQsPreset.entries) {
            val baseSpec = EosQsThemeSpec.defaultForPreset(preset)
            val custom = baseSpec.copy(
                columns = 5,
                tileHeightDp = 82,
                activeCornerPercent = 18,
                inactiveCornerPercent = 42,
                fillStyle = QsFillStyle.entries[(preset.id + 1) % QsFillStyle.entries.size],
                iconShapeKey = "four_sided_cookie",
                labelMode = QsLabelMode.HIDDEN,
                showVolumeSlider = preset.id % 2 == 0,
                brightnessSliderAtTop = preset.id % 2 == 1,
                tileSpans = mapOf(
                    "wifi" to TileSpan(width = 2, height = 2),
                    "bt" to TileSpan(width = 2, height = 1),
                    "flashlight" to TileSpan(width = 1, height = 1),
                ),
            )
            val json = EosQsThemeCodec.encode(custom)
            val decoded = EosQsThemeCodec.decode(json, fallbackPresetId = 0)
            assertThat(decoded).isEqualTo(custom)
        }
    }

    @Test
    fun decode_corruptOrTruncatedOrOutOfRangeJsonFallsBackSafely() {
        val fallbackBento = EosQsThemeSpec.defaultForPreset(EosQsPreset.BENTO)
        assertThat(EosQsThemeCodec.decode(null, EosQsPreset.BENTO.id)).isEqualTo(fallbackBento)
        assertThat(EosQsThemeCodec.decode("", EosQsPreset.BENTO.id)).isEqualTo(fallbackBento)
        assertThat(EosQsThemeCodec.decode("{truncated", EosQsPreset.BENTO.id))
            .isEqualTo(fallbackBento)
        assertThat(EosQsThemeCodec.decode("[1, 2, 3]", EosQsPreset.BENTO.id))
            .isEqualTo(fallbackBento)

        val outOfRangeJson = """
            {
                "preset": 999,
                "columns": 99,
                "tileHeightDp": -10,
                "activeCornerPercent": 120,
                "inactiveCornerPercent": -5,
                "fillStyle": "bad_fill",
                "iconShapeKey": "malicious_unknown_shape",
                "labelMode": "weird_label",
                "tileSpans": {
                    "": {"w": 2, "h": 2},
                    "wifi": {"w": 10, "h": 9}
                }
            }
        """.trimIndent()

        val decoded = EosQsThemeCodec.decode(outOfRangeJson, fallbackPresetId = 3)
        assertThat(decoded.preset).isEqualTo(EosQsPreset.BENTO)
        assertThat(decoded.columns).isEqualTo(EosQsThemeSpec.MAX_COLUMNS)
        assertThat(decoded.tileHeightDp).isEqualTo(EosQsThemeSpec.MIN_TILE_HEIGHT_DP)
        assertThat(decoded.activeCornerPercent).isEqualTo(50)
        assertThat(decoded.inactiveCornerPercent).isEqualTo(0)
        assertThat(decoded.fillStyle).isEqualTo(fallbackBento.fillStyle)
        assertThat(decoded.iconShapeKey).isEqualTo(fallbackBento.iconShapeKey)
        assertThat(decoded.labelMode).isEqualTo(fallbackBento.labelMode)
        assertThat(decoded.tileSpans).doesNotContainKey("")
        assertThat(decoded.tileSpans["wifi"]).isEqualTo(
            TileSpan(EosQsThemeSpec.MAX_COLUMNS, EosQsThemeSpec.MAX_TILE_HEIGHT_SPAN),
        )
    }

    @Test
    fun shareCode_exportsAndImportsBase64AndRejectsGarbage() {
        val original = EosQsThemeSpec.defaultForPreset(EosQsPreset.BLUEPRINT).copy(
            columns = 3,
            tileHeightDp = 64,
            activeCornerPercent = 12,
            showVolumeSlider = true,
            brightnessSliderAtTop = false,
            tileSpans = mapOf("wifi" to TileSpan(2, 2)),
        )
        val code = EosQsThemeCodec.exportShareCode(original)
        assertThat(code).startsWith("eosqs1:")

        val importedFromCode = EosQsThemeCodec.importShareCode(code)
        assertThat(importedFromCode).isEqualTo(original)

        val rawJson = EosQsThemeCodec.encode(original)
        val importedFromJson = EosQsThemeCodec.importShareCode(rawJson)
        assertThat(importedFromJson).isEqualTo(original)

        assertThat(EosQsThemeCodec.importShareCode("")).isNull()
        assertThat(EosQsThemeCodec.importShareCode("eosqs1:")).isNull()
        assertThat(EosQsThemeCodec.importShareCode("eosqs1:!!!not-valid-base64!!!")).isNull()
        assertThat(EosQsThemeCodec.importShareCode("eosqs1:e30=")).isNull()
        assertThat(EosQsThemeCodec.importShareCode("{}")).isNull()
        assertThat(EosQsThemeCodec.importShareCode("random garbage string")).isNull()
    }

    @Test
    fun tileSpan_clampsToGridColumnBounds() {
        val narrow = EosQsThemeSpec.defaultForPreset(EosQsPreset.EXPRESSIVE).copy(
            columns = 2,
            tileSpans = mapOf(
                "wifi" to TileSpan(width = 4, height = 5),
                "bt" to TileSpan(width = 0, height = 0),
            ),
        )
        assertThat(narrow.spanFor("wifi")).isEqualTo(TileSpan(width = 2, height = 2))
        assertThat(narrow.spanFor("bt")).isEqualTo(TileSpan(width = 1, height = 1))

        val hugeSpans = (1..80).associate { "tile_" + it to TileSpan(3, 2) }
        val bounded = EosQsThemeSpec(columns = 3, tileSpans = hugeSpans).normalized()
        assertThat(bounded.tileSpans.size).isEqualTo(EosQsThemeCodec.MAX_TILE_SPAN_ENTRIES)
    }

    @Test
    fun decodeAndImport_rejectsOversizedPayloadBeforeParsing() {
        val huge = "eosqs1:" + "A".repeat(EosQsThemeCodec.MAX_PAYLOAD_CHARS + 500)
        assertThat(EosQsThemeCodec.importShareCode(huge)).isNull()

        val hugeJson = "{\"preset\": 2, \"pad\": \"" +
            "x".repeat(EosQsThemeCodec.MAX_PAYLOAD_CHARS + 100) + "\"}"
        val decoded = EosQsThemeCodec.decode(hugeJson, fallbackPresetId = 4)
        assertThat(decoded).isEqualTo(EosQsThemeSpec.defaultForPreset(EosQsPreset.BLUEPRINT))
    }

    @Test
    fun savedThemes_boundsCountTo24TrimsNamesAndSkipsCorruptEntries() {
        val validCode = EosQsThemeCodec.exportShareCode(
            EosQsThemeSpec.defaultForPreset(EosQsPreset.LIQUID_GLASS),
        )
        val many = (1..30).map { idx ->
            SavedQsTheme(
                name = "  Theme_" + idx + "_" + "Z".repeat(50) + "  ",
                shareCode = validCode,
                presetId = EosQsPreset.LIQUID_GLASS.id,
            )
        }
        val encoded = EosQsThemeCodec.encodeSavedThemes(many)
        val decoded = EosQsThemeCodec.decodeSavedThemes(encoded)
        assertThat(decoded).hasSize(EosQsThemeCodec.MAX_SAVED_THEMES)
        for (item in decoded) {
            assertThat(item.name.length).isAtMost(EosQsThemeCodec.MAX_SAVED_THEME_NAME_CHARS)
        }

        val corrupt = "[{\"name\":\"\",\"shareCode\":\"$validCode\"}," +
            "{\"name\":\"Bad\",\"shareCode\":\"garbage\"}]"
        assertThat(EosQsThemeCodec.decodeSavedThemes(corrupt)).isEmpty()
    }
}
