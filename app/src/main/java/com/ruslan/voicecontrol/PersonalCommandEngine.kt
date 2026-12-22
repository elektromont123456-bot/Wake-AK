package com.ruslan.voicecontrol

import org.json.JSONArray
import kotlin.math.*

object PersonalCommandEngine {
    private const val FRAME = 400
    private const val HOP = 160
    private const val BANDS = 20
    private const val COEFFS = 13
    private val window = DoubleArray(FRAME) { n -> 0.54 - 0.46 * cos(2.0 * PI * n / (FRAME - 1)) }
    private val cosTable = Array(FRAME / 2 + 1) { k -> DoubleArray(FRAME) { n -> cos(2.0 * PI * k * n / FRAME) } }
    private val sinTable = Array(FRAME / 2 + 1) { k -> DoubleArray(FRAME) { n -> sin(2.0 * PI * k * n / FRAME) } }

    fun extract(samples: FloatArray): List<FloatArray> {
        if (samples.size < FRAME) return emptyList()
        val result = ArrayList<FloatArray>()
        var start = 0
        while (start + FRAME <= samples.size) {
            var energy = 0.0
            for (i in 0 until FRAME) energy += samples[start + i] * samples[start + i]
            if (energy / FRAME > 0.000012) {
                val spectrum = DoubleArray(FRAME / 2 + 1)
                for (k in spectrum.indices) {
                    var re = 0.0; var im = 0.0
                    for (n in 0 until FRAME) {
                        val v = samples[start + n] * window[n]
                        re += v * cosTable[k][n]; im -= v * sinTable[k][n]
                    }
                    spectrum[k] = re * re + im * im
                }
                val bands = DoubleArray(BANDS)
                for (b in 0 until BANDS) {
                    val lo = 1 + b * (spectrum.size - 2) / BANDS
                    val hi = (1 + (b + 1) * (spectrum.size - 2) / BANDS).coerceAtLeast(lo + 1)
                    var sum = 0.0
                    for (k in lo until hi.coerceAtMost(spectrum.size)) sum += spectrum[k]
                    bands[b] = ln(sum / (hi - lo).coerceAtLeast(1) + 1e-10)
                }
                val cep = FloatArray(COEFFS)
                for (c in 1..COEFFS) {
                    var v = 0.0
                    for (b in 0 until BANDS) v += bands[b] * cos(PI * c * (b + 0.5) / BANDS)
                    cep[c - 1] = v.toFloat()
                }
                val norm = sqrt(cep.sumOf { it.toDouble() * it })
                if (norm > 1e-8) for (i in cep.indices) cep[i] = (cep[i] / norm).toFloat().coerceIn(-1f, 1f)
                result.add(cep)
            }
            start += HOP
        }
        return result
    }

    fun encode(frames: List<FloatArray>): String {
        val outer = JSONArray()
        frames.forEach { frame ->
            val row = JSONArray()
            frame.forEach { row.put(it.toDouble()) }
            outer.put(row)
        }
        return outer.toString()
    }

    fun decode(value: String): List<FloatArray> {
        val outer = JSONArray(value)
        return (0 until outer.length()).map { i ->
            val row = outer.getJSONArray(i)
            FloatArray(row.length()) { j -> row.getDouble(j).toFloat() }
        }
    }

    fun bestMatch(input: List<FloatArray>, commandsJson: String): String? {
        if (input.size < 5) return null
        val commands = try { JSONArray(commandsJson) } catch (_: Exception) { return null }
        var bestPhrase: String? = null
        var best = Double.MAX_VALUE
        for (i in 0 until commands.length()) {
            val item = commands.optJSONObject(i) ?: continue
            val phrase = item.optString("phrase").trim()
            val variants = item.optJSONArray("variants") ?: continue
            for (j in 0 until variants.length()) {
                val template = try { decode(variants.getString(j)) } catch (_: Exception) { emptyList() }
                if (template.size < 5) continue
                val score = dtw(input, template)
                if (score < best) { best = score; bestPhrase = phrase }
            }
        }
        return if (best <= 0.34) bestPhrase else null
    }

    private fun dtw(a: List<FloatArray>, b: List<FloatArray>): Double {
        val n = a.size; val m = b.size
        if (n == 0 || m == 0 || abs(n - m) > max(n, m) * 0.65) return Double.MAX_VALUE
        var prev = DoubleArray(m + 1) { Double.POSITIVE_INFINITY }
        var cur = DoubleArray(m + 1) { Double.POSITIVE_INFINITY }
        prev[0] = 0.0
        for (i in 1..n) {
            cur.fill(Double.POSITIVE_INFINITY)
            val from = max(1, i - max(12, n / 3))
            val to = min(m, i + max(12, n / 3))
            for (j in from..to) {
                var dot = 0.0
                for (k in 0 until min(a[i - 1].size, b[j - 1].size)) dot += a[i - 1][k] * b[j - 1][k]
                val cost = (1.0 - dot.coerceIn(-1.0, 1.0)) / 2.0
                cur[j] = cost + minOf(prev[j], cur[j - 1], prev[j - 1])
            }
            val swap = prev; prev = cur; cur = swap
        }
        return prev[m] / (n + m).toDouble() * 2.0
    }
}