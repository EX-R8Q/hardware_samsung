/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

class HearingTestActivity : CollapsingToolbarBaseActivity() {

    private lateinit var introContainer: LinearLayout
    private lateinit var runningContainer: LinearLayout
    private lateinit var headphoneStatusText: TextView
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var stimulusText: TextView
    private lateinit var yesButton: Button
    private lateinit var noButton: Button

    private val handler = Handler(Looper.getMainLooper())
    private val tonePlayer = TonePlayer()

    // Samsung Adapt Sound 36-trial 3-step binary search state (from AdaptSound_T q3/l.java)
    private val trialOrder = IntArray(TOTAL_TRIALS)
    private val gains = IntArray(AdaptSoundCore.TOTAL_BANDS) { INITIAL_GAIN }
    private var trialIndex = 0
    private var testActive = false
    private var testCompleted = false
    private var effectsBypassed = false

    private val pendingToneRunnable = Runnable {
        if (!testActive || trialIndex >= TOTAL_TRIALS) return@Runnable
        val band = trialOrder[trialIndex]
        val isRightEar = band >= AdaptSoundCore.BANDS_PER_EAR
        val freqIndex = band % AdaptSoundCore.BANDS_PER_EAR
        val freqHz = AdaptSoundCore.BAND_FREQUENCIES_HZ[freqIndex]
        val level = gains[band]
        Log.i(
            TAG,
            "Trial ${trialIndex + 1}/$TOTAL_TRIALS: ${if (isRightEar) "RIGHT" else "LEFT"} ${freqHz}Hz level=$level",
        )
        tonePlayer.setStimulus(trialIndex, freqHz, freqIndex, isRightEar, level)
        yesButton.isEnabled = true
        noButton.isEnabled = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.adapt_sound_hearing_test_title)
        setContentView(R.layout.activity_hearing_test)

        introContainer = findViewById(R.id.hearing_test_intro)
        runningContainer = findViewById(R.id.hearing_test_running)
        headphoneStatusText = findViewById(R.id.hearing_test_headphone_status)
        progressText = findViewById(R.id.hearing_test_progress_text)
        progressBar = findViewById(R.id.hearing_test_progress_bar)
        stimulusText = findViewById(R.id.hearing_test_stimulus)
        yesButton = findViewById(R.id.hearing_test_yes)
        noButton = findViewById(R.id.hearing_test_no)

        progressBar.max = TOTAL_TRIALS

        findViewById<Button>(R.id.hearing_test_start).setOnClickListener {
            startTest()
        }
        yesButton.setOnClickListener {
            recordAnswer(heard = true)
        }
        noButton.setOnClickListener {
            recordAnswer(heard = false)
        }
        findViewById<Button>(R.id.hearing_test_cancel).setOnClickListener {
            finish()
        }

        updateHeadphoneStatus()
    }

    override fun onResume() {
        super.onResume()
        updateHeadphoneStatus()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(pendingToneRunnable)
        tonePlayer.stop()
        if (testActive && !testCompleted) {
            testActive = false
            restoreBypassedEffects(restoreAdaptSound = true)
            introContainer.visibility = View.VISIBLE
            runningContainer.visibility = View.GONE
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(pendingToneRunnable)
        tonePlayer.stop()
        restoreBypassedEffects(restoreAdaptSound = !testCompleted)
        super.onDestroy()
    }

    private fun updateHeadphoneStatus() {
        val connected = AdaptSoundCore.isHeadphoneConnected(this)
        headphoneStatusText.setText(
            if (connected) {
                R.string.adapt_sound_headphones_connected
            } else {
                R.string.adapt_sound_headphones_not_connected
            }
        )
    }

    private fun startTest() {
        if (!AdaptSoundCore.isHeadphoneConnected(this)) {
            Toast.makeText(
                this,
                R.string.adapt_sound_connect_headphones_toast,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }

        // Build 3 rounds x 12 bands = 36 trials, shuffled securely
        for (i in 0 until AdaptSoundCore.TOTAL_BANDS) {
            trialOrder[i] = i
            trialOrder[i + AdaptSoundCore.TOTAL_BANDS] = i
            trialOrder[i + AdaptSoundCore.TOTAL_BANDS * 2] = i
        }
        val random = SecureRandom()
        for (i in 0 until TOTAL_TRIALS) {
            val swapIdx = random.nextInt(TOTAL_TRIALS)
            val tmp = trialOrder[i]
            trialOrder[i] = trialOrder[swapIdx]
            trialOrder[swapIdx] = tmp
        }

        gains.fill(INITIAL_GAIN)
        trialIndex = 0
        testActive = true
        testCompleted = false

        // Bypass all session-0 post-processing (Adapt Sound, Dolby Atmos virtualizer,
        // SoundAlive EQ/3D/Concert Hall) so L/R channels stay strictly isolated and flat.
        bypassAllEffects()
        tonePlayer.open()

        introContainer.visibility = View.GONE
        runningContainer.visibility = View.VISIBLE
        presentCurrentTrial()
    }

    private fun bypassAllEffects() {
        if (effectsBypassed) return
        effectsBypassed = true
        AdaptSoundCore.setTemporarilyBypassed(this, true)
        DolbyCore.setTemporarilyBypassed(this, true)
        SoundAliveCore.setTemporarilyBypassed(this, true)
    }

    private fun restoreBypassedEffects(restoreAdaptSound: Boolean) {
        if (!effectsBypassed) return
        effectsBypassed = false
        DolbyCore.setTemporarilyBypassed(this, false)
        SoundAliveCore.setTemporarilyBypassed(this, false)
        if (restoreAdaptSound) {
            AdaptSoundCore.setTemporarilyBypassed(this, false)
        }
    }

    private fun presentCurrentTrial() {
        handler.removeCallbacks(pendingToneRunnable)
        tonePlayer.clearStimulus()

        if (trialIndex >= TOTAL_TRIALS) {
            completeTest()
            return
        }

        val band = trialOrder[trialIndex]
        val isRightEar = band >= AdaptSoundCore.BANDS_PER_EAR
        val freqIndex = band % AdaptSoundCore.BANDS_PER_EAR
        val earLabel =
            getString(
                if (isRightEar) R.string.adapt_sound_ear_right else R.string.adapt_sound_ear_left
            )
        val freqLabel = getString(FREQ_LABEL_RES[freqIndex])

        val step = trialIndex + 1
        val percent = (trialIndex * 100) / TOTAL_TRIALS
        progressText.text = getString(R.string.adapt_sound_test_progress, step, TOTAL_TRIALS, percent)
        progressBar.progress = trialIndex
        stimulusText.text = getString(R.string.adapt_sound_test_stimulus, earLabel, freqLabel)

        yesButton.isEnabled = false
        noButton.isEnabled = false
        handler.postDelayed(pendingToneRunnable, INTER_TRIAL_DELAY_MS)
    }

    private fun recordAnswer(heard: Boolean) {
        if (!testActive || trialIndex >= TOTAL_TRIALS) return
        val band = trialOrder[trialIndex]
        gains[band] = nextGain(gains[band], heard)
        trialIndex++
        presentCurrentTrial()
    }

    private fun completeTest() {
        testActive = false
        testCompleted = true
        tonePlayer.stop()

        AdaptSoundCore.applyCustomTestResult(this, gains)
        restoreBypassedEffects(restoreAdaptSound = false)
        Toast.makeText(this, R.string.adapt_sound_test_complete, Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        finish()
    }

    private fun nextGain(current: Int, heard: Boolean): Int =
        when (current) {
            20 -> if (heard) 10 else 30
            10 -> if (heard) 5 else 15
            30 -> if (heard) 25 else 35
            5 -> if (heard) 5 else 10
            15 -> if (heard) 15 else 20
            25 -> if (heard) 25 else 30
            35 -> if (heard) 35 else 40
            else -> AdaptSoundCore.sanitizeGain(current)
        }

    private class TonePlayer {
        private data class Stimulus(
            val id: Int,
            val freqHz: Int,
            val freqIndex: Int,
            val isRightEar: Boolean,
            val level: Int,
        )

        private val trackLock = Any()
        private var sessionToken: AtomicBoolean? = null
        private var track: AudioTrack? = null
        private var worker: Thread? = null

        @Volatile
        private var currentStimulus: Stimulus? = null

        fun open() {
            stop()
            val token = AtomicBoolean(true)
            sessionToken = token
            currentStimulus = null
            val thread =
                Thread({
                    playLoop(token)
                }, "AdaptSoundTonePlayer")
            worker = thread
            thread.start()
        }

        fun setStimulus(id: Int, freqHz: Int, freqIndex: Int, isRightEar: Boolean, level: Int) {
            currentStimulus = Stimulus(id, freqHz, freqIndex, isRightEar, level)
        }

        fun clearStimulus() {
            currentStimulus = null
        }

        fun stop() {
            currentStimulus = null
            sessionToken?.set(false)
            sessionToken = null
            synchronized(trackLock) {
                track?.let { t ->
                    runCatching {
                        t.pause()
                        t.flush()
                        t.stop()
                    }
                }
            }
            worker?.let { t ->
                runCatching { t.join(500) }
            }
            worker = null
        }

        private fun buildCycleBuffer(stim: Stimulus): FloatArray {
            val sampleRate = SAMPLE_RATE_HZ
            val toneFrames = (sampleRate * TONE_DURATION_MS) / 1000
            val rampFrames = (sampleRate * RAMP_DURATION_MS) / 1000
            val silenceFrames = (sampleRate * SILENCE_DURATION_MS) / 1000
            val cycleFrames = toneFrames + silenceFrames

            // Calibrated amplitude in dBFS: level 5 -> -54 dBFS up to level 40 -> -12 dBFS
            // with gentle ISO 226 RETSPL compensation for low and high frequency bands.
            val baseDb = -54.0 + ((stim.level - AdaptSoundCore.MIN_GAIN) * 42.0) / 35.0
            val compDb = RETSPL_OFFSET_DB.getOrElse(stim.freqIndex) { 0.0 }
            val totalDb = (baseDb + compDb).coerceAtMost(-6.0)
            val amplitude = 10.0.pow(totalDb / 20.0)

            val cycleBuffer = FloatArray(cycleFrames * 2)
            val angularStep = (2.0 * PI * stim.freqHz) / sampleRate
            for (i in 0 until toneFrames) {
                val env =
                    when {
                        i < rampFrames -> 0.5 * (1.0 - cos(PI * i / rampFrames))
                        i >= toneFrames - rampFrames -> {
                            val rem = toneFrames - 1 - i
                            0.5 * (1.0 - cos(PI * rem / rampFrames))
                        }
                        else -> 1.0
                    }
                val sample = (sin(angularStep * i) * amplitude * env).toFloat()
                if (stim.isRightEar) {
                    cycleBuffer[i * 2] = 0f
                    cycleBuffer[i * 2 + 1] = sample
                } else {
                    cycleBuffer[i * 2] = sample
                    cycleBuffer[i * 2 + 1] = 0f
                }
            }
            return cycleBuffer
        }

        private fun playLoop(token: AtomicBoolean) {
            val sampleRate = SAMPLE_RATE_HZ
            val minBufBytes =
                AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                )
            val bufferBytes = maxOf(minBufBytes, CHUNK_FRAMES * 2 * 4)

            val audioTrack =
                runCatching {
                    AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .build()
                        )
                        .setBufferSizeInBytes(bufferBytes)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                        .build()
                }.getOrNull() ?: return

            synchronized(trackLock) {
                if (!token.get()) {
                    runCatching { audioTrack.release() }
                    return
                }
                track = audioTrack
            }

            try {
                audioTrack.play()
                val chunkSamples = CHUNK_FRAMES * 2
                val silenceChunk = FloatArray(chunkSamples)
                val outChunk = FloatArray(chunkSamples)
                var activeId = -1
                var cycleBuffer = FloatArray(0)
                var offset = 0

                while (token.get()) {
                    val stim = currentStimulus
                    if (stim == null) {
                        activeId = -1
                        offset = 0
                        val written =
                            audioTrack.write(silenceChunk, 0, chunkSamples, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        continue
                    }

                    if (stim.id != activeId) {
                        cycleBuffer = buildCycleBuffer(stim)
                        activeId = stim.id
                        offset = 0
                    }

                    var filled = 0
                    while (filled < chunkSamples) {
                        val copy = minOf(chunkSamples - filled, cycleBuffer.size - offset)
                        System.arraycopy(cycleBuffer, offset, outChunk, filled, copy)
                        filled += copy
                        offset += copy
                        if (offset >= cycleBuffer.size) {
                            offset = 0
                        }
                    }

                    val written =
                        audioTrack.write(outChunk, 0, chunkSamples, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                }
            } finally {
                synchronized(trackLock) {
                    if (track === audioTrack) {
                        track = null
                    }
                }
                runCatching {
                    audioTrack.stop()
                    audioTrack.release()
                }
            }
        }

        companion object {
            private const val SAMPLE_RATE_HZ = 48000
            private const val TONE_DURATION_MS = 300
            private const val RAMP_DURATION_MS = 25
            private const val SILENCE_DURATION_MS = 250
            private const val CHUNK_FRAMES = 512
            private val RETSPL_OFFSET_DB = doubleArrayOf(6.0, 3.0, 0.0, 0.0, 0.0, 4.0)
        }
    }

    companion object {
        private const val TAG = "HearingTestActivity"
        private const val TOTAL_TRIALS = AdaptSoundCore.TOTAL_BANDS * 3
        private const val INITIAL_GAIN = 20
        private const val INTER_TRIAL_DELAY_MS = 180L

        private val FREQ_LABEL_RES =
            intArrayOf(
                R.string.soundalive_band_250hz,
                R.string.soundalive_band_500hz,
                R.string.soundalive_band_1khz,
                R.string.soundalive_band_2khz,
                R.string.soundalive_band_4khz,
                R.string.soundalive_band_8khz,
            )
    }
}
