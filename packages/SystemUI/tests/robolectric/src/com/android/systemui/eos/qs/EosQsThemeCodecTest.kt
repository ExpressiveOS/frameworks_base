/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.qs

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.eos.EosSameThreadWatchdogRule
import com.android.systemui.qs.panels.shared.model.EosQsIconShapeCatalog
import com.android.systemui.qs.panels.shared.model.EosQsPreset
import com.android.systemui.qs.panels.ui.compose.infinitegrid.QSTileIconShapes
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
                columnsOverride = 5,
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
            ).normalized()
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
        assertThat(decoded.columnsOverride).isEqualTo(EosQsThemeSpec.MAX_COLUMNS)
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
            columnsOverride = 3,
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
            columnsOverride = 2,
            tileSpans = mapOf(
                "wifi" to TileSpan(width = 4, height = 5),
                "bt" to TileSpan(width = 0, height = 0),
            ),
        )
        assertThat(narrow.spanFor("wifi")).isEqualTo(TileSpan(width = 2, height = 2))
        assertThat(narrow.spanFor("bt")).isEqualTo(TileSpan(width = 1, height = 1))

        val hugeSpans = (1..80).associate { "tile_" + it to TileSpan(3, 2) }
        val bounded = EosQsThemeSpec(columnsOverride = 3, tileSpans = hugeSpans).normalized()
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

    @Test
    fun columnsOverride_nullRoundTripsAsAuto_andIsExcludedFromStockCheck() {
        val autoDefault = EosQsThemeSpec.defaultForPreset(EosQsPreset.EXPRESSIVE)
        assertThat(autoDefault.columnsOverride).isNull()
        assertThat(autoDefault.isStockTileAppearance()).isTrue()

        val encodedAuto = EosQsThemeCodec.encode(autoDefault)
        val decodedAuto = EosQsThemeCodec.decode(encodedAuto, 0)
        assertThat(decodedAuto.columnsOverride).isNull()
        assertThat(decodedAuto.isStockTileAppearance()).isTrue()

        // Explicit legacy column override alone must preserve stock tile appearance!
        val onlyCols = autoDefault.copy(columnsOverride = 5)
        assertThat(onlyCols.isStockTileAppearance()).isTrue()
    }

    @Test
    fun crossAppInterop_evolverContractSchemaRoundTripsIdenticallyIncludingVolumeOff() {
        // Simulates exact JSON keys emitted by Evolver EosQsStudioSync
        val evolverJson = """
            {
                "v": 1,
                "preset": 3,
                "columnsOverride": null,
                "tileHeightDp": 76,
                "activeCornerPercent": 29,
                "inactiveCornerPercent": 29,
                "fillStyle": "tonal_container",
                "iconShapeKey": "four_sided_cookie",
                "labelMode": "inside",
                "showVolumeSlider": false,
                "brightnessSliderAtTop": false,
                "tileSpans": {
                    "wifi": {"w": 2, "h": 2}
                }
            }
        """.trimIndent()

        val decoded = EosQsThemeCodec.decode(evolverJson, fallbackPresetId = 0)
        assertThat(decoded.preset).isEqualTo(EosQsPreset.BENTO)
        assertThat(decoded.columnsOverride).isNull()
        assertThat(decoded.tileHeightDp).isEqualTo(76)
        assertThat(decoded.activeCornerPercent).isEqualTo(29)
        assertThat(decoded.inactiveCornerPercent).isEqualTo(29)
        assertThat(decoded.fillStyle).isEqualTo(QsFillStyle.TONAL_CONTAINER)
        assertThat(decoded.iconShapeKey).isEqualTo("four_sided_cookie")
        assertThat(decoded.labelMode).isEqualTo(QsLabelMode.INSIDE)
        assertThat(decoded.showVolumeSlider).isFalse()
        assertThat(decoded.brightnessSliderAtTop).isFalse()
        assertThat(decoded.spanFor("wifi", effectiveColumns = 4)).isEqualTo(TileSpan(2, 2))

        val shareCode = EosQsThemeCodec.exportShareCode(decoded)
        assertThat(EosQsThemeCodec.importShareCode(shareCode)).isEqualTo(decoded)
    }

    @Test
    fun sanitizeThemeName_stripsControlAndBidiChars() {
        val dirty = "  \u202EMy\u0007 Look\n\t\u2066RTL\u2069  "
        val clean = EosQsThemeCodec.sanitizeThemeName(dirty)
        assertThat(clean).isEqualTo("My Look RTL")
    }

    @Test
    fun shareCodeWithName_roundTripsOptionalName() {
        val spec = EosQsThemeSpec.defaultForPreset(EosQsPreset.BLUEPRINT)
            .copy(showVolumeSlider = false)
        val namedCode = EosQsThemeCodec.exportShareCode(spec, name = "Ocean Outline")
        val imported = EosQsThemeCodec.importShareCodeWithName(namedCode)
        assertThat(imported).isNotNull()
        assertThat(imported!!.first).isEqualTo(spec)
        assertThat(imported.second).isEqualTo("Ocean Outline")
    }


    @Test
    fun iconShapeCatalog_matchesSystemUiShapeCatalogExactly() {
        assertThat(EosQsIconShapeCatalog.ALL_KEYS)
            .containsExactlyElementsIn(QSTileIconShapes.PATH_BY_KEY.keys)
            .inOrder()
    }

    @Test
    fun bareVersionObject_isRejectedAsShareCodeAndFallsBackOnDecode() {
        assertThat(EosQsThemeCodec.importShareCode("{\"v\":1}")).isNull()
        val bareB64 = android.util.Base64.encodeToString(
            "{\"v\":1}".toByteArray(),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP,
        )
        assertThat(EosQsThemeCodec.importShareCode("eosqs1:$bareB64")).isNull()
        val decoded = EosQsThemeCodec.decode("{\"v\":1}", fallbackPresetId = 3)
        assertThat(decoded.preset).isEqualTo(EosQsPreset.BENTO)
    }

    @Test
    fun encode_capsTileSpansUnderSettingsLimit_andCompactSavedLooksRoundTrip() {
        val hugeSpans = (1..64).associate { i ->
            ("custom.tile.pkg.very.long.spec.name.$i." + "x".repeat(40)) to TileSpan(2, 2)
        }
        val spec = EosQsThemeSpec.defaultForPreset(EosQsPreset.BENTO).copy(tileSpans = hugeSpans)
        val encoded = EosQsThemeCodec.encode(spec)
        assertThat(encoded.length).isAtMost(EosQsThemeCodec.MAX_SETTINGS_SPEC_CHARS)
        assertThat(EosQsThemeCodec.decode(encoded).preset).isEqualTo(EosQsPreset.BENTO)

        val entries = (1..24).map { idx ->
            SavedQsTheme(
                name = "Look $idx",
                shareCode = EosQsThemeCodec.exportShareCode(spec),
                presetId = spec.preset.id,
            )
        }
        val compactJson = EosQsThemeCodec.encodeSavedThemesCompact(entries)
        val decodedEntries = EosQsThemeCodec.decodeSavedThemes(compactJson)
        assertThat(decodedEntries).hasSize(24)
        assertThat(decodedEntries.first().name).isEqualTo("Look 1")
    }

    @Test
    fun spanFor_withSingleColumnGrid_clampsWidthToOne() {
        val spec = EosQsThemeSpec(tileSpans = mapOf("wifi" to TileSpan(2, 2)))
        val clamped1Col = spec.spanFor("wifi", effectiveColumns = 1)
        assertThat(clamped1Col).isEqualTo(TileSpan(1, 2))
    }
}
