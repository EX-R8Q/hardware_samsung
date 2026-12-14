/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.content.Intent
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.android.settingslib.widget.SliderPreference

class AdaptSoundFragment : SettingsBasePreferenceFragment(), Preference.OnPreferenceChangeListener {

    private lateinit var profilePref: ListPreference
    private lateinit var soundPref: ListPreference
    private lateinit var hearingTestPref: Preference
    private lateinit var resetPref: Preference
    private lateinit var bandSliders: List<SliderPreference>

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.adapt_sound_settings, rootKey)

        val available = AdaptSoundCore.isAvailable()

        profilePref = findPreference<ListPreference>(AdaptSoundCore.PREF_PROFILE)!!
        profilePref.isEnabled = available
        profilePref.onPreferenceChangeListener = this

        soundPref = findPreference<ListPreference>(AdaptSoundCore.PREF_SOUND_PREF)!!
        soundPref.onPreferenceChangeListener = this

        hearingTestPref = findPreference<Preference>(AdaptSoundCore.PREF_HEARING_TEST)!!
        hearingTestPref.isEnabled = available
        hearingTestPref.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), HearingTestActivity::class.java))
            true
        }

        resetPref = findPreference<Preference>(AdaptSoundCore.PREF_RESET)!!
        resetPref.isEnabled = available
        resetPref.setOnPreferenceClickListener {
            resetCustomProfile()
            true
        }

        bandSliders =
            List(AdaptSoundCore.TOTAL_BANDS) { index ->
                findPreference<SliderPreference>("${AdaptSoundCore.PREF_BAND_PREFIX}$index")!!.apply {
                    setMin(AdaptSoundCore.MIN_GAIN)
                    setMax(AdaptSoundCore.MAX_GAIN)
                    setSliderIncrement(AdaptSoundCore.GAIN_STEP)
                    setShowSliderValue(true)
                    setUpdatesContinuously(true)
                    setTextStart(R.string.adapt_sound_gain_min)
                    setTextEnd(R.string.adapt_sound_gain_max)
                    isEnabled = available
                    onPreferenceChangeListener = this@AdaptSoundFragment
                }
            }

        syncUiFromPreferences()
    }

    override fun onResume() {
        super.onResume()
        syncUiFromPreferences()
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        val key = preference.key
        when {
            preference == profilePref -> {
                val profile = (newValue as String).toIntOrNull() ?: AdaptSoundCore.PROFILE_OFF
                val tonePref =
                    soundPref.value?.toIntOrNull() ?: AdaptSoundCore.SOUND_PREF_CLEAR
                val gains = AdaptSoundCore.applyProfile(requireContext(), profile, tonePref)
                updateSoundPrefAvailability(profile)
                updateSliders(gains, profile != AdaptSoundCore.PROFILE_OFF)
            }
            preference == soundPref -> {
                val tonePref =
                    (newValue as String).toIntOrNull() ?: AdaptSoundCore.SOUND_PREF_CLEAR
                val profile =
                    profilePref.value?.toIntOrNull() ?: AdaptSoundCore.PROFILE_OFF
                if (profile in AdaptSoundCore.PROFILE_UNDER_30..AdaptSoundCore.PROFILE_OVER_60) {
                    val gains = AdaptSoundCore.applyProfile(requireContext(), profile, tonePref)
                    updateSliders(gains, true)
                }
            }
            key.startsWith(AdaptSoundCore.PREF_BAND_PREFIX) -> {
                val index = key.removePrefix(AdaptSoundCore.PREF_BAND_PREFIX).toIntOrNull()
                if (index != null && index in 0 until AdaptSoundCore.TOTAL_BANDS) {
                    val gain = AdaptSoundCore.sanitizeGain(newValue as Int)
                    val customGains =
                        IntArray(AdaptSoundCore.TOTAL_BANDS) { i ->
                            if (i == index) gain else AdaptSoundCore.sanitizeGain(bandSliders[i].value)
                        }
                    AdaptSoundCore.saveCustomGains(requireContext(), customGains)
                    if (profilePref.value != AdaptSoundCore.PROFILE_CUSTOM.toString()) {
                        profilePref.value = AdaptSoundCore.PROFILE_CUSTOM.toString()
                    }
                    updateSoundPrefAvailability(AdaptSoundCore.PROFILE_CUSTOM)
                    AdaptSoundCore.applyProfile(
                        requireContext(),
                        AdaptSoundCore.PROFILE_CUSTOM,
                        AdaptSoundCore.SOUND_PREF_CLEAR,
                    )
                }
            }
        }
        return true
    }

    private fun syncUiFromPreferences() {
        val available = AdaptSoundCore.isAvailable()
        val profile = AdaptSoundCore.getSavedProfile(requireContext())
        val tonePref = AdaptSoundCore.getSavedSoundPreference(requireContext())

        profilePref.isEnabled = available
        profilePref.value = profile.toString()
        soundPref.value = tonePref.toString()
        updateSoundPrefAvailability(profile)

        val gains =
            when (profile) {
                AdaptSoundCore.PROFILE_CUSTOM -> AdaptSoundCore.getCustomGains(requireContext())
                else -> AdaptSoundCore.getPresetGains(profile, tonePref)
            }
        updateSliders(gains, available && profile != AdaptSoundCore.PROFILE_OFF)
    }

    private fun updateSoundPrefAvailability(profile: Int) {
        val available = AdaptSoundCore.isAvailable()
        soundPref.isEnabled =
            available &&
                profile in AdaptSoundCore.PROFILE_UNDER_30..AdaptSoundCore.PROFILE_OVER_60
    }

    private fun updateSliders(gains: IntArray, enabled: Boolean) {
        for (i in 0 until AdaptSoundCore.TOTAL_BANDS) {
            bandSliders[i].isEnabled = enabled
            bandSliders[i].value = AdaptSoundCore.sanitizeGain(gains[i])
        }
    }

    private fun resetCustomProfile() {
        val flat = IntArray(AdaptSoundCore.TOTAL_BANDS) { AdaptSoundCore.MIN_GAIN }
        AdaptSoundCore.saveCustomGains(requireContext(), flat)
        val profile = AdaptSoundCore.getSavedProfile(requireContext())
        if (profile == AdaptSoundCore.PROFILE_CUSTOM) {
            AdaptSoundCore.applyProfile(
                requireContext(),
                AdaptSoundCore.PROFILE_CUSTOM,
                AdaptSoundCore.SOUND_PREF_CLEAR,
            )
            updateSliders(flat, AdaptSoundCore.isAvailable())
        }
    }
}
