/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.android.settingslib.widget.LayoutPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment

class AdaptSoundFragment : SettingsBasePreferenceFragment(), Preference.OnPreferenceChangeListener {

    private lateinit var profilePref: ListPreference
    private lateinit var soundPref: ListPreference
    private lateinit var hearingTestPref: Preference
    private lateinit var resetPref: Preference
    private lateinit var graphSubtitle: TextView
    private lateinit var leftGraph: AdaptSoundGraphView
    private lateinit var rightGraph: AdaptSoundGraphView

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
            AdaptSoundCore.clearPersonalizedProfile(requireContext())
            syncUiFromPreferences()
            true
        }

        val graphPref = findPreference<LayoutPreference>(AdaptSoundCore.PREF_GRAPH)!!
        graphSubtitle = graphPref.findViewById(R.id.adapt_sound_graph_subtitle)
        leftGraph = graphPref.findViewById(R.id.adapt_sound_graph_left)
        rightGraph = graphPref.findViewById(R.id.adapt_sound_graph_right)

        syncUiFromPreferences()
    }

    override fun onResume() {
        super.onResume()
        syncUiFromPreferences()
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        when (preference) {
            profilePref -> {
                val profile = (newValue as String).toIntOrNull() ?: AdaptSoundCore.PROFILE_OFF
                val tonePref =
                    soundPref.value?.toIntOrNull() ?: AdaptSoundCore.SOUND_PREF_CLEAR
                val gains = AdaptSoundCore.applyProfile(requireContext(), profile, tonePref)
                updateSoundPrefAvailability(profile)
                updateGraph(profile, tonePref, gains)
            }
            soundPref -> {
                val tonePref =
                    (newValue as String).toIntOrNull() ?: AdaptSoundCore.SOUND_PREF_CLEAR
                val profile =
                    profilePref.value?.toIntOrNull() ?: AdaptSoundCore.PROFILE_OFF
                if (profile in AdaptSoundCore.PROFILE_UNDER_30..AdaptSoundCore.PROFILE_OVER_60) {
                    val gains = AdaptSoundCore.applyProfile(requireContext(), profile, tonePref)
                    updateGraph(profile, tonePref, gains)
                }
            }
        }
        return true
    }

    private fun syncUiFromPreferences() {
        val context = requireContext()
        val available = AdaptSoundCore.isAvailable()
        val hasPersonalized = AdaptSoundCore.hasPersonalizedProfile(context)
        val profile = AdaptSoundCore.getSavedProfile(context)
        val tonePref = AdaptSoundCore.getSavedSoundPreference(context)

        updateProfileEntries(hasPersonalized)
        profilePref.isEnabled = available
        profilePref.value = profile.toString()
        soundPref.value = tonePref.toString()
        updateSoundPrefAvailability(profile)

        resetPref.isVisible = hasPersonalized
        resetPref.isEnabled = available && hasPersonalized

        val gains =
            when (profile) {
                AdaptSoundCore.PROFILE_CUSTOM -> AdaptSoundCore.getCustomGains(context)
                else -> AdaptSoundCore.getPresetGains(profile, tonePref)
            }
        updateGraph(profile, tonePref, gains)
    }

    private fun updateProfileEntries(includePersonalized: Boolean) {
        val entries =
            if (includePersonalized) {
                resources.getStringArray(R.array.adapt_sound_profile_entries)
            } else {
                resources.getStringArray(R.array.adapt_sound_profile_entries_default)
            }
        val values =
            if (includePersonalized) {
                resources.getStringArray(R.array.adapt_sound_profile_values)
            } else {
                resources.getStringArray(R.array.adapt_sound_profile_values_default)
            }
        profilePref.entries = entries
        profilePref.entryValues = values
    }

    private fun updateSoundPrefAvailability(profile: Int) {
        val available = AdaptSoundCore.isAvailable()
        soundPref.isEnabled =
            available &&
                profile in AdaptSoundCore.PROFILE_UNDER_30..AdaptSoundCore.PROFILE_OVER_60
    }

    private fun updateGraph(profile: Int, tonePref: Int, gains: IntArray) {
        val active = AdaptSoundCore.isAvailable() && profile != AdaptSoundCore.PROFILE_OFF
        val left = gains.copyOfRange(0, AdaptSoundCore.BANDS_PER_EAR)
        val right = gains.copyOfRange(AdaptSoundCore.BANDS_PER_EAR, AdaptSoundCore.TOTAL_BANDS)
        leftGraph.setBandGains(left, active)
        rightGraph.setBandGains(right, active)

        graphSubtitle.text =
            if (profile == AdaptSoundCore.PROFILE_OFF) {
                getString(R.string.adapt_sound_graph_subtitle_off)
            } else {
                val toneLabel =
                    getString(
                        if (tonePref == AdaptSoundCore.SOUND_PREF_SOFT) {
                            R.string.adapt_sound_pref_soft
                        } else {
                            R.string.adapt_sound_pref_clear
                        }
                    )
                val profileLabel =
                    when (profile) {
                        AdaptSoundCore.PROFILE_UNDER_30 ->
                            getString(
                                R.string.adapt_sound_summary_with_tone,
                                getString(R.string.adapt_sound_profile_under_30),
                                toneLabel,
                            )
                        AdaptSoundCore.PROFILE_30_TO_60 ->
                            getString(
                                R.string.adapt_sound_summary_with_tone,
                                getString(R.string.adapt_sound_profile_30_to_60),
                                toneLabel,
                            )
                        AdaptSoundCore.PROFILE_OVER_60 ->
                            getString(
                                R.string.adapt_sound_summary_with_tone,
                                getString(R.string.adapt_sound_profile_over_60),
                                toneLabel,
                            )
                        else -> getString(R.string.adapt_sound_profile_custom)
                    }
                getString(R.string.adapt_sound_graph_subtitle_active, profileLabel)
            }
    }
}
