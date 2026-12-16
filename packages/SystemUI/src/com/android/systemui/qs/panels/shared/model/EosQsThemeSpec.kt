/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

import android.util.Base64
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

    fun clampedToGrid(columns: Int): TileSpan {
        val safeCols = columns.coerceIn(1, EosQsThemeSpec.MAX_COLUMNS)
        return TileSpan(
            width = width.coerceIn(1, safeCols),
            height = height.coerceIn(1, EosQsThemeSpec.MAX_TILE_HEIGHT_SPAN),
        )
    }
}

/** User-saved named look entry persisted per-user in SharedPreferences. */
data class SavedQsTheme(
    val name: String,
    val shareCode: String,
    val presetId: Int,
)

/**
 * Complete bounded theme & geometry state for Expressive QS Studio.
 * Defaults preserve 100% stock ExpressiveOS 2.0 QS appearance and device auto-columns.
 */
data class EosQsThemeSpec(
    val preset: EosQsPreset = EosQsPreset.EXPRESSIVE,
    val columnsOverride: Int? = null,
    val tileHeightDp: Int = DEFAULT_TILE_HEIGHT_DP,
    val activeCornerPercent: Int = DEFAULT_ACTIVE_CORNER_PERCENT,
    val inactiveCornerPercent: Int = DEFAULT_INACTIVE_CORNER_PERCENT,
    val fillStyle: QsFillStyle = QsFillStyle.SOLID_ACCENT,
    val iconShapeKey: String = EosQsIconShapeCatalog.DEFAULT_KEY,
    val labelMode: QsLabelMode = QsLabelMode.INSIDE,
    val showVolumeSlider: Boolean = true,
    val brightnessSliderAtTop: Boolean = true,
    val tileSpans: Map<String, TileSpan> = emptyMap(),
    val customChrome: Boolean = false,
) {
    fun normalized(): EosQsThemeSpec {
        val safeCols = columnsOverride?.coerceIn(MIN_COLUMNS, MAX_COLUMNS)
        val spanClampCols = safeCols ?: MAX_COLUMNS
        val boundedSpans = LinkedHashMap<String, TileSpan>()
        for ((rawKey, span) in tileSpans) {
            if (boundedSpans.size >= EosQsThemeCodec.MAX_TILE_SPAN_ENTRIES) break
            val cleanKey = rawKey.trim()
            if (cleanKey.isEmpty() || cleanKey.length > EosQsThemeCodec.MAX_TILE_SPEC_KEY_CHARS) {
                continue
            }
            boundedSpans[cleanKey] = span.clamped(spanClampCols)
        }
        val safeShape = if (EosQsIconShapeCatalog.isKnownKey(iconShapeKey)) {
            iconShapeKey
        } else {
            EosQsIconShapeCatalog.DEFAULT_KEY
        }
        val clampedHeight = tileHeightDp.coerceIn(MIN_TILE_HEIGHT_DP, MAX_TILE_HEIGHT_DP)
        val clampedActiveCorner = activeCornerPercent.coerceIn(0, MAX_CORNER_PERCENT)
        val clampedInactiveCorner = inactiveCornerPercent.coerceIn(0, MAX_CORNER_PERCENT)
        val nonDefaultGeometry = preset != EosQsPreset.EXPRESSIVE ||
            clampedHeight != DEFAULT_TILE_HEIGHT_DP ||
            clampedActiveCorner != DEFAULT_ACTIVE_CORNER_PERCENT ||
            clampedInactiveCorner != DEFAULT_INACTIVE_CORNER_PERCENT ||
            fillStyle != QsFillStyle.SOLID_ACCENT ||
            labelMode == QsLabelMode.BELOW
        return copy(
            columnsOverride = safeCols,
            tileHeightDp = clampedHeight,
            activeCornerPercent = clampedActiveCorner,
            inactiveCornerPercent = clampedInactiveCorner,
            iconShapeKey = safeShape,
            tileSpans = boundedSpans,
            customChrome = customChrome || nonDefaultGeometry,
        )
    }

    fun spanFor(tileSpec: String, effectiveColumns: Int? = null): TileSpan? {
        val raw = tileSpans[tileSpec] ?: return null
        if (effectiveColumns != null) {
            return raw.clampedToGrid(effectiveColumns)
        }
        val clampCols = (columnsOverride ?: MAX_COLUMNS).coerceIn(MIN_COLUMNS, MAX_COLUMNS)
        return raw.clamped(clampCols)
    }

    /**
     * True when the tile chrome (colors, corner radii, height, fill, label placement) matches
     * stock ExpressiveOS 2.0 behavior. Legacy `QS_TILES_COLUMNS`, legacy `QS_TILE_ICON_SHAPE`,
     * legacy `QS_TILE_LABEL_HIDE`, slider toggles, and per-tile 2x2 spans do not force custom
     * chrome onto existing users.
     */
    fun isStockTileAppearance(): Boolean =
        !customChrome &&
            preset == EosQsPreset.EXPRESSIVE &&
            tileHeightDp == DEFAULT_TILE_HEIGHT_DP &&
            activeCornerPercent == DEFAULT_ACTIVE_CORNER_PERCENT &&
            inactiveCornerPercent == DEFAULT_INACTIVE_CORNER_PERCENT &&
            fillStyle == QsFillStyle.SOLID_ACCENT &&
            labelMode != QsLabelMode.BELOW

    companion object {
        const val MIN_COLUMNS = 2
        const val DEFAULT_COLUMNS = 4
        const val MAX_COLUMNS = 5
        const val MIN_TILE_HEIGHT_DP = 56
        const val DEFAULT_TILE_HEIGHT_DP = 72
        const val MAX_TILE_HEIGHT_DP = 88
        const val DEFAULT_ACTIVE_CORNER_PERCENT = 33
        const val DEFAULT_INACTIVE_CORNER_PERCENT = 50
        const val MAX_CORNER_PERCENT = 50
        const val MAX_TILE_HEIGHT_SPAN = 2

        fun defaultForPreset(preset: EosQsPreset): EosQsThemeSpec =
            when (preset) {
                EosQsPreset.EXPRESSIVE -> EosQsThemeSpec(
                    preset = EosQsPreset.EXPRESSIVE,
                    columnsOverride = null,
                    tileHeightDp = 72,
                    activeCornerPercent = 33,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.SOLID_ACCENT,
                    iconShapeKey = EosQsIconShapeCatalog.DEFAULT_KEY,
                    labelMode = QsLabelMode.INSIDE,
                    customChrome = false,
                )
                EosQsPreset.CLASSIC -> EosQsThemeSpec(
                    preset = EosQsPreset.CLASSIC,
                    columnsOverride = null,
                    tileHeightDp = 72,
                    activeCornerPercent = 50,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.SOLID_ACCENT,
                    iconShapeKey = EosQsIconShapeCatalog.DEFAULT_KEY,
                    labelMode = QsLabelMode.BELOW,
                    customChrome = true,
                )
                EosQsPreset.LIQUID_GLASS -> EosQsThemeSpec(
                    preset = EosQsPreset.LIQUID_GLASS,
                    columnsOverride = null,
                    tileHeightDp = 72,
                    activeCornerPercent = 36,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.GLASS,
                    iconShapeKey = "squircle",
                    labelMode = QsLabelMode.INSIDE,
                    customChrome = true,
                )
                EosQsPreset.BENTO -> EosQsThemeSpec(
                    preset = EosQsPreset.BENTO,
                    columnsOverride = null,
                    tileHeightDp = 76,
                    activeCornerPercent = 29,
                    inactiveCornerPercent = 29,
                    fillStyle = QsFillStyle.TONAL_CONTAINER,
                    iconShapeKey = "four_sided_cookie",
                    labelMode = QsLabelMode.INSIDE,
                    customChrome = true,
                )
                EosQsPreset.BLUEPRINT -> EosQsThemeSpec(
                    preset = EosQsPreset.BLUEPRINT,
                    columnsOverride = null,
                    tileHeightDp = 70,
                    activeCornerPercent = 22,
                    inactiveCornerPercent = 22,
                    fillStyle = QsFillStyle.OUTLINE,
                    iconShapeKey = "square",
                    labelMode = QsLabelMode.INSIDE,
                    customChrome = true,
                )
                EosQsPreset.SOFT_TONAL -> EosQsThemeSpec(
                    preset = EosQsPreset.SOFT_TONAL,
                    columnsOverride = null,
                    tileHeightDp = 74,
                    activeCornerPercent = 38,
                    inactiveCornerPercent = 50,
                    fillStyle = QsFillStyle.TONAL_CONTAINER,
                    iconShapeKey = "seven_sided_cookie",
                    labelMode = QsLabelMode.INSIDE,
                    customChrome = true,
                )
            }
    }
}

/**
 * Defensive bounded codec for [EosQsThemeSpec], portable `eosqs1:` Base64 share codes,
 * and saved-theme lists. Rejects oversized inputs prior to decoding or JSON allocation.
 */
object EosQsThemeCodec {
    const val SCHEMA_VERSION = 1
    const val SHARE_CODE_PREFIX = "eosqs1:"
    const val MAX_PAYLOAD_CHARS = 16_384
    const val MAX_SETTINGS_SPEC_CHARS = 4_096
    const val MAX_SAVED_THEMES_CHARS = 131_072
    const val MAX_SAVED_THEMES = 24
    const val MAX_SAVED_THEME_NAME_CHARS = 40
    const val MAX_TILE_SPAN_ENTRIES = 64
    const val MAX_TILE_SPEC_KEY_CHARS = 80

    private const val KEY_VERSION = "v"
    private const val KEY_PRESET = "preset"
    private const val KEY_COLUMNS_OVERRIDE = "columnsOverride"
    private const val KEY_COLUMNS_LEGACY = "columns"
    private const val KEY_TILE_HEIGHT_DP = "tileHeightDp"
    private const val KEY_ACTIVE_CORNER = "activeCornerPercent"
    private const val KEY_INACTIVE_CORNER = "inactiveCornerPercent"
    private const val KEY_FILL_STYLE = "fillStyle"
    private const val KEY_ICON_SHAPE = "iconShapeKey"
    private const val KEY_LABEL_MODE = "labelMode"
    private const val KEY_SHOW_VOLUME = "showVolumeSlider"
    private const val KEY_BRIGHTNESS_TOP = "brightnessSliderAtTop"
    private const val KEY_TILE_SPANS = "tileSpans"
    private const val KEY_CUSTOM_CHROME = "customChrome"
    private const val KEY_NAME = "name"
    private const val KEY_SPAN_W = "w"
    private const val KEY_SPAN_H = "h"

    private const val KEY_SAVED_NAME = "name"
    private const val KEY_SAVED_SHARE_CODE = "shareCode"
    private const val KEY_SAVED_PRESET_ID = "presetId"
    private const val KEY_COMPACT_NAME = "n"
    private const val KEY_COMPACT_SPEC = "s"

    private val CONTROL_AND_BIDI_REGEX =
        Regex("[\\p{Cc}\\p{Cf}\u202A-\u202E\u2066-\u2069]")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val RECOGNIZED_SEMANTIC_KEYS = setOf(
        KEY_PRESET,
        KEY_COLUMNS_OVERRIDE,
        KEY_COLUMNS_LEGACY,
        KEY_TILE_HEIGHT_DP,
        KEY_ACTIVE_CORNER,
        KEY_INACTIVE_CORNER,
        KEY_FILL_STYLE,
        KEY_ICON_SHAPE,
        KEY_LABEL_MODE,
        KEY_SHOW_VOLUME,
        KEY_BRIGHTNESS_TOP,
        KEY_TILE_SPANS,
        KEY_CUSTOM_CHROME,
    )

    fun encode(spec: EosQsThemeSpec, name: String? = null): String =
        encodeObjectBounded(spec, name).toString()

    internal fun encodeObjectBounded(spec: EosQsThemeSpec, name: String? = null): JSONObject {
        var working = spec.normalized()
        var obj = buildJsonObject(working, name)
        var encoded = obj.toString()
        if (encoded.length <= MAX_SETTINGS_SPEC_CHARS) return obj

        val mutableSpans = LinkedHashMap(working.tileSpans)
        while (encoded.length > MAX_SETTINGS_SPEC_CHARS && mutableSpans.isNotEmpty()) {
            val lastKey = mutableSpans.keys.lastOrNull() ?: break
            mutableSpans.remove(lastKey)
            working = working.copy(tileSpans = mutableSpans)
            obj = buildJsonObject(working, name)
            encoded = obj.toString()
        }
        return obj
    }

    private fun buildJsonObject(norm: EosQsThemeSpec, name: String?): JSONObject {
        val obj = JSONObject()
            .put(KEY_VERSION, SCHEMA_VERSION)
            .put(KEY_PRESET, norm.preset.id)
        if (norm.columnsOverride != null) {
            obj.put(KEY_COLUMNS_OVERRIDE, norm.columnsOverride)
        }
        obj.put(KEY_TILE_HEIGHT_DP, norm.tileHeightDp)
            .put(KEY_ACTIVE_CORNER, norm.activeCornerPercent)
            .put(KEY_INACTIVE_CORNER, norm.inactiveCornerPercent)
            .put(KEY_FILL_STYLE, norm.fillStyle.key)
            .put(KEY_ICON_SHAPE, norm.iconShapeKey)
            .put(KEY_LABEL_MODE, norm.labelMode.key)
            .put(KEY_SHOW_VOLUME, norm.showVolumeSlider)
            .put(KEY_BRIGHTNESS_TOP, norm.brightnessSliderAtTop)
            .put(KEY_CUSTOM_CHROME, norm.customChrome)

        if (norm.tileSpans.isNotEmpty()) {
            val spansObj = JSONObject()
            for ((tileSpec, span) in norm.tileSpans) {
                spansObj.put(
                    tileSpec,
                    JSONObject().put(KEY_SPAN_W, span.width).put(KEY_SPAN_H, span.height),
                )
            }
            obj.put(KEY_TILE_SPANS, spansObj)
        }
        val cleanName = sanitizeThemeName(name)
        if (cleanName != null) {
            obj.put(KEY_NAME, cleanName)
        }
        return obj
    }

    fun decode(rawJson: String?, fallbackPresetId: Int = 0): EosQsThemeSpec {
        val fallback = EosQsThemeSpec.defaultForPreset(EosQsPreset.fromId(fallbackPresetId))
        if (rawJson.isNullOrBlank() || rawJson.length > MAX_PAYLOAD_CHARS) return fallback
        val obj = parseJsonObjectSafe(rawJson) ?: return fallback
        if (!hasRecognizedKey(obj)) return fallback
        return decodeFromObject(obj, fallback)
    }

    fun exportShareCode(spec: EosQsThemeSpec, name: String? = null): String {
        val jsonBytes = encode(spec, name).toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.encodeToString(
            jsonBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return SHARE_CODE_PREFIX + encoded
    }

    fun importShareCode(rawCode: String?): EosQsThemeSpec? = importShareCodeWithName(rawCode)?.first

    fun importShareCodeWithName(rawCode: String?): Pair<EosQsThemeSpec, String?>? {
        if (rawCode == null || rawCode.length > MAX_PAYLOAD_CHARS) return null
        val trimmed = rawCode.trim()
        if (trimmed.isEmpty()) return null

        val jsonText = if (trimmed.startsWith(SHARE_CODE_PREFIX, ignoreCase = true)) {
            val payload = trimmed.substring(SHARE_CODE_PREFIX.length).trim()
            if (payload.isEmpty() || payload.length > MAX_PAYLOAD_CHARS) return null
            val decodedBytes = try {
                Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (decodedBytes.isEmpty() || decodedBytes.size > MAX_PAYLOAD_CHARS) return null
            String(decodedBytes, StandardCharsets.UTF_8)
        } else if (trimmed.startsWith("{")) {
            trimmed
        } else {
            return null
        }

        if (jsonText.length > MAX_PAYLOAD_CHARS) return null
        val obj = parseJsonObjectSafe(jsonText) ?: return null
        if (!hasRecognizedKey(obj)) return null
        val spec = decodeFromObject(obj, EosQsThemeSpec()).normalized()
        val optionalName = sanitizeThemeName(optStringSafe(obj, KEY_NAME))
        return spec to optionalName
    }

    fun encodeSavedThemesCompact(themes: List<SavedQsTheme>): String {
        val arr = JSONArray()
        for (entry in themes.take(MAX_SAVED_THEMES)) {
            val cleanName = sanitizeThemeName(entry.name) ?: continue
            val parsedSpec = importShareCode(entry.shareCode) ?: continue
            val item = JSONObject()
                .put(KEY_COMPACT_NAME, cleanName)
                .put(KEY_COMPACT_SPEC, encodeObjectBounded(parsedSpec))
            arr.put(item)
        }
        return arr.toString()
    }

    fun encodeSavedThemes(themes: List<SavedQsTheme>): String = encodeSavedThemesCompact(themes)

    fun decodeSavedThemes(rawJson: String?): List<SavedQsTheme> {
        if (rawJson.isNullOrBlank() || rawJson.length > MAX_SAVED_THEMES_CHARS) return emptyList()
        val arr = try {
            JSONArray(rawJson.trim())
        } catch (_: Throwable) {
            return emptyList()
        }
        val out = ArrayList<SavedQsTheme>(minOf(arr.length(), MAX_SAVED_THEMES))
        for (i in 0 until arr.length()) {
            if (out.size >= MAX_SAVED_THEMES) break
            val obj = arr.optJSONObject(i) ?: continue
            val compactName = sanitizeThemeName(obj.optString(KEY_COMPACT_NAME, ""))
            val compactSpecObj = obj.optJSONObject(KEY_COMPACT_SPEC)
            if (compactName != null && compactSpecObj != null && hasRecognizedKey(compactSpecObj)) {
                val spec = decodeFromObject(compactSpecObj, EosQsThemeSpec()).normalized()
                out.add(
                    SavedQsTheme(
                        name = compactName,
                        shareCode = exportShareCode(spec),
                        presetId = spec.preset.id,
                    )
                )
                continue
            }
            val legacyName = sanitizeThemeName(obj.optString(KEY_SAVED_NAME, "")) ?: continue
            val code = obj.optString(KEY_SAVED_SHARE_CODE, "").trim()
            if (code.length > MAX_PAYLOAD_CHARS) continue
            val parsed = importShareCode(code) ?: continue
            out.add(
                SavedQsTheme(
                    name = legacyName,
                    shareCode = exportShareCode(parsed),
                    presetId = parsed.preset.id,
                )
            )
        }
        return out
    }

    fun sanitizeThemeName(raw: String?): String? {
        if (raw == null) return null
        val cleaned = raw
            .replace(WHITESPACE_REGEX, " ")
            .replace(CONTROL_AND_BIDI_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return null
        return cleaned.take(MAX_SAVED_THEME_NAME_CHARS)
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

    private fun hasRecognizedKey(obj: JSONObject): Boolean {
        val keys = obj.keys()
        while (keys.hasNext()) {
            if (keys.next() in RECOGNIZED_SEMANTIC_KEYS) return true
        }
        return false
    }

    private fun decodeFromObject(obj: JSONObject, fallback: EosQsThemeSpec): EosQsThemeSpec {
        val rawPreset = optIntSafe(obj, KEY_PRESET)
        val preset = if (rawPreset != null && EosQsPreset.entries.any { it.id == rawPreset }) {
            EosQsPreset.fromId(rawPreset)
        } else {
            fallback.preset
        }
        val base = EosQsThemeSpec.defaultForPreset(preset)

        val columnsOverride = if (obj.has(KEY_COLUMNS_OVERRIDE)) {
            optIntSafe(obj, KEY_COLUMNS_OVERRIDE)
        } else if (obj.has(KEY_COLUMNS_LEGACY)) {
            optIntSafe(obj, KEY_COLUMNS_LEGACY) ?: base.columnsOverride
        } else {
            base.columnsOverride
        }
        val tileHeightDp = optIntSafe(obj, KEY_TILE_HEIGHT_DP) ?: base.tileHeightDp
        val activeCorner = optIntSafe(obj, KEY_ACTIVE_CORNER) ?: base.activeCornerPercent
        val inactiveCorner = optIntSafe(obj, KEY_INACTIVE_CORNER) ?: base.inactiveCornerPercent
        val fillStyle = QsFillStyle.fromKey(optStringSafe(obj, KEY_FILL_STYLE)) ?: base.fillStyle
        val rawShape = optStringSafe(obj, KEY_ICON_SHAPE)
        val iconShapeKey = if (EosQsIconShapeCatalog.isKnownKey(rawShape)) {
            rawShape!!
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

        val explicitCustomChrome = optBoolSafe(obj, KEY_CUSTOM_CHROME)
        val customChrome = explicitCustomChrome ?: (
            (obj.has(KEY_ICON_SHAPE) && iconShapeKey != EosQsIconShapeCatalog.DEFAULT_KEY) ||
                (obj.has(KEY_LABEL_MODE) && labelMode != QsLabelMode.INSIDE)
            )

        return EosQsThemeSpec(
            preset = preset,
            columnsOverride = columnsOverride,
            tileHeightDp = tileHeightDp,
            activeCornerPercent = activeCorner,
            inactiveCornerPercent = inactiveCorner,
            fillStyle = fillStyle,
            iconShapeKey = iconShapeKey,
            labelMode = labelMode,
            showVolumeSlider = showVolume,
            brightnessSliderAtTop = brightnessTop,
            tileSpans = spans,
            customChrome = customChrome,
        ).normalized()
    }

    private fun optIntSafe(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val v = obj.opt(key)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun optBoolSafe(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val v = obj.opt(key)) {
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
        return obj.opt(key) as? String
    }
}
