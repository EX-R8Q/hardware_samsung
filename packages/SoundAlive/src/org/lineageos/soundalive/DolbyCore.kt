/*
 * SPDX-FileCopyrightText: 2022-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.content.Context
import android.media.audiofx.AudioEffect
import android.util.Log
import androidx.preference.PreferenceManager
import java.util.UUID

object DolbyCore {
    private const val TAG = "DolbyCore"

    private const val EFFECT_PARAM_PROFILE = 0
    private const val EFFECT_PARAM_EFF_ENAB = 19

    private val EFFECT_TYPE_DAP = UUID.fromString("46d279d9-9be7-453d-9d7c-ef937f675587")

    const val PROFILE_AUTO = 0
    const val PROFILE_MOVIE = 1
    const val PROFILE_MUSIC = 2
    const val PROFILE_VOICE = 3
    const val PROFILE_GAME = 4
    const val PROFILE_OFF = 5
    const val PROFILE_GAME_1 = 6
    const val PROFILE_GAME_2 = 7
    const val PROFILE_SPATIAL_AUDIO = 8

    const val PREF_DOLBY_ENABLE = "dolby_enable"
    const val PREF_DOLBY_PROFILE = "dolby_profile"

    private val lock = Any()
    private var dapEffect: AudioEffect? = null

    private fun getOrCreateDapEffect(): AudioEffect? {
        dapEffect?.let { return it }
        return runCatching {
            AudioEffect(EFFECT_TYPE_DAP, AudioEffect.EFFECT_TYPE_NULL, 0, 0)
        }.onFailure { e ->
            Log.e(TAG, "Failed to create Dolby Atmos AudioEffect", e)
        }.getOrNull().also { dapEffect = it }
    }

    private fun <T> withDapEffect(block: (AudioEffect) -> T): T? = synchronized(lock) {
        val effect = getOrCreateDapEffect() ?: return null
        return runCatching { block(effect) }.getOrElse { e ->
            Log.w(TAG, "Dolby Atmos AudioEffect call failed, recreating handle", e)
            runCatching { effect.release() }
            dapEffect = null
            val retry = getOrCreateDapEffect() ?: return null
            runCatching { block(retry) }.onFailure { err ->
                Log.e(TAG, "Dolby Atmos AudioEffect retry failed", err)
            }.getOrNull()
        }
    }

    fun isAvailable(): Boolean = synchronized(lock) { getOrCreateDapEffect() != null }

    fun isEnabled(): Boolean = withDapEffect { it.enabled } ?: false

    fun getProfile(): Int {
        val out = intArrayOf(PROFILE_AUTO)
        val status = withDapEffect { it.getParameter(EFFECT_PARAM_PROFILE, out) }
        if (status == null || status < 0) return PROFILE_AUTO
        return out[0].coerceIn(PROFILE_AUTO, PROFILE_SPATIAL_AUDIO)
    }

    fun getProfileName(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val profile =
            prefs.getString(PREF_DOLBY_PROFILE, PROFILE_AUTO.toString())?.toIntOrNull()
                ?: getProfile()
        val resId =
            when (profile) {
                PROFILE_AUTO -> R.string.dolby_profile_auto
                PROFILE_MOVIE -> R.string.dolby_profile_movie
                PROFILE_MUSIC -> R.string.dolby_profile_music
                PROFILE_VOICE -> R.string.dolby_profile_voice
                PROFILE_GAME -> R.string.dolby_profile_game
                PROFILE_OFF -> R.string.dolby_profile_off
                PROFILE_GAME_1 -> R.string.dolby_profile_game_1
                PROFILE_GAME_2 -> R.string.dolby_profile_game_2
                PROFILE_SPATIAL_AUDIO -> R.string.dolby_profile_spatial_audio
                else -> R.string.dolby_profile_auto
            }
        return context.getString(resId)
    }

    fun setProfile(profile: Int) {
        val clamped = profile.coerceIn(PROFILE_AUTO, PROFILE_SPATIAL_AUDIO)
        withDapEffect {
            it.setParameter(EFFECT_PARAM_EFF_ENAB, 1)
            it.setParameter(EFFECT_PARAM_PROFILE, clamped)
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val profile =
                prefs.getString(PREF_DOLBY_PROFILE, PROFILE_AUTO.toString())?.toIntOrNull()
                    ?: PROFILE_AUTO
            setProfile(profile)
            withDapEffect { it.enabled = true }
        } else {
            withDapEffect {
                it.setParameter(EFFECT_PARAM_EFF_ENAB, 0)
                it.enabled = false
            }
        }
    }

    fun setTemporarilyBypassed(context: Context, bypassed: Boolean) {
        if (bypassed) {
            withDapEffect {
                it.setParameter(EFFECT_PARAM_EFF_ENAB, 0)
                it.enabled = false
            }
        } else {
            applyPreferences(context)
        }
    }

    fun applyPreferences(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = prefs.getBoolean(PREF_DOLBY_ENABLE, false)
        setEnabled(context, enabled)
    }
}
