/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

import android.util.Base64
import com.android.systemui.qs.panels.ui.compose.infinitegrid.QSTileIconShapes
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/** Curated Quick Settings visual presets exposed in Expressive QS Studio and Edit Mode. */
enum class EosQsPreset(val id: Int) {
    EXPRESSIVE(0),
    CLASSIC(1),
    LIQUID_GLASS(2),
    BENTO(3),
    BLUEPRINT(4),
    SOFT_TONAL(5);

    companion object {
        fun fromId(id: Int): EosQsPreset = entries.firstOrNull { it.id == id } ?: EXPRESSIVE
    }
}

/** Label placement mode for Quick Settings tiles. */
enum class QsLabelMode(val key: String) {
    INSIDE("inside"),
    BELOW("below"),
    HIDDEN("hidden");

    companion object {
        fun fromKey(key: String?): QsLabelMode? {
            if (key == null) return null
            val trimmed = key.trim()
            return entries.firstOrNull { it.key.equals(trimmed, ignoreCase = true) }
        }
    }
}

/** Surface fill style for Quick Settings tiles. */
enum class QsFillStyle(val key: String) {
    SOLID_ACCENT("solid_accent"),
    TONAL_CONTAINER("tonal_container"),
    OUTLINE("outline"),
    GLASS("glass");

    companion object {
        fun fromKey(key: String?): QsFillStyle? {
            if (key == null) return null
            val trimmed = key.trim()
            return entries.firstOrNull { it.key.equals(trimmed, ignoreCase = true) }
        }
    }
}

/** Per-tile grid span (`1x1`, `2x1`, `2x2`, etc.) clamped to active column count. */
data class TileSpan(
    val width: Int,
    val height: Int,
) {
    fun clamped(columns: Int): TileSpan {
        val safeCols = columns.coerceIn(
            EosQsThemeSpec.MIN_COLUMNS,
            EosQsThemeSpec.MAX_COLUMNS,
        )
        return TileSpan(
            width = width.coerceIn(1, safeCols),
            height = height.coerceIn(1, EosQsThemeSpec.MAX_TILE_HEIGHT_SPAN),
        )
    }
}

/** User-saved named look entry stored in `Settings.System.EOS_QS_SAVED_THEMES`. */
data class SavedQsTheme(
    val name: String,
    val shareCode: String,
    val presetId: Int,
)

/** Immutable specification of Expressive QS Studio tile geometry, style, and slider options. */
data class EosQsThemeSpec(
    val preset: EosQsPreset = EosQsPreset.EXPRESSIVE,
    val columns: Int = DEFAULT_COLUMNS,
    val tileHeightDp: Int = DEFAULT_TILE_HEIGHT_DP,
    val activeCornerPercent: Int = DEFAULT_ACTIVE_CORNER_PERCENT,
    val inactiveCornerPercent: Int = DEFAULT_INACTIVE_CORNER_PERCENT,
    val fillStyle: QsFillStyle = QsFillStyle.SOLID_ACCENT,
    val iconShapeKey: String = QSTileIconShapes.DEFAULT_KEY,
    val labelMode: QsLabelMode = QsLabelMode.INSIDE,
    val showVolumeSlider: Boolean = true,
    val brightnessSliderAtTop: Boolean = true,
    val tileSpans: Map<String, TileSpan> = emptyMap(),
) {
    fun normalized(): EosQsThemeSpec {
        val clampedCols = columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS)
        val clampedHeight = tileHeightDp.coerceIn(MIN_TILE_HEIGHT_DP, MAX_TILE_HEIGHT_DP)
        val clampedActiveCorner = activeCornerPercent.coerceIn(0, MAX_CORNER_PERCENT)
        val clampedInactiveCorner = inactiveCornerPercent.coerceIn(0, MAX_CORNER_PERCENT)
        val safeShape = if (QSTileIconShapes.isKnownKey(iconShapeKey)) {
            iconShapeKey
        } else {
            QSTileIconShapes.DEFAULT_KEY
        }
        val boundedSpans = LinkedHashMap<String, TileSpan>()
        for ((rawKey, span) in tileSpans) {
            if (boundedSpans.size >= EosQsThemeCodec.MAX_TILE_SPAN_ENTRIES) break
            val key = rawKey.trim()
            if (key.isEmpty() || key.length > EosQsThemeCodec.MAX_TILE_SPEC_KEY_CHARS) continue
            boundedSpans[key] = span.clamped(clampedCols)
        }
        return copy(
            columns = clampedCols,
            tileHeightDp = clampedHeight,
            activeCornerPercent = clampedActiveCorner,
            inactiveCornerPercent = clampedInactiveCorner,
            iconShapeKey = safeShape,
            tileSpans = boundedSpans,
        )
    }

    fun spanFor(tileSpec: String): TileSpan? = tileSpans[tileSpec]?.clamped(columns)

    /**
     * Returns true when tile geometry, corners, fill, icon shape, label placement, and spans
     * match unmodified ExpressiveOS 2.0 defaults (ignoring slider row preferences).
     */
    fun isStockTileAppearance(): Boolean =
        preset == EosQsPreset.EXPRESSIVE &&
            columns == DEFAULT_COLUMNS &&
            tileHeightDp == DEFAULT_TILE_HEIGHT_DP &&
            activeCornerPercent == DEFAULT_ACTIVE_CORNER_PERCENT &&
            inactiveCornerPercent == DEFAULT_INACTIVE_CORNER_PERCENT &&
            fillStyle == QsFillStyle.SOLID_ACCENT &&
            iconShapeKey == QSTileIconShapes.DEFAULT_KEY &&
            labelMode == QsLabelMode.INSIDE &&
            tileSpans.isEmpty()

    companion object {
        const val MIN_COLUMNS = 2
        const val MAX_COLUMNS = 5
        const val DEFAULT_COLUMNS = 4
        const val MIN_TILE_HEIGHT_DP = 56
        const val MAX_TILE_HEIGHT_DP = 88
        const val DEFAULT_TILE_HEIGHT_DP = 72
        const val MAX_CORNER_PERCENT = 50
        const val DEFAULT_ACTIVE_CORNER_PERCENT = 33
        const val DEFAULT_INACTIVE_CORNER_PERCENT = 50
        const val MAX_TILE_HEIGHT_SPAN = 2

        fun defaultForPreset(preset: EosQsPreset): EosQsThemeSpec =
            when (preset) {
                EosQsPreset.EXPRESSIVE -> EosQsThemeSpec(
                    preset = EosQsPreset.EXPRESSIVE,
                    columns = DEFAULT_COLUMNS,
                    tileHeightDp = DEFAULT_TILE_HEIGHT_DP,
                    activeCornerPercent = DEFAULT_ACTIVE_CORNER_PERCENT,
                    inactiveCornerPercent = DEFAULT_INACTIVE_CORNER_PERCENT,
                    fillStyle = QsFillStyle.SOLID_ACCENT,
                    iconShapeKey = QSTileIconShapes.DEFAULT_KEY,
                    labelMode = QsLabelMode.INSIDE,
                )
                EosQsPreset.CLASSIC -> EosQsThemeSpec(
                    preset = EosQsPreset.CLASSIC,
                    columns = DEFAULT_COLUMNS,
                    tileHeightDp = DEFAULT_TILE_HEIGHT_DP,
                    activeCornerPercent = 50,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.SOLID_ACCENT,
                    iconShapeKey = QSTileIconShapes.DEFAULT_KEY,
                    labelMode = QsLabelMode.BELOW,
                )
                EosQsPreset.LIQUID_GLASS -> EosQsThemeSpec(
                    preset = EosQsPreset.LIQUID_GLASS,
                    columns = DEFAULT_COLUMNS,
                    tileHeightDp = DEFAULT_TILE_HEIGHT_DP,
                    activeCornerPercent = 36,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.GLASS,
                    iconShapeKey = "squircle",
                    labelMode = QsLabelMode.INSIDE,
                )
                EosQsPreset.BENTO -> EosQsThemeSpec(
                    preset = EosQsPreset.BENTO,
                    columns = DEFAULT_COLUMNS,
                    tileHeightDp = 76,
                    activeCornerPercent = 29,
                    inactiveCornerPercent = 29,
                    fillStyle = QsFillStyle.TONAL_CONTAINER,
                    iconShapeKey = "four_sided_cookie",
                    labelMode = QsLabelMode.INSIDE,
                )
                EosQsPreset.BLUEPRINT -> EosQsThemeSpec(
                    preset = EosQsPreset.BLUEPRINT,
                    columns = DEFAULT_COLUMNS,
                    tileHeightDp = DEFAULT_TILE_HEIGHT_DP,
                    activeCornerPercent = 22,
                    inactiveCornerPercent = 22,
                    fillStyle = QsFillStyle.OUTLINE,
                    iconShapeKey = "square",
                    labelMode = QsLabelMode.INSIDE,
                )
                EosQsPreset.SOFT_TONAL -> EosQsThemeSpec(
                    preset = EosQsPreset.SOFT_TONAL,
                    columns = DEFAULT_COLUMNS,
                    tileHeightDp = 74,
                    activeCornerPercent = 38,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.TONAL_CONTAINER,
                    iconShapeKey = "seven_sided_cookie",
                    labelMode = QsLabelMode.INSIDE,
                )
            }
    }
}

/**
 * Defensive JSON + Base64 URL-safe codec for [EosQsThemeSpec] and [SavedQsTheme] lists.
 * Enforces payload size bounds before parsing and never throws on malformed input.
 */
object EosQsThemeCodec {
    const val MAX_PAYLOAD_CHARS = 16_384
    const val MAX_SAVED_THEMES_CHARS = 65_536
    const val MAX_TILE_SPAN_ENTRIES = 64
    const val MAX_TILE_SPEC_KEY_CHARS = 80
    const val MAX_SAVED_THEMES = 24
    const val MAX_SAVED_THEME_NAME_CHARS = 40
    const val SHARE_CODE_PREFIX = "eosqs1:"

    private const val KEY_VERSION = "v"
    private const val KEY_PRESET = "preset"
    private const val KEY_COLUMNS = "columns"
    private const val KEY_TILE_HEIGHT_DP = "tileHeightDp"
    private const val KEY_ACTIVE_CORNER = "activeCornerPercent"
    private const val KEY_INACTIVE_CORNER = "inactiveCornerPercent"
    private const val KEY_FILL_STYLE = "fillStyle"
    private const val KEY_ICON_SHAPE = "iconShapeKey"
    private const val KEY_LABEL_MODE = "labelMode"
    private const val KEY_SHOW_VOLUME = "showVolumeSlider"
    private const val KEY_BRIGHTNESS_TOP = "brightnessSliderAtTop"
    private const val KEY_TILE_SPANS = "tileSpans"
    private const val KEY_SPAN_W = "w"
    private const val KEY_SPAN_H = "h"
    private const val KEY_SAVED_NAME = "name"
    private const val KEY_SAVED_CODE = "shareCode"
    private const val KEY_SAVED_PRESET = "presetId"

    private val RECOGNIZED_KEYS = setOf(
        KEY_PRESET,
        KEY_COLUMNS,
        KEY_TILE_HEIGHT_DP,
        KEY_ACTIVE_CORNER,
        KEY_INACTIVE_CORNER,
        KEY_FILL_STYLE,
        KEY_ICON_SHAPE,
        KEY_LABEL_MODE,
        KEY_SHOW_VOLUME,
        KEY_BRIGHTNESS_TOP,
        KEY_TILE_SPANS,
    )

    fun encode(spec: EosQsThemeSpec): String {
        val norm = spec.normalized()
        val obj = JSONObject()
        obj.put(KEY_VERSION, 1)
        obj.put(KEY_PRESET, norm.preset.id)
        obj.put(KEY_COLUMNS, norm.columns)
        obj.put(KEY_TILE_HEIGHT_DP, norm.tileHeightDp)
        obj.put(KEY_ACTIVE_CORNER, norm.activeCornerPercent)
        obj.put(KEY_INACTIVE_CORNER, norm.inactiveCornerPercent)
        obj.put(KEY_FILL_STYLE, norm.fillStyle.key)
        obj.put(KEY_ICON_SHAPE, norm.iconShapeKey)
        obj.put(KEY_LABEL_MODE, norm.labelMode.key)
        obj.put(KEY_SHOW_VOLUME, norm.showVolumeSlider)
        obj.put(KEY_BRIGHTNESS_TOP, norm.brightnessSliderAtTop)
        if (norm.tileSpans.isNotEmpty()) {
            val spansObj = JSONObject()
            for ((tileSpec, span) in norm.tileSpans) {
                spansObj.put(
                    tileSpec,
                    JSONObject().apply {
                        put(KEY_SPAN_W, span.width)
                        put(KEY_SPAN_H, span.height)
                    },
                )
            }
            obj.put(KEY_TILE_SPANS, spansObj)
        }
        return obj.toString()
    }

    fun decode(raw: String?, fallbackPresetId: Int = 0): EosQsThemeSpec {
        val fallbackPreset = EosQsPreset.fromId(fallbackPresetId)
        val fallback = EosQsThemeSpec.defaultForPreset(fallbackPreset)
        if (raw.isNullOrBlank() || raw.length > MAX_PAYLOAD_CHARS) {
            return fallback
        }
        val obj = parseJsonObjectSafe(raw) ?: return fallback
        return decodeFromObject(obj, fallback)
    }

    fun exportShareCode(spec: EosQsThemeSpec): String {
        val jsonBytes = encode(spec).toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.encodeToString(
            jsonBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return SHARE_CODE_PREFIX + encoded
    }

    fun importShareCode(code: String): EosQsThemeSpec? {
        val trimmed = code.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_PAYLOAD_CHARS) return null

        val jsonText = if (trimmed.startsWith(SHARE_CODE_PREFIX, ignoreCase = true)) {
            val b64 = trimmed.substring(SHARE_CODE_PREFIX.length).trim()
            if (b64.isEmpty() || b64.length > MAX_PAYLOAD_CHARS) return null
            val bytes = try {
                Base64.decode(b64, Base64.URL_SAFE or Base64.NO_WRAP)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (bytes.isEmpty() || bytes.size > MAX_PAYLOAD_CHARS * 2) return null
            val decodedStr = String(bytes, StandardCharsets.UTF_8)
            if (decodedStr.length > MAX_PAYLOAD_CHARS) return null
            decodedStr
        } else if (trimmed.startsWith("{")) {
            trimmed
        } else {
            return null
        }

        val obj = parseJsonObjectSafe(jsonText) ?: return null
        var hasKnownKey = false
        for (k in RECOGNIZED_KEYS) {
            if (obj.has(k)) {
                hasKnownKey = true
                break
            }
        }
        if (!hasKnownKey) return null

        return decodeFromObject(obj, EosQsThemeSpec.defaultForPreset(EosQsPreset.EXPRESSIVE))
    }

    fun encodeSavedThemes(themes: List<SavedQsTheme>): String {
        val arr = JSONArray()
        var count = 0
        for (item in themes) {
            if (count >= MAX_SAVED_THEMES) break
            val cleanName = sanitizeThemeName(item.name) ?: continue
            val validated = importShareCode(item.shareCode) ?: continue
            val cleanCode = exportShareCode(validated)
            arr.put(
                JSONObject().apply {
                    put(KEY_SAVED_NAME, cleanName)
                    put(KEY_SAVED_CODE, cleanCode)
                    put(KEY_SAVED_PRESET, validated.preset.id)
                },
            )
            count++
        }
        return arr.toString()
    }

    fun decodeSavedThemes(raw: String?): List<SavedQsTheme> {
        if (raw.isNullOrBlank() || raw.length > MAX_SAVED_THEMES_CHARS) return emptyList()
        val arr = try {
            JSONArray(raw.trim())
        } catch (_: Throwable) {
            return emptyList()
        }
        val out = ArrayList<SavedQsTheme>(minOf(arr.length(), MAX_SAVED_THEMES))
        val limit = minOf(arr.length(), MAX_SAVED_THEMES)
        for (i in 0 until limit) {
            val obj = arr.optJSONObject(i) ?: continue
            val cleanName = sanitizeThemeName(obj.optString(KEY_SAVED_NAME, "")) ?: continue
            val rawCode = obj.optString(KEY_SAVED_CODE, "")
            val parsed = importShareCode(rawCode) ?: continue
            out.add(
                SavedQsTheme(
                    name = cleanName,
                    shareCode = exportShareCode(parsed),
                    presetId = parsed.preset.id,
                ),
            )
        }
        return out
    }

    fun sanitizeThemeName(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim().replace(Regex("\\s+"), " ")
        if (trimmed.isEmpty()) return null
        return trimmed.take(MAX_SAVED_THEME_NAME_CHARS)
    }

    private fun parseJsonObjectSafe(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            JSONObject(trimmed)
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeFromObject(obj: JSONObject, fallback: EosQsThemeSpec): EosQsThemeSpec {
        val rawPreset = optIntSafe(obj, KEY_PRESET)
        val preset = if (rawPreset != null && EosQsPreset.entries.any { it.id == rawPreset }) {
            EosQsPreset.fromId(rawPreset)
        } else {
            fallback.preset
        }
        val base = EosQsThemeSpec.defaultForPreset(preset)

        val columns = optIntSafe(obj, KEY_COLUMNS) ?: base.columns
        val tileHeightDp = optIntSafe(obj, KEY_TILE_HEIGHT_DP) ?: base.tileHeightDp
        val activeCorner = optIntSafe(obj, KEY_ACTIVE_CORNER) ?: base.activeCornerPercent
        val inactiveCorner = optIntSafe(obj, KEY_INACTIVE_CORNER) ?: base.inactiveCornerPercent
        val fillStyle = QsFillStyle.fromKey(optStringSafe(obj, KEY_FILL_STYLE)) ?: base.fillStyle
        val rawShape = optStringSafe(obj, KEY_ICON_SHAPE)
        val iconShapeKey = if (rawShape != null && QSTileIconShapes.isKnownKey(rawShape)) {
            rawShape
        } else {
            base.iconShapeKey
        }
        val labelMode = QsLabelMode.fromKey(optStringSafe(obj, KEY_LABEL_MODE)) ?: base.labelMode
        val showVolume = optBoolSafe(obj, KEY_SHOW_VOLUME) ?: base.showVolumeSlider
        val brightnessTop = optBoolSafe(obj, KEY_BRIGHTNESS_TOP) ?: base.brightnessSliderAtTop

        val spans = LinkedHashMap<String, TileSpan>()
        val spansObj = obj.optJSONObject(KEY_TILE_SPANS)
        if (spansObj != null) {
            val keys = spansObj.keys()
            while (keys.hasNext() && spans.size < MAX_TILE_SPAN_ENTRIES) {
                val key = keys.next().trim()
                if (key.isEmpty() || key.length > MAX_TILE_SPEC_KEY_CHARS) continue
                val spanItem = spansObj.optJSONObject(key) ?: continue
                val w = optIntSafe(spanItem, KEY_SPAN_W) ?: continue
                val h = optIntSafe(spanItem, KEY_SPAN_H) ?: 1
                spans[key] = TileSpan(width = w, height = h)
            }
        }

        return EosQsThemeSpec(
            preset = preset,
            columns = columns,
            tileHeightDp = tileHeightDp,
            activeCornerPercent = activeCorner,
            inactiveCornerPercent = inactiveCorner,
            fillStyle = fillStyle,
            iconShapeKey = iconShapeKey,
            labelMode = labelMode,
            showVolumeSlider = showVolume,
            brightnessSliderAtTop = brightnessTop,
            tileSpans = spans,
        ).normalized()
    }

    private fun optIntSafe(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.opt(key)
        return when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun optBoolSafe(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.opt(key)
        return when (v) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> when {
                v.equals("true", ignoreCase = true) || v == "1" -> true
                v.equals("false", ignoreCase = true) || v == "0" -> false
                else -> null
            }
            else -> null
        }
    }

    private fun optStringSafe(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.opt(key)
        return v as? String
    }
}
