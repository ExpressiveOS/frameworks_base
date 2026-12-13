/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.eos.whatsnew

object WhatsNewTourContract {
    const val LATEST_CATALOG_REV: Int = 1
    const val SETTINGS_PACKAGE: String = "com.android.settings"
    const val TOUR_ACTIVITY_CLASS: String =
        "org.expressiveos.settings.whatsnew.WhatsNewTourActivity"
    const val EXTRA_TOUR_MODE: String =
        "org.expressiveos.settings.whatsnew.EXTRA_TOUR_MODE"
    const val EXTRA_FROM_REV: String =
        "org.expressiveos.settings.whatsnew.EXTRA_FROM_REV"
    const val EXTRA_BUILD_VERSION: String =
        "org.expressiveos.settings.whatsnew.EXTRA_BUILD_VERSION"
    const val MODE_UPDATE: String = "update"
    const val MODE_CLEAN_INSTALL: String = "clean_install"
    const val MODE_REPLAY: String = "replay"
    const val LAUNCH_SETTLE_DELAY_MS: Long = 600L
}
