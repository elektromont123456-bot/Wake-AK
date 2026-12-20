package com.ruslan.voicecontrol

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class VoiceprintVerifier(private val context: Context) {

    private val sampleRate = 16000
    private val profileFile = File(context.filesDir, "owner_voiceprint.vec")

    fun hasOwnerProfile(): Boolean = profileFile.exists()

    fun enrollOwnerVoice(durationMs: Long = 2500L, onStatus: (String) -> Unit): Boolean {
        val pcm = recordPcm(durationMs) ?: return false
        val vector = extractFeatures(pcm)
        if (vector.all { it == 0f }) {
            onStatus("Сигнал слишком тихий, повторите запись")
            return false
        }
        profileFile.writeText(vector.joinToString(","))
        onStatus("Эталон голоса владельца сохранён")
        return true
    }

    fun verifyCurrentSpeaker(threshold: Float = 0.78f): Pair<Boolean, Float> {
        if (!profileFile.exists()) return true to 1.0f // Если профиль ещё не задан, не блокируем
        val saved = profileFile.readText()
            .split(",")
            .mapNotNull { it.toFloatOrNull() }
            .toFloatArray()
        if (saved.isEmpty()) return true to 1.0f

        val pcm = recordPcm(1200L) ?: return false to 0f
        val current = extractFeatures(pcm)
        val score = cosineSimilarity(saved, current)
        return (score >= threshold) to score
    }

    private fun recordPcm(durationMs: Long): ShortArray? {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return null
        }

        val totalSamples = (sampleRate * durationMs / 1000L).toInt()
        val buffer = ShortArray(totalSamples)
        var offset = 0

        try {
            recorder.startRecording()
            while (offset < totalSamples) {
                val read = recorder.read(buffer, offset, totalSamples - offset)
                if (read <= 0) break
                offset += read
            }
        } catch (_: SecurityException) {
            return null
        } finally {
            try { recorder.stop() } catch (_: Exception) {}
            recorder.release()
        }
        return if (offset > 0) buffer.copyOf(offset) else null
    }

    private fun extractFeatures(samples: ShortArray): FloatArray {
        val frames = 16
        val frameSize = (samples.size / frames).coerceAtLeast(1)
        val features = FloatArray(frames * 2)

        for (i in 0 until frames) {
            val start = i * frameSize
            val end = minOf(samples.size, start + frameSize)
            var energy = 0.0
            var zcr = 0
            var prev = 0
            for (j in start until end) {
                val v = samples[j].toInt()
                energy += (v * v).toDouble()
                if (j > start && ((v >= 0 && prev < 0) || (v < 0 && prev >= 0))) zcr++
                prev = v
            }
            val len = (end - start).coerceAtLeast(1)
            features[i * 2] = sqrt(energy / len).toFloat() / 32768f
            features[i * 2 + 1] = zcr.toFloat() / len
        }
        return features
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until n) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0.0) 0f else (dot / denom).toFloat()
    }
}
