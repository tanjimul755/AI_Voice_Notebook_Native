package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.example.R
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/**
 * Manages tactile and acoustic feedback for voice recording interactions,
 * bottom tab navigation, and spread-out drag targets (Discard, Lock, Pause).
 *
 * Uses the bundled WhatsApp Voice Note Start MP3 for recording start and
 * synthesized zero-latency PCM sound cues for secondary actions.
 */
open class SoundEffectsManager(private val context: Context) {

    private val executor = Executors.newSingleThreadExecutor()

    private val sonificationAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }

    @Volatile
    private var startSoundId: Int = 0

    @Volatile
    private var startSoundLoaded: Boolean = false

    @Volatile
    private var reminderSoundId: Int = 0

    @Volatile
    private var reminderSoundLoaded: Boolean = false

    private val soundPool: SoundPool? = try {
        SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(sonificationAttributes)
            .build()
            .apply {
                setOnLoadCompleteListener { _, sampleId, status ->
                    if (status == 0) {
                        when (sampleId) {
                            startSoundId -> startSoundLoaded = true
                            reminderSoundId -> reminderSoundLoaded = true
                        }
                    }
                }
                startSoundId = load(context, R.raw.whatsapp_voice_note_start, 1)
                reminderSoundId = load(context, R.raw.reminder_detected, 1)
            }
    } catch (e: Exception) {
        Log.d("SoundEffectsManager", "SoundPool unavailable: ${e.message}")
        null
    }

    private val vibrator: Vibrator? by lazy {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (e: Exception) {
            null
        }
    }

    // Pre-synthesized PCM buffers for zero-latency playback
    private val startPcmData: ShortArray by lazy {
        synthesizeDualTone(freq1 = 580.0, durationMs1 = 50, freq2 = 920.0, durationMs2 = 65)
    }

    private val stopPcmData: ShortArray by lazy {
        synthesizeHarmonicDualTone(freq1 = 740.0, durationMs1 = 45, freq2 = 1175.0, durationMs2 = 85)
    }

    private val cancelPcmData: ShortArray by lazy {
        synthesizeSlideTone(startFreq = 780.0, endFreq = 310.0, durationMs = 95)
    }

    private val lockPcmData: ShortArray by lazy {
        synthesizeHarmonicDualTone(freq1 = 1046.5, durationMs1 = 35, freq2 = 1396.9, durationMs2 = 65)
    }

    private val pausePcmData: ShortArray by lazy {
        synthesizeDualTone(freq1 = 880.0, durationMs1 = 42, freq2 = 622.25, durationMs2 = 58)
    }

    private val resumePcmData: ShortArray by lazy {
        synthesizeDualTone(freq1 = 622.25, durationMs1 = 42, freq2 = 880.0, durationMs2 = 58)
    }

    private val hoverTickPcmData: ShortArray by lazy {
        synthesizePurePop(freq = 1280.0, durationMs = 16, amplitudeScale = 0.55)
    }

    private val tabSelectPcmData: ShortArray by lazy {
        synthesizePurePop(freq = 920.0, durationMs = 12, amplitudeScale = 0.35)
    }

    private val reminderDetectedPcmData: ShortArray by lazy {
        synthesizeReminderChime()
    }

    /**
     * Plays the bundled WhatsApp voice note start sound effect and a stronger, longer
     * tactile haptic pulse.
     */
    fun playStartSound() {
        vibrateWaveform(
            timings = longArrayOf(0, 100, 25, 50),
            amplitudes = intArrayOf(0, 255, 0, 220)
        )
        try {
            val pool = soundPool
            if (pool != null && startSoundLoaded && startSoundId != 0) {
                val streamId = pool.play(startSoundId, 1.0f, 1.0f, 1, 0, 1.0f)
                if (streamId != 0) return
            }
        } catch (_: Exception) {
            // Fall through to MediaPlayer / synthesized fallback
        }
        try {
            executor.execute {
                if (!playRawSoundWithMediaPlayer(R.raw.whatsapp_voice_note_start)) {
                    playPcmBuffer(startPcmData)
                }
            }
        } catch (_: Exception) {
            // Ignore executor errors during teardown
        }
    }

    private fun playRawSoundWithMediaPlayer(@androidx.annotation.RawRes resId: Int): Boolean {
        return try {
            val afd = context.resources.openRawResourceFd(resId) ?: return false
            val mp = MediaPlayer()
            mp.setAudioAttributes(sonificationAttributes)
            afd.use { descriptor ->
                mp.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.length)
            }
            mp.setVolume(1.0f, 1.0f)
            mp.setOnCompletionListener { player ->
                try {
                    player.release()
                } catch (_: Exception) {}
            }
            mp.setOnErrorListener { player, _, _ ->
                try {
                    player.release()
                } catch (_: Exception) {}
                true
            }
            mp.prepare()
            mp.start()
            true
        } catch (e: Exception) {
            Log.d("SoundEffectsManager", "Raw sound MediaPlayer fallback triggered: ${e.message}")
            false
        }
    }

    /**
     * Plays the voice note saved confirmation sound cue (cheerful harmonic pop chime)
     * paired with a crisp double-tap confirmation vibration.
     */
    fun playStopSound() {
        vibrateWaveform(
            timings = longArrayOf(0, 22, 40, 32),
            amplitudes = intArrayOf(0, 120, 0, 185)
        )
        enqueueSound(stopPcmData)
    }

    /**
     * Plays the discard/cancel sound cue (descending whoosh tone) and gentle buzz.
     */
    fun playCancelSound() {
        vibrateWaveform(
            timings = longArrayOf(0, 28, 30, 18),
            amplitudes = intArrayOf(0, 110, 0, 70)
        )
        enqueueSound(cancelPcmData)
    }

    /**
     * Plays a crisp mechanical-digital padlock click-chime + distinct double-tick haptic
     * when dragging onto Lock Recording.
     */
    fun playLockSound() {
        vibrateWaveform(
            timings = longArrayOf(0, 18, 35, 30),
            amplitudes = intArrayOf(0, 145, 0, 200)
        )
        enqueueSound(lockPcmData)
    }

    /**
     * Plays a smooth descending double-tone + soft double-pulse haptic when pausing.
     */
    fun playPauseSound() {
        vibrateWaveform(
            timings = longArrayOf(0, 18, 32, 18),
            amplitudes = intArrayOf(0, 110, 0, 90)
        )
        enqueueSound(pausePcmData)
    }

    /**
     * Plays a smooth ascending double-tone + crisp single pulse when resuming recording.
     */
    fun playResumeSound() {
        vibrateOneShot(durationMs = 28, amplitude = 135)
        enqueueSound(resumePcmData)
    }

    /**
     * Plays a subtle glassy micro-tick and light detent haptic when the user drags onto
     * one of the spread action targets (Discard / Lock / Pause).
     */
    fun playHoverTick() {
        vibrateOneShot(durationMs = 15, amplitude = 85)
        enqueueSound(hoverTickPcmData)
    }

    /**
     * Plays an ultra-subtle tactile pop and featherlight tap when switching bottom tabs.
     */
    fun playTabSelectSound() {
        vibrateOneShot(durationMs = 10, amplitude = 55)
        enqueueSound(tabSelectPcmData)
    }

    /**
     * Plays a crystal-clear ascending chime paired with a distinct double-pulse haptic vibration
     * when a reminder intent is detected in a transcribed voice note.
     */
    open fun playReminderDetectedSound() {
        vibrateWaveform(
            timings = longArrayOf(0, 45, 55, 75),
            amplitudes = intArrayOf(0, 185, 0, 255)
        )
        try {
            val pool = soundPool
            if (pool != null && reminderSoundLoaded && reminderSoundId != 0) {
                val streamId = pool.play(reminderSoundId, 1.0f, 1.0f, 1, 0, 1.0f)
                if (streamId != 0) return
            }
        } catch (_: Exception) {
            // Fall through to MediaPlayer / synthesized fallback
        }
        try {
            executor.execute {
                if (!playRawSoundWithMediaPlayer(R.raw.reminder_detected)) {
                    playPcmBuffer(reminderDetectedPcmData)
                }
            }
        } catch (_: Exception) {
            // Ignore executor errors during teardown
        }
    }

    private fun enqueueSound(pcmData: ShortArray) {
        try {
            executor.execute {
                playPcmBuffer(pcmData)
            }
        } catch (_: Exception) {
            // Ignore executor errors during teardown
        }
    }

    private fun vibrateOneShot(durationMs: Long, amplitude: Int = 100) {
        try {
            val v = vibrator ?: return
            if (!v.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val clampedAmp = amplitude.coerceIn(1, 255)
                val effect = VibrationEffect.createOneShot(durationMs, clampedAmp)
                v.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(durationMs)
            }
        } catch (_: Exception) {
            // Ignore vibration failures if permission or hardware is unavailable
        }
    }

    private fun vibrateWaveform(timings: LongArray, amplitudes: IntArray) {
        try {
            val v = vibrator ?: return
            if (!v.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = VibrationEffect.createWaveform(timings, amplitudes, -1)
                v.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(timings, -1)
            }
        } catch (_: Exception) {
            // Fallback silently
        }
    }

    private fun playPcmBuffer(pcmData: ShortArray) {
        var track: AudioTrack? = null
        try {
            val bufferSize = maxOf(
                pcmData.size * 2,
                AudioTrack.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)
            )

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            track = AudioTrack.Builder()
                .setAudioAttributes(sonificationAttributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            track.play()
            track.write(pcmData, 0, pcmData.size)

            val playTimeMs = (pcmData.size.toDouble() / SAMPLE_RATE * 1000).toLong() + 140
            Thread.sleep(playTimeMs)
        } catch (e: Exception) {
            Log.d("SoundEffectsManager", "Sonification playback skipped: ${e.message}")
        } finally {
            try {
                track?.stop()
                track?.release()
            } catch (_: Exception) {
                // Ignore cleanup errors
            }
        }
    }

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val MAX_AMPLITUDE = 21000.0

        private fun synthesizeDualTone(
            freq1: Double,
            durationMs1: Int,
            freq2: Double,
            durationMs2: Int
        ): ShortArray {
            val totalMs = durationMs1 + durationMs2
            val totalSamples = (SAMPLE_RATE * totalMs / 1000.0).toInt()
            val samplesPart1 = (SAMPLE_RATE * durationMs1 / 1000.0).toInt()
            val result = ShortArray(totalSamples)

            for (i in 0 until samplesPart1) {
                val t = i.toDouble() / SAMPLE_RATE
                val envelope = envelope(i, samplesPart1)
                val sampleVal = (sin(2.0 * PI * freq1 * t) * MAX_AMPLITUDE * envelope).toInt()
                result[i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            val samplesPart2 = totalSamples - samplesPart1
            for (i in 0 until samplesPart2) {
                val t = i.toDouble() / SAMPLE_RATE
                val envelope = envelope(i, samplesPart2)
                val sampleVal = (sin(2.0 * PI * freq2 * t) * MAX_AMPLITUDE * envelope).toInt()
                result[samplesPart1 + i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            return result
        }

        private fun synthesizeHarmonicDualTone(
            freq1: Double,
            durationMs1: Int,
            freq2: Double,
            durationMs2: Int
        ): ShortArray {
            val totalMs = durationMs1 + durationMs2
            val totalSamples = (SAMPLE_RATE * totalMs / 1000.0).toInt()
            val samplesPart1 = (SAMPLE_RATE * durationMs1 / 1000.0).toInt()
            val result = ShortArray(totalSamples)

            for (i in 0 until samplesPart1) {
                val t = i.toDouble() / SAMPLE_RATE
                val env = envelope(i, samplesPart1)
                val wave = 0.8 * sin(2.0 * PI * freq1 * t) + 0.2 * sin(2.0 * PI * freq1 * 2.0 * t)
                result[i] = (wave * MAX_AMPLITUDE * env).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            val samplesPart2 = totalSamples - samplesPart1
            for (i in 0 until samplesPart2) {
                val t = i.toDouble() / SAMPLE_RATE
                val env = envelope(i, samplesPart2)
                val wave = 0.8 * sin(2.0 * PI * freq2 * t) + 0.2 * sin(2.0 * PI * freq2 * 2.0 * t)
                result[samplesPart1 + i] = (wave * MAX_AMPLITUDE * env).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            return result
        }

        private fun synthesizeSlideTone(
            startFreq: Double,
            endFreq: Double,
            durationMs: Int
        ): ShortArray {
            val totalSamples = (SAMPLE_RATE * durationMs / 1000.0).toInt()
            val result = ShortArray(totalSamples)

            var phase = 0.0
            for (i in 0 until totalSamples) {
                val progress = i.toDouble() / totalSamples
                val currentFreq = startFreq + (endFreq - startFreq) * progress
                val phaseIncrement = 2.0 * PI * currentFreq / SAMPLE_RATE
                phase += phaseIncrement

                val envelope = envelope(i, totalSamples)
                val sampleVal = (sin(phase) * (MAX_AMPLITUDE * 0.8) * envelope).toInt()
                result[i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            return result
        }

        private fun synthesizePurePop(
            freq: Double,
            durationMs: Int,
            amplitudeScale: Double
        ): ShortArray {
            val totalSamples = (SAMPLE_RATE * durationMs / 1000.0).toInt().coerceAtLeast(1)
            val result = ShortArray(totalSamples)

            for (i in 0 until totalSamples) {
                val t = i.toDouble() / SAMPLE_RATE
                val progress = i.toDouble() / totalSamples
                val decay = (1.0 - progress) * (1.0 - progress)
                val attack = if (i < totalSamples * 0.1) i / (totalSamples * 0.1) else 1.0
                val sampleVal = (sin(2.0 * PI * freq * t) * MAX_AMPLITUDE * amplitudeScale * attack * decay).toInt()
                result[i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            return result
        }

        private fun synthesizeReminderChime(): ShortArray {
            val totalSamples = (SAMPLE_RATE * 0.68).toInt()
            val mix = DoubleArray(totalSamples)
            val notes = listOf(
                Triple(0.000, 880.00, 0.36 to 5.8),   // A5
                Triple(0.095, 1108.73, 0.40 to 5.2),  // C#6
                Triple(0.190, 1318.51, 0.56 to 4.2)   // E6
            )
            for ((startSec, freq, gainAndDecay) in notes) {
                val (gain, decayRate) = gainAndDecay
                val startIdx = (startSec * SAMPLE_RATE).toInt()
                for (i in startIdx until totalSamples) {
                    val t = (i - startIdx).toDouble() / SAMPLE_RATE
                    val attack = (t / 0.004).coerceAtMost(1.0)
                    val env1 = attack * kotlin.math.exp(-decayRate * t)
                    val env2 = attack * kotlin.math.exp(-(decayRate * 1.6) * t)
                    val env3 = attack * kotlin.math.exp(-(decayRate * 2.5) * t)
                    val sample = 0.72 * sin(2.0 * PI * freq * t) * env1 +
                        0.22 * sin(2.0 * PI * freq * 2.0 * t) * env2 +
                        0.06 * sin(2.0 * PI * freq * 3.0 * t) * env3
                    mix[i] += sample * gain
                }
            }
            val fadeSamples = (0.025 * SAMPLE_RATE).toInt().coerceAtLeast(1)
            for (k in 0 until fadeSamples) {
                val idx = totalSamples - 1 - k
                mix[idx] *= k.toDouble() / fadeSamples
            }
            val peak = mix.maxOfOrNull { kotlin.math.abs(it) }?.takeIf { it > 0.0 } ?: 1.0
            val scale = 29500.0 / peak
            return ShortArray(totalSamples) { i ->
                (mix[i] * scale).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        private fun envelope(index: Int, total: Int): Double {
            val fadeSamples = (total * 0.15).toInt().coerceAtLeast(1)
            return when {
                index < fadeSamples -> index.toDouble() / fadeSamples
                index > total - fadeSamples -> (total - index).toDouble() / fadeSamples
                else -> 1.0
            }
        }
    }
}
