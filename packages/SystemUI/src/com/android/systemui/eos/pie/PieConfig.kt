/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.pie

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.hypot

/** Supported actions invokable from an Expressive Pie slice. */
enum class PieActionId(val key: String) {
    BACK("back"),
    HOME("home"),
    RECENTS("recents"),
    NOTIFICATIONS("notifications"),
    QS("qs"),
    FLASHLIGHT("flashlight"),
    SCREENSHOT("screenshot"),
    POWER_MENU("power"),
    ASSISTANT("assistant"),
    CAMERA("camera");

    companion object {
        private val BY_KEY: Map<String, PieActionId> = entries.associateBy { it.key }

        fun fromKey(key: String): PieActionId? = BY_KEY[key]
    }
}

/** Screen edge(s) allowed to trigger Pie Controls. */
enum class PieEdge(val id: Int) {
    LEFT(0),
    RIGHT(1),
    BOTH(2);

    companion object {
        fun fromId(id: Int): PieEdge = entries.firstOrNull { it.id == id } ?: BOTH
    }
}

/** Vertical edge segment allowed to trigger Pie Controls. */
enum class PieZone(val id: Int) {
    BOTTOM_THIRD(0),
    MIDDLE_THIRD(1),
    FULL_EDGE(2);

    companion object {
        fun fromId(id: Int): PieZone = entries.firstOrNull { it.id == id } ?: BOTTOM_THIRD
    }
}

/** Material 3 Expressive visual styles supported by [ExpressivePieView]. */
enum class PieVisualStyle(val id: Int) {
    CLASSIC(0),
    FROSTED_GLASS(1),
    NEON(2);

    companion object {
        fun fromId(id: Int): PieVisualStyle = entries.firstOrNull { it.id == id } ?: CLASSIC
    }
}

/** Immutable runtime configuration and pure geometric helpers for Expressive Pie Controls. */
data class PieConfig(
    val enabled: Boolean = false,
    val edge: PieEdge = PieEdge.BOTH,
    val zone: PieZone = PieZone.BOTTOM_THIRD,
    val style: PieVisualStyle = PieVisualStyle.CLASSIC,
    val showStatus: Boolean = true,
    val scalePercent: Int = DEFAULT_SCALE_PERCENT,
    val actions: List<PieActionId> = DEFAULT_ACTIONS,
) {
    val innerActions: List<PieActionId>
        get() = actions.take(MAX_INNER_ACTIONS)

    val outerActions: List<PieActionId>
        get() = actions.drop(MAX_INNER_ACTIONS)

    val scaleFactor: Float
        get() = clampScale(scalePercent) / 100f

    fun isInTriggerZone(
        x: Float,
        y: Float,
        displayWidth: Int,
        displayHeight: Int,
        edgeWidthPx: Float,
        imeBottomInsetPx: Int,
    ): Boolean = isInTriggerZone(
        x = x,
        y = y,
        displayWidth = displayWidth,
        displayHeight = displayHeight,
        edgeWidthPx = edgeWidthPx,
        imeBottomInsetPx = imeBottomInsetPx,
        edge = edge,
        zone = zone,
    )

    /** Returns `false` for left edge, `true` for right edge, or `null` if not within edge width. */
    fun resolveTriggerEdge(x: Float, displayWidth: Int, edgeWidthPx: Float): Boolean? {
        if (displayWidth <= 0 || edgeWidthPx <= 0f || x < 0f || x > displayWidth) return null
        if (edge != PieEdge.RIGHT && x <= edgeWidthPx) return false
        if (edge != PieEdge.LEFT && x >= displayWidth - edgeWidthPx) return true
        return null
    }

    companion object {
        const val MIN_SCALE_PERCENT = 60
        const val MAX_SCALE_PERCENT = 150
        const val DEFAULT_SCALE_PERCENT = 100
        const val MAX_INNER_ACTIONS = 3
        const val MAX_ACTIONS = 9
        const val DEFAULT_ACTIONS_RAW =
            "back,home,recents,notifications,flashlight,screenshot,power"

        val DEFAULT_ACTIONS: List<PieActionId> = listOf(
            PieActionId.BACK,
            PieActionId.HOME,
            PieActionId.RECENTS,
            PieActionId.NOTIFICATIONS,
            PieActionId.FLASHLIGHT,
            PieActionId.SCREENSHOT,
            PieActionId.POWER_MENU,
        )

        /**
         * Parses comma-separated action keys with no split limit, trims tokens, ignores unknown
         * keys, deduplicates preserving first-seen order, caps at [MAX_ACTIONS] (9), and falls
         * back to [DEFAULT_ACTIONS] if no valid tokens remain.
         */
        fun parseActions(raw: String?): List<PieActionId> {
            if (raw.isNullOrBlank()) return DEFAULT_ACTIONS
            val parsed = ArrayList<PieActionId>(MAX_ACTIONS)
            val seen = HashSet<PieActionId>(MAX_ACTIONS)
            for (token in raw.split(",")) {
                val action = PieActionId.fromKey(token.trim().lowercase(Locale.ROOT)) ?: continue
                if (seen.add(action)) {
                    parsed.add(action)
                    if (parsed.size >= MAX_ACTIONS) break
                }
            }
            return if (parsed.isEmpty()) DEFAULT_ACTIONS else parsed
        }

        fun clampScale(scalePercent: Int): Int =
            scalePercent.coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)

        fun semicircleStartAngle(onRightEdge: Boolean): Float = if (onRightEdge) 90f else -90f

        fun isInTriggerZone(
            x: Float,
            y: Float,
            displayWidth: Int,
            displayHeight: Int,
            edgeWidthPx: Float,
            imeBottomInsetPx: Int,
            edge: PieEdge,
            zone: PieZone,
        ): Boolean {
            if (displayWidth <= 0 || displayHeight <= 0 || edgeWidthPx <= 0f) return false
            if (x < 0f || x > displayWidth.toFloat()) return false
            if (y < 0f || y > displayHeight.toFloat()) return false
            if (imeBottomInsetPx > 0 && y >= (displayHeight - imeBottomInsetPx).toFloat()) {
                return false
            }

            val onLeft = edge != PieEdge.RIGHT && x <= edgeWidthPx
            val onRight = edge != PieEdge.LEFT && x >= displayWidth.toFloat() - edgeWidthPx
            if (!onLeft && !onRight) return false

            val h = displayHeight.toFloat()
            return when (zone) {
                PieZone.BOTTOM_THIRD -> y >= h * (2f / 3f)
                PieZone.MIDDLE_THIRD -> y in (h / 3f)..(h * (2f / 3f))
                PieZone.FULL_EDGE -> y in 0f..h
            }
        }

        /**
         * Resolves the hovered slice using the exact same [semicircleStartAngle] and clockwise
         * `180°` sweep used by [ExpressivePieView] during rendering.
         */
        fun resolveSelectedSlice(
            dx: Float,
            dy: Float,
            onRightEdge: Boolean,
            innerActions: List<PieActionId>,
            outerActions: List<PieActionId>,
            innerMinPx: Float,
            innerMaxPx: Float,
            outerMinPx: Float,
            outerMaxPx: Float,
        ): PieActionId? {
            val r = hypot(dx, dy)
            val ringActions = when {
                r in innerMinPx..innerMaxPx -> innerActions
                r in outerMinPx..(outerMaxPx * 1.35f) -> outerActions.ifEmpty { innerActions }
                else -> return null
            }
            if (ringActions.isEmpty()) return null

            val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
            val startAngle = semicircleStartAngle(onRightEdge)
            val delta = ((angleDeg - startAngle) % 360f + 360f) % 360f
            if (delta > 180f) return null

            val index = ((delta / 180f) * ringActions.size)
                .toInt()
                .coerceIn(0, ringActions.lastIndex)
            return ringActions[index]
        }
    }
}
