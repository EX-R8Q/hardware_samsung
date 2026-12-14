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

class SoundAliveFragment : SettingsBasePreferenceFragment(), Preference.OnPreferenceChangeListener {

    private lateinit var switchBar: MainSwitchPreference
    private lateinit var dolbyEnablePref: SwitchPreferenceCompat
    private lateinit var dolbyProfilePref: ListPreference
    private lateinit var adaptSoundPref: Preference
    private lateinit var equalizerPref: Preference
    private lateinit var concertHallPref: ListPreference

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

        equalizerPref = findPreference<Preference>(SoundAliveCore.PREF_EQ_SCREEN)!!
        equalizerPref.summary = SoundAliveCore.getPresetName(requireContext())
        equalizerPref.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), EqualizerActivity::class.java))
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
    }

    override fun onResume() {
        super.onResume()
        if (DolbyCore.isAvailable()) {
            dolbyEnablePref.isChecked = DolbyCore.isEnabled()
        }
        adaptSoundPref.isEnabled = AdaptSoundCore.isAvailable()
        adaptSoundPref.summary = AdaptSoundCore.getSummary(requireContext())
        equalizerPref.summary = SoundAliveCore.getPresetName(requireContext())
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
            preference == concertHallPref -> {
                val mode = (newValue as String).toIntOrNull() ?: SoundAliveCore.CONCERT_HALL_OFF
                SoundAliveCore.setConcertHallMode(mode, switchBar.isChecked)
            }
            key in strengthPrefs -> {
                val subParam = strengthPrefs.getValue(key)
                SoundAliveCore.setStrength(subParam, newValue as Boolean)
            }
        }
        return true
    }
}
