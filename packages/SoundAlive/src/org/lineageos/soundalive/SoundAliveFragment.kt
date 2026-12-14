/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.content.Intent
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.widget.MainSwitchPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.android.settingslib.widget.SliderPreference

class SoundAliveFragment : SettingsBasePreferenceFragment(), Preference.OnPreferenceChangeListener {

    private lateinit var switchBar: MainSwitchPreference
    private lateinit var dolbyEnablePref: SwitchPreferenceCompat
    private lateinit var dolbyProfilePref: ListPreference
    private lateinit var adaptSoundPref: Preference
    private lateinit var presetPref: ListPreference
    private lateinit var concertHallPref: ListPreference
    private lateinit var bandSliders: List<SliderPreference>

    private val strengthPrefs = mutableMapOf<String, Int>()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.soundalive_settings, rootKey)

        switchBar = findPreference<MainSwitchPreference>(SoundAliveCore.PREF_ENABLE)!!
        switchBar.onPreferenceChangeListener = this
        val available = SoundAliveCore.isAvailable()
        switchBar.isEnabled = available
        switchBar.isChecked = available && SoundAliveCore.isEnabled()

        dolbyEnablePref = findPreference<SwitchPreferenceCompat>(DolbyCore.PREF_DOLBY_ENABLE)!!
        dolbyEnablePref.onPreferenceChangeListener = this
        val dolbyAvailable = DolbyCore.isAvailable()
        dolbyEnablePref.isEnabled = dolbyAvailable
        dolbyEnablePref.isChecked = dolbyAvailable && DolbyCore.isEnabled()

        dolbyProfilePref = findPreference<ListPreference>(DolbyCore.PREF_DOLBY_PROFILE)!!
        dolbyProfilePref.onPreferenceChangeListener = this

        adaptSoundPref = findPreference<Preference>(AdaptSoundCore.PREF_ADAPT_SCREEN)!!
        adaptSoundPref.isEnabled = AdaptSoundCore.isAvailable()
        adaptSoundPref.summary = AdaptSoundCore.getSummary(requireContext())
        adaptSoundPref.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), AdaptSoundActivity::class.java))
            true
        }

        presetPref = findPreference<ListPreference>(SoundAliveCore.PREF_PRESET)!!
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
                    onPreferenceChangeListener = this@SoundAliveFragment
                }
            }

        findPreference<Preference>(PREF_EQ_RESET)!!.setOnPreferenceClickListener {
            resetEqualizer()
            true
        }

        val toggleMappings =
            mapOf(
                SoundAliveCore.PREF_3D to SoundAliveCore.STRENGTH_3D,
                SoundAliveCore.PREF_BASS to SoundAliveCore.STRENGTH_BASS,
                SoundAliveCore.PREF_CLARITY to SoundAliveCore.STRENGTH_CLARITY,
                SoundAliveCore.PREF_VIRTUAL to SoundAliveCore.STRENGTH_VIRTUAL,
                SoundAliveCore.PREF_TUBE_AMP to SoundAliveCore.STRENGTH_TUBE_AMP,
            )
        for ((key, subParam) in toggleMappings) {
            strengthPrefs[key] = subParam
            findPreference<SwitchPreferenceCompat>(key)!!.onPreferenceChangeListener = this
        }

        concertHallPref = findPreference<ListPreference>(SoundAliveCore.PREF_CONCERT_HALL)!!
        concertHallPref.onPreferenceChangeListener = this

        val currentPreset = presetPref.value?.toIntOrNull() ?: SoundAliveCore.PRESET_NORMAL
        val initialBands =
            if (currentPreset == SoundAliveCore.PRESET_CUSTOM) {
                SoundAliveCore.getCustomBands(requireContext())
            } else {
                SoundAliveCore.getPresetBands(requireContext(), currentPreset)
            }
        updateSliders(initialBands)
    }

    override fun onResume() {
        super.onResume()
        if (DolbyCore.isAvailable()) {
            dolbyEnablePref.isChecked = DolbyCore.isEnabled()
        }
        adaptSoundPref.isEnabled = AdaptSoundCore.isAvailable()
        adaptSoundPref.summary = AdaptSoundCore.getSummary(requireContext())
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        val key = preference.key
        when {
            preference == switchBar -> {
                SoundAliveCore.setEnabled(requireContext(), newValue as Boolean)
            }
            preference == dolbyEnablePref -> {
                DolbyCore.setEnabled(requireContext(), newValue as Boolean)
            }
            preference == dolbyProfilePref -> {
                val profile = (newValue as String).toIntOrNull() ?: DolbyCore.PROFILE_AUTO
                if (dolbyEnablePref.isChecked) {
                    DolbyCore.setProfile(profile)
                }
            }
            preference == presetPref -> {
                val preset = (newValue as String).toIntOrNull() ?: SoundAliveCore.PRESET_NORMAL
                val levels = SoundAliveCore.applyPreset(requireContext(), preset)
                updateSliders(levels)
            }
            preference == concertHallPref -> {
                val mode = (newValue as String).toIntOrNull() ?: SoundAliveCore.CONCERT_HALL_OFF
                SoundAliveCore.setConcertHallMode(mode, switchBar.isChecked)
            }
            key in strengthPrefs -> {
                val subParam = strengthPrefs.getValue(key)
                SoundAliveCore.setStrength(subParam, newValue as Boolean)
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
