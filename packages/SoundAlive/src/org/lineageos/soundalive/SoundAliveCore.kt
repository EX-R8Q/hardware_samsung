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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

object SoundAliveCore {
    private const val TAG = "SoundAliveCore"

    // Matches SemSoundAlive.EFFECT_TYPE_SOUNDALIVE and libaudiosaplus_sec.so / libaudioeffectoffload.so
    private val EFFECT_TYPE_SOUNDALIVE =
        UUID.fromString("c4da1d1f-7cdf-42e2-ba60-efc7eb3508a3")

    // Matches libmyspace.so / Offload_MySpace (sa3d)
    private val EFFECT_TYPE_MYSPACE =
        UUID.fromString("b6c0ace0-655a-11e4-9801-0002a5d5c51b")

    // SemSoundAlive parameter IDs
    private const val PARAM_BAND_LEVEL = 2
    private const val PARAM_PROPERTIES = 9
    private const val PARAM_STRENGTH = 10

    // MySpace (sa3d) parameter ID
    private const val MYSPACE_PARAM_PRESET = 0

    // Stock OneUI SoundAlive preset IDs (from SoundAlive_T)
    const val PRESET_NORMAL = 0
    const val PRESET_POP = 1
    const val PRESET_CLASSIC = 2
    const val PRESET_JAZZ = 3
    const val PRESET_ROCK = 4
    const val PRESET_CUSTOM = 5

    // Stock OneUI SoundAlive 9-band EQ preset curves (63Hz..16kHz, in dB)
    // Extracted from Samsung SoundAlive_T (f6240c: headphones/BT/USB, f6241d: speaker)
    private val HEADPHONE_PRESETS =
        mapOf(
            PRESET_NORMAL to intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
            PRESET_POP to intArrayOf(-2, -2, 0, 0, 3, 2, 3, 0, -4),
            PRESET_CLASSIC to intArrayOf(-5, -4, -1, 0, 0, 1, 1, 0, 6),
            PRESET_JAZZ to intArrayOf(3, 4, 1, -2, 0, 0, 1, 0, -1),
            PRESET_ROCK to intArrayOf(1, 2, -1, -2, -1, 1, 2, 2, 1),
        )

    private val SPEAKER_PRESETS =
        mapOf(
            PRESET_NORMAL to intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0),
            PRESET_POP to intArrayOf(0, 0, 0, 0, 2, 2, 3, -2, -4),
            PRESET_CLASSIC to intArrayOf(0, 0, -1, -6, 0, 1, 1, 0, 6),
            PRESET_JAZZ to intArrayOf(0, 0, 2, 5, -6, -2, -1, 2, -1),
            PRESET_ROCK to intArrayOf(0, 0, 1, 3, -10, -2, -1, 3, 3),
        )

    // PARAM_STRENGTH sub-parameters (verified in libaudiosaplus_sec.so & libaudioeffectoffload.so)
    const val STRENGTH_3D = 0
    const val STRENGTH_BASS = 1
    const val STRENGTH_CLARITY = 2
    const val STRENGTH_CONCERT_HALL = 3
    const val STRENGTH_VIRTUAL = 4
    const val STRENGTH_TUBE_AMP = 5

    // Concert Hall (MySpace / sa3d) modes
    const val CONCERT_HALL_OFF = 0
    const val CONCERT_HALL_STUDIO = 1
    const val CONCERT_HALL_HALL = 2
    const val CONCERT_HALL_CLUB = 3

    const val NUM_BANDS = 9
    const val MIN_BAND_LEVEL_DB = -12
    const val MAX_BAND_LEVEL_DB = 12

    // Preference keys shared between SoundAliveFragment, EqualizerFragment, and BootCompletedReceiver
    const val PREF_ENABLE = "soundalive_enable"
    const val PREF_EQ_SCREEN = "soundalive_eq_screen"
    const val PREF_PRESET = "soundalive_preset"
    const val PREF_BAND_PREFIX = "soundalive_band_"
    const val PREF_CUSTOM_BAND_PREFIX = "soundalive_custom_band_"
    const val PREF_3D = "soundalive_3d"
    const val PREF_BASS = "soundalive_bass"
    const val PREF_CLARITY = "soundalive_clarity"
    const val PREF_VIRTUAL = "soundalive_virtual"
    const val PREF_TUBE_AMP = "soundalive_tube_amp"
    const val PREF_CONCERT_HALL = "soundalive_concert_hall"

    private val lock = Any()
    private var saEffect: AudioEffect? = null
    private var mySpaceEffect: AudioEffect? = null

    private fun getOrCreateSaEffect(): AudioEffect? {
        saEffect?.let { return it }
        return runCatching {
            AudioEffect(EFFECT_TYPE_SOUNDALIVE, AudioEffect.EFFECT_TYPE_NULL, 0, 0)
        }.onFailure { e ->
            Log.e(TAG, "Failed to create SoundAlive AudioEffect", e)
        }.getOrNull().also { saEffect = it }
    }

    private fun getOrCreateMySpaceEffect(): AudioEffect? {
        mySpaceEffect?.let { return it }
        return runCatching {
            AudioEffect(EFFECT_TYPE_MYSPACE, AudioEffect.EFFECT_TYPE_NULL, 0, 0)
        }.onFailure { e ->
            Log.w(TAG, "Failed to create MySpace AudioEffect", e)
        }.getOrNull().also { mySpaceEffect = it }
    }

    private fun <T> withSaEffect(block: (AudioEffect) -> T): T? = synchronized(lock) {
        val effect = getOrCreateSaEffect() ?: return null
        return runCatching { block(effect) }.getOrElse { e ->
            Log.w(TAG, "SoundAlive AudioEffect call failed, recreating handle", e)
            runCatching { effect.release() }
            saEffect = null
            val retry = getOrCreateSaEffect() ?: return null
            runCatching { block(retry) }.onFailure { err ->
                Log.e(TAG, "SoundAlive AudioEffect retry failed", err)
            }.getOrNull()
        }
    }

    private fun <T> withMySpaceEffect(block: (AudioEffect) -> T): T? = synchronized(lock) {
        val effect = getOrCreateMySpaceEffect() ?: return null
        return runCatching { block(effect) }.getOrElse { e ->
            Log.w(TAG, "MySpace AudioEffect call failed, recreating handle", e)
            runCatching { effect.release() }
            mySpaceEffect = null
            val retry = getOrCreateMySpaceEffect() ?: return null
            runCatching { block(retry) }.onFailure { err ->
                Log.e(TAG, "MySpace AudioEffect retry failed", err)
            }.getOrNull()
        }
    }

    fun isAvailable(): Boolean = synchronized(lock) { getOrCreateSaEffect() != null }

    fun isEnabled(): Boolean = withSaEffect { it.enabled } ?: false

    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) {
            applySavedParameters(context, true)
        } else {
            // Offload_SoundAliveSec ignores EFFECT_CMD_DISABLE without resetting
            // ADSP "SA data", so push neutral flat parameters before disabling.
            resetEffectsToNeutral()
            withSaEffect { it.enabled = false }
            withMySpaceEffect { it.enabled = false }
        }
    }

    private fun resetEffectsToNeutral() {
        setAllBandLevels(IntArray(NUM_BANDS))
        setStrength(STRENGTH_3D, false)
        setStrength(STRENGTH_BASS, false)
        setStrength(STRENGTH_CLARITY, false)
        setStrength(STRENGTH_CONCERT_HALL, false)
        setStrength(STRENGTH_VIRTUAL, false)
        setStrength(STRENGTH_TUBE_AMP, false)
    }

    fun isSpeakerOutput(context: Context): Boolean {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return true
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (device in outputs) {
            when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_LINE_DIGITAL -> return false
            }
        }
        return true
    }

    fun getPresetBands(context: Context, preset: Int): IntArray {
        val table = if (isSpeakerOutput(context)) SPEAKER_PRESETS else HEADPHONE_PRESETS
        return (table[preset] ?: table.getValue(PRESET_NORMAL)).copyOf()
    }

    fun getCustomBands(context: Context): IntArray {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return IntArray(NUM_BANDS) { i ->
            prefs.getInt("$PREF_CUSTOM_BAND_PREFIX$i", 0)
                .coerceIn(MIN_BAND_LEVEL_DB, MAX_BAND_LEVEL_DB)
        }
    }

    fun saveCustomBands(context: Context, levels: IntArray) {
        if (levels.size != NUM_BANDS) return
        val editor = PreferenceManager.getDefaultSharedPreferences(context).edit()
        for (i in 0 until NUM_BANDS) {
            editor.putInt(
                "$PREF_CUSTOM_BAND_PREFIX$i",
                levels[i].coerceIn(MIN_BAND_LEVEL_DB, MAX_BAND_LEVEL_DB),
            )
        }
        editor.apply()
    }

    fun getSavedPreset(context: Context): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(PREF_PRESET, PRESET_NORMAL.toString())?.toIntOrNull()
            ?.coerceIn(PRESET_NORMAL, PRESET_CUSTOM) ?: PRESET_NORMAL
    }

    fun getPresetName(context: Context): String {
        val resId =
            when (getSavedPreset(context)) {
                PRESET_POP -> R.string.soundalive_preset_pop
                PRESET_CLASSIC -> R.string.soundalive_preset_classic
                PRESET_JAZZ -> R.string.soundalive_preset_jazz
                PRESET_ROCK -> R.string.soundalive_preset_rock
                PRESET_CUSTOM -> R.string.soundalive_preset_custom
                else -> R.string.soundalive_preset_normal
            }
        return context.getString(resId)
    }

    fun applyPreset(context: Context, preset: Int): IntArray {
        val levels =
            if (preset == PRESET_CUSTOM) {
                getCustomBands(context)
            } else {
                getPresetBands(context, preset)
            }
        setAllBandLevels(levels)
        return levels
    }

    fun setBandLevel(band: Int, levelDb: Int) {
        if (band !in 0 until NUM_BANDS) return
        val clamped = levelDb.coerceIn(MIN_BAND_LEVEL_DB, MAX_BAND_LEVEL_DB).toShort()
        withSaEffect {
            it.setParameter(intArrayOf(PARAM_BAND_LEVEL, band), shortArrayOf(clamped))
        }
    }

    fun getBandLevel(band: Int): Int {
        if (band !in 0 until NUM_BANDS) return 0
        val out = shortArrayOf(0)
        val status = withSaEffect {
            it.getParameter(intArrayOf(PARAM_BAND_LEVEL, band), out)
        }
        if (status == null || status < 0) return 0
        return out[0].toInt().coerceIn(MIN_BAND_LEVEL_DB, MAX_BAND_LEVEL_DB)
    }

    fun getAllBandLevels(): IntArray = IntArray(NUM_BANDS) { band -> getBandLevel(band) }

    fun setAllBandLevels(levels: IntArray) {
        if (levels.size != NUM_BANDS) return
        // Bulk PARAM_PROPERTIES layout: short curPreset (-1 for custom), short numBands (9), short[9]
        val buf = ByteBuffer.allocate(4 + NUM_BANDS * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort((-1).toShort())
        buf.putShort(NUM_BANDS.toShort())
        for (i in 0 until NUM_BANDS) {
            buf.putShort(levels[i].coerceIn(MIN_BAND_LEVEL_DB, MAX_BAND_LEVEL_DB).toShort())
        }
        withSaEffect { it.setParameter(PARAM_PROPERTIES, buf.array()) }
    }

    fun setStrength(subParam: Int, enabled: Boolean) {
        val value: Short = if (enabled) 1 else 0
        withSaEffect {
            it.setParameter(intArrayOf(PARAM_STRENGTH, subParam), shortArrayOf(value))
        }
    }

    fun setConcertHallMode(mode: Int, masterEnabled: Boolean) {
        setStrength(STRENGTH_CONCERT_HALL, mode != CONCERT_HALL_OFF)
        if (masterEnabled) {
            applyMySpaceMode(mode)
        } else {
            withMySpaceEffect { it.enabled = false }
        }
    }

    private fun applyMySpaceMode(mode: Int) {
        when (mode) {
            CONCERT_HALL_STUDIO -> withMySpaceEffect {
                it.setParameter(MYSPACE_PARAM_PRESET, 0)
                it.enabled = true
            }
            CONCERT_HALL_HALL -> withMySpaceEffect {
                it.setParameter(MYSPACE_PARAM_PRESET, 1)
                it.enabled = true
            }
            CONCERT_HALL_CLUB -> withMySpaceEffect {
                it.setParameter(MYSPACE_PARAM_PRESET, 2)
                it.enabled = true
            }
            else -> withMySpaceEffect {
                it.enabled = false
            }
        }
    }

    fun setTemporarilyBypassed(context: Context, bypassed: Boolean) {
        if (bypassed) {
            resetEffectsToNeutral()
            withSaEffect { it.enabled = false }
            withMySpaceEffect { it.enabled = false }
        } else {
            applyPreferences(context)
        }
    }

    fun applyPreferences(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = prefs.getBoolean(PREF_ENABLE, false)
        if (enabled) {
            applySavedParameters(context, true)
        } else {
            resetEffectsToNeutral()
            withSaEffect { it.enabled = false }
            withMySpaceEffect { it.enabled = false }
        }
    }

    private fun applySavedParameters(context: Context, enabled: Boolean) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val preset = prefs.getString(PREF_PRESET, PRESET_NORMAL.toString())?.toIntOrNull()
            ?: PRESET_NORMAL
        val concertHallMode =
            prefs.getString(PREF_CONCERT_HALL, CONCERT_HALL_OFF.toString())?.toIntOrNull()
                ?: CONCERT_HALL_OFF

        applyPreset(context, preset)

        setStrength(STRENGTH_3D, prefs.getBoolean(PREF_3D, false))
        setStrength(STRENGTH_BASS, prefs.getBoolean(PREF_BASS, false))
        setStrength(STRENGTH_CLARITY, prefs.getBoolean(PREF_CLARITY, false))
        setStrength(STRENGTH_VIRTUAL, prefs.getBoolean(PREF_VIRTUAL, false))
        setStrength(STRENGTH_TUBE_AMP, prefs.getBoolean(PREF_TUBE_AMP, false))
        withSaEffect { it.enabled = enabled }
        setConcertHallMode(concertHallMode, enabled)
    }
}
