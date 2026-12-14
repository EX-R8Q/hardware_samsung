/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.util.Log
import androidx.preference.PreferenceManager
import java.util.UUID

object AdaptSoundCore {
    private const val TAG = "AdaptSoundCore"

    // Matches libmysound.so / Offload_MySound (dha) type UUID
    private val EFFECT_TYPE_MYSOUND =
        UUID.fromString("d2bc05e0-50b0-11e2-bcfd-0800200c9a66")

    // Dummy 1-byte value so Android AudioEffect JNI accepts setParameter()
    // (JNI rejects vsize == 0). EffectProxySec strips this byte for MySound so
    // libmysound.so sees psize == 12 and Offload_MySound sees psize + vsize == 12.
    private val DUMMY_VALUE = byteArrayOf(0)

    const val BANDS_PER_EAR = 6
    const val TOTAL_BANDS = 12
    const val MIN_GAIN = 5
    const val MAX_GAIN = 40
    const val GAIN_STEP = 5

    val BAND_FREQUENCIES_HZ = intArrayOf(250, 500, 1000, 2000, 4000, 8000)

    const val PROFILE_OFF = 0
    const val PROFILE_UNDER_30 = 1
    const val PROFILE_30_TO_60 = 2
    const val PROFILE_OVER_60 = 3
    const val PROFILE_CUSTOM = 4

    const val SOUND_PREF_CLEAR = 0
    const val SOUND_PREF_SOFT = 1

    // Stock OneUI Adapt Sound 12-band curves (6 left + 6 right: 250Hz..8kHz)
    // Extracted from Samsung AdaptSound_T (o3/a.java: Clear & Soft tables)
    private val FLAT_GAINS = intArrayOf(5, 5, 5, 5, 5, 5, 5, 5, 5, 5, 5, 5)

    private val CLEAR_PRESETS =
        mapOf(
            PROFILE_OFF to FLAT_GAINS,
            PROFILE_UNDER_30 to intArrayOf(5, 5, 5, 5, 5, 20, 5, 5, 5, 5, 5, 20),
            PROFILE_30_TO_60 to intArrayOf(10, 5, 10, 10, 15, 30, 10, 5, 10, 10, 15, 30),
            PROFILE_OVER_60 to intArrayOf(25, 25, 30, 35, 40, 40, 25, 25, 30, 35, 40, 40),
        )

    private val SOFT_PRESETS =
        mapOf(
            PROFILE_OFF to FLAT_GAINS,
            PROFILE_UNDER_30 to intArrayOf(20, 5, 5, 5, 5, 5, 20, 5, 5, 5, 5, 5),
            PROFILE_30_TO_60 to intArrayOf(30, 15, 10, 10, 5, 10, 30, 15, 10, 10, 5, 10),
            PROFILE_OVER_60 to intArrayOf(40, 40, 35, 30, 25, 25, 40, 40, 35, 30, 25, 25),
        )

    // Preference keys shared across AdaptSoundFragment, SoundAliveFragment, and BootCompletedReceiver
    const val PREF_ADAPT_SCREEN = "adapt_sound_screen"
    const val PREF_PROFILE = "adapt_sound_profile"
    const val PREF_SOUND_PREF = "adapt_sound_preference"
    const val PREF_HEARING_TEST = "adapt_sound_hearing_test"
    const val PREF_RESET = "adapt_sound_reset"
    const val PREF_GRAPH = "adapt_sound_graph"
    const val PREF_HAS_PERSONALIZED = "adapt_sound_has_personalized"
    const val PREF_CUSTOM_BAND_PREFIX = "adapt_sound_custom_band_"

    private val lock = Any()
    private var mySoundEffect: AudioEffect? = null

    private fun getOrCreateEffect(): AudioEffect? {
        mySoundEffect?.let { return it }
        return runCatching {
            AudioEffect(EFFECT_TYPE_MYSOUND, AudioEffect.EFFECT_TYPE_NULL, 0, 0)
        }.onFailure { e ->
            Log.e(TAG, "Failed to create Adapt Sound AudioEffect", e)
        }.getOrNull().also { mySoundEffect = it }
    }

    private fun <T> withEffect(block: (AudioEffect) -> T): T? = synchronized(lock) {
        val effect = getOrCreateEffect() ?: return null
        return runCatching { block(effect) }.getOrElse { e ->
            Log.w(TAG, "Adapt Sound AudioEffect call failed, recreating handle", e)
            runCatching { effect.release() }
            mySoundEffect = null
            val retry = getOrCreateEffect() ?: return null
            runCatching { block(retry) }.onFailure { err ->
                Log.e(TAG, "Adapt Sound AudioEffect retry failed", err)
            }.getOrNull()
        }
    }

    fun isAvailable(): Boolean = synchronized(lock) { getOrCreateEffect() != null }

    fun isEnabled(): Boolean = withEffect { it.enabled } ?: false

    fun isHeadphoneConnected(context: Context): Boolean {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return false
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (device in outputs) {
            when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_HEARING_AID -> return true
            }
        }
        return false
    }

    fun sanitizeGain(value: Int): Int {
        val clamped = value.coerceIn(MIN_GAIN, MAX_GAIN)
        val snapped = ((clamped + GAIN_STEP / 2) / GAIN_STEP) * GAIN_STEP
        return snapped.coerceIn(MIN_GAIN, MAX_GAIN)
    }

    fun getPresetGains(profile: Int, soundPreference: Int): IntArray {
        val table = if (soundPreference == SOUND_PREF_SOFT) SOFT_PRESETS else CLEAR_PRESETS
        return (table[profile] ?: FLAT_GAINS).copyOf()
    }

    fun getCustomGains(context: Context): IntArray {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return IntArray(TOTAL_BANDS) { i ->
            sanitizeGain(prefs.getInt("$PREF_CUSTOM_BAND_PREFIX$i", MIN_GAIN))
        }
    }

    fun saveCustomGains(context: Context, gains: IntArray) {
        if (gains.size != TOTAL_BANDS) return
        val editor = PreferenceManager.getDefaultSharedPreferences(context).edit()
        for (i in 0 until TOTAL_BANDS) {
            editor.putInt("$PREF_CUSTOM_BAND_PREFIX$i", sanitizeGain(gains[i]))
        }
        editor.apply()
    }

    fun getSavedProfile(context: Context): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(PREF_PROFILE, PROFILE_OFF.toString())?.toIntOrNull()
            ?.coerceIn(PROFILE_OFF, PROFILE_CUSTOM) ?: PROFILE_OFF
    }

    fun getSavedSoundPreference(context: Context): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(PREF_SOUND_PREF, SOUND_PREF_CLEAR.toString())?.toIntOrNull()
            ?.coerceIn(SOUND_PREF_CLEAR, SOUND_PREF_SOFT) ?: SOUND_PREF_CLEAR
    }

    fun getSummary(context: Context): String {
        val profile = getSavedProfile(context)
        val soundPref = getSavedSoundPreference(context)
        val toneLabel =
            context.getString(
                if (soundPref == SOUND_PREF_SOFT) {
                    R.string.adapt_sound_pref_soft
                } else {
                    R.string.adapt_sound_pref_clear
                }
            )
        return when (profile) {
            PROFILE_UNDER_30 ->
                context.getString(
                    R.string.adapt_sound_summary_with_tone,
                    context.getString(R.string.adapt_sound_profile_under_30),
                    toneLabel,
                )
            PROFILE_30_TO_60 ->
                context.getString(
                    R.string.adapt_sound_summary_with_tone,
                    context.getString(R.string.adapt_sound_profile_30_to_60),
                    toneLabel,
                )
            PROFILE_OVER_60 ->
                context.getString(
                    R.string.adapt_sound_summary_with_tone,
                    context.getString(R.string.adapt_sound_profile_over_60),
                    toneLabel,
                )
            PROFILE_CUSTOM -> context.getString(R.string.adapt_sound_profile_custom)
            else -> context.getString(R.string.adapt_sound_profile_off)
        }
    }

    fun setGains(gains: IntArray) {
        if (gains.size != TOTAL_BANDS) return
        val bytes = ByteArray(TOTAL_BANDS) { i -> sanitizeGain(gains[i]).toByte() }
        withEffect {
            val status = it.setParameter(bytes, DUMMY_VALUE)
            if (status != AudioEffect.SUCCESS) {
                Log.w(TAG, "setParameter(gains) returned status $status")
            }
        }
    }

    fun applyProfile(context: Context, profile: Int, soundPreference: Int): IntArray {
        val clampedProfile = profile.coerceIn(PROFILE_OFF, PROFILE_CUSTOM)
        if (clampedProfile == PROFILE_OFF) {
            setGains(FLAT_GAINS)
            withEffect { it.enabled = false }
            return FLAT_GAINS.copyOf()
        }
        val gains =
            if (clampedProfile == PROFILE_CUSTOM) {
                getCustomGains(context)
            } else {
                getPresetGains(clampedProfile, soundPreference)
            }
        setGains(gains)
        withEffect { it.enabled = true }
        return gains
    }

    fun hasPersonalizedProfile(context: Context): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getBoolean(PREF_HAS_PERSONALIZED, false) ||
            getSavedProfile(context) == PROFILE_CUSTOM
    }

    fun applyCustomTestResult(context: Context, gains: IntArray) {
        if (gains.size != TOTAL_BANDS) return
        saveCustomGains(context, gains)
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putBoolean(PREF_HAS_PERSONALIZED, true)
            .putString(PREF_PROFILE, PROFILE_CUSTOM.toString())
            .apply()
        setGains(gains)
        withEffect { it.enabled = true }
    }

    fun clearPersonalizedProfile(context: Context) {
        val wasCustom = getSavedProfile(context) == PROFILE_CUSTOM
        saveCustomGains(context, FLAT_GAINS)
        val editor =
            PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(PREF_HAS_PERSONALIZED, false)
        if (wasCustom) {
            editor.putString(PREF_PROFILE, PROFILE_OFF.toString())
        }
        editor.apply()
        if (wasCustom) {
            setGains(FLAT_GAINS)
            withEffect { it.enabled = false }
        }
    }

    fun setTemporarilyBypassed(context: Context, bypassed: Boolean) {
        if (bypassed) {
            setGains(FLAT_GAINS)
            withEffect { it.enabled = false }
        } else {
            applyPreferences(context)
        }
    }

    fun applyPreferences(context: Context) {
        val profile = getSavedProfile(context)
        val soundPref = getSavedSoundPreference(context)
        applyProfile(context, profile, soundPref)
    }
}
