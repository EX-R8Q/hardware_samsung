/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.android.settingslib.widget.SliderPreference

class EqualizerFragment : SettingsBasePreferenceFragment(), Preference.OnPreferenceChangeListener {

    private lateinit var presetPref: ListPreference
    private lateinit var bandSliders: List<SliderPreference>

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.equalizer_settings, rootKey)

        val enabled = SoundAliveCore.isAvailable() && SoundAliveCore.isEnabled()

        presetPref = findPreference<ListPreference>(SoundAliveCore.PREF_PRESET)!!
        presetPref.isEnabled = enabled
        presetPref.onPreferenceChangeListener = this

        bandSliders =
            List(SoundAliveCore.NUM_BANDS) { band ->
                findPreference<SliderPreference>("${SoundAliveCore.PREF_BAND_PREFIX}$band")!!.apply {
                    setMin(SoundAliveCore.MIN_BAND_LEVEL_DB)
                    setMax(SoundAliveCore.MAX_BAND_LEVEL_DB)
                    setSliderIncrement(1)
                    setShowSliderValue(true)
                    setUpdatesContinuously(true)
                    setTextStart(R.string.soundalive_db_min)
                    setTextEnd(R.string.soundalive_db_max)
                    isEnabled = enabled
                    onPreferenceChangeListener = this@EqualizerFragment
                }
            }

        findPreference<Preference>(PREF_EQ_RESET)!!.apply {
            isEnabled = enabled
            setOnPreferenceClickListener {
                resetEqualizer()
                true
            }
        }

        val currentPreset = SoundAliveCore.getSavedPreset(requireContext())
        val initialBands =
            if (currentPreset == SoundAliveCore.PRESET_CUSTOM) {
                SoundAliveCore.getCustomBands(requireContext())
            } else {
                SoundAliveCore.getPresetBands(requireContext(), currentPreset)
            }
        updateSliders(initialBands)
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        val key = preference.key
        when {
            preference == presetPref -> {
                val preset = (newValue as String).toIntOrNull() ?: SoundAliveCore.PRESET_NORMAL
                val levels = SoundAliveCore.applyPreset(requireContext(), preset)
                updateSliders(levels)
            }
            key.startsWith(SoundAliveCore.PREF_BAND_PREFIX) -> {
                val band = key.removePrefix(SoundAliveCore.PREF_BAND_PREFIX).toIntOrNull()
                if (band != null && band in 0 until SoundAliveCore.NUM_BANDS) {
                    val level = newValue as Int
                    SoundAliveCore.setBandLevel(band, level)
                    val customLevels =
                        IntArray(SoundAliveCore.NUM_BANDS) { i ->
                            if (i == band) level else bandSliders[i].value
                        }
                    SoundAliveCore.saveCustomBands(requireContext(), customLevels)
                    if (presetPref.value != SoundAliveCore.PRESET_CUSTOM.toString()) {
                        presetPref.value = SoundAliveCore.PRESET_CUSTOM.toString()
                    }
                }
            }
        }
        return true
    }

    private fun updateSliders(levels: IntArray) {
        for (i in 0 until SoundAliveCore.NUM_BANDS) {
            bandSliders[i].value = levels[i]
        }
    }

    private fun resetEqualizer() {
        val flat = IntArray(SoundAliveCore.NUM_BANDS)
        SoundAliveCore.saveCustomBands(requireContext(), flat)
        SoundAliveCore.applyPreset(requireContext(), SoundAliveCore.PRESET_NORMAL)
        presetPref.value = SoundAliveCore.PRESET_NORMAL.toString()
        updateSliders(flat)
    }

    companion object {
        private const val PREF_EQ_RESET = "soundalive_eq_reset"
    }
}
