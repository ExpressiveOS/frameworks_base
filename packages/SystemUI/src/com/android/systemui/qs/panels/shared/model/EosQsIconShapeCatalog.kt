/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.shared.model

/** Shared, UI-independent catalog of Quick Settings tile icon shape keys. */
object EosQsIconShapeCatalog {
    const val DEFAULT_KEY = "circle"

    val ALL_KEYS: List<String> = listOf(
        "circle",
        "square",
        "four_sided_cookie",
        "seven_sided_cookie",
        "arch",
        "ios_rounded_square",
        "meow",
        "flower",
        "heart",
        "hexagon",
        "leaf",
        "cloudy",
        "cylindrical",
        "stretched",
        "pebble",
        "rice_balls",
        "rounded_rect",
        "squircle",
        "tapered_rect",
        "teardrop",
        "vessel",
        "rounded_hexagon",
        "pokesign",
        "ninja",
        "just_icons",
        "outline_style",
        "dotted_circle",
        "squaremedo",
    )

    val NO_BACKGROUND_KEYS: Set<String> = setOf(
        "just_icons",
        "outline_style",
        "dotted_circle",
        "squaremedo",
    )

    private val KNOWN_KEYS: Set<String> = ALL_KEYS.toHashSet()

    fun isKnownKey(key: String?): Boolean = key != null && key in KNOWN_KEYS
}
