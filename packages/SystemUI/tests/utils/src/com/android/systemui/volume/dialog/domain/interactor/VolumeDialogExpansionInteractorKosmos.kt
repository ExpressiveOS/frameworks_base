/*
 * SPDX-FileCopyrightText: ExpressiveOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.volume.dialog.domain.interactor

import android.content.applicationContext
import com.android.systemui.cos.VolumePanelLooks
import com.android.systemui.kosmos.Kosmos
import com.android.systemui.volume.StyledVolumePanelLooks
import java.util.Optional

var Kosmos.volumePanelLooks: Optional<VolumePanelLooks> by
    Kosmos.Fixture { Optional.of(StyledVolumePanelLooks()) }

val Kosmos.volumeDialogExpansionInteractor: VolumeDialogExpansionInteractor by
    Kosmos.Fixture {
        VolumeDialogExpansionInteractor(
            applicationContext,
            expandedAudioTileDetailsFeatureInteractor,
            volumePanelLooks,
        )
    }
