/*
 * SPDX-FileCopyrightText: 2022-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.preference.PreferenceManager

class DolbyTile : TileService() {
    private var isEnabled = false
        set(value) {
            field = value
            qsTile.state = if (value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            qsTile.subtitle = DolbyCore.getProfileName(this)
            qsTile.updateTile()
        }

    override fun onStartListening() {
        super.onStartListening()
        isEnabled = DolbyCore.isEnabled()
    }

    override fun onClick() {
        isEnabled = !isEnabled
        DolbyCore.setEnabled(this, isEnabled)
        PreferenceManager.getDefaultSharedPreferences(this)
            .edit()
            .putBoolean(DolbyCore.PREF_DOLBY_ENABLE, isEnabled)
            .apply()
    }
}
