package com.ruslan.voicecontrol

import org.json.JSONArray
import kotlin.math.*

object PersonalCommandEngine {
    private const val FRAME = 400
    private const val HOP = 160
    private const val FFT_SIZE = 512
    private const val BANDS = 20
    private const val COEFFS = 13
    private val window = DoubleArray(FRAME) { n -> 0.54 - 0.46 * cos(2.0 * PI * n / (FRAME - 1)) }
    private val twiddleCos = DoubleArray(FFT_SIZE / 2) { k -> cos(2.0 * PI * k / FFT_SIZE) }
    private val twiddleSin = DoubleArray(FFT_SIZE / 2) { k -> sin(2.0 * PI * k / FFT_SIZE) }
    @Volatile private var cachedJson: String? = null
    @Volatile private var cachedTemplates: List<Pair<String, List<FloatArray>>> = emptyList()

    fun extract(samples: FloatArray): List<FloatArray> {
        if (samples.size < FRAME) return emptyList()
        val result = ArrayList<FloatArray>()
        val real = DoubleArray(FFT_SIZE)
        val imag = DoubleArray(FFT_SIZE)
        var start = 0
        while (start + FRAME <= samples.size) {
            var energy = 0.0
            for (i in 0 until FRAME) {
                val v = samples[start + i].toDouble()
                energy += v * v
            }
            if (energy / FRAME > 0.000012) {
                real.fill(0.0); imag.fill(0.0)
                for (i in 0 until FRAME) real[i] = samples[start + i] * window[i]
                fft(real, imag)
                val spectrum = DoubleArray(FFT_SIZE / 2 + 1)
                for (k in spectrum.indices) spectrum[k] = real[k] * real[k] + imag[k] * imag[k]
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

    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val step = n / len
            var base = 0
            while (base < n) {
                for (k in 0 until half) {
                    val tw = k * step
                    val wr = twiddleCos[tw]
                    val wi = -twiddleSin[tw]
                    val odd = base + k + half
                    val even = base + k
                    val vr = real[odd] * wr - imag[odd] * wi
                    val vi = real[odd] * wi + imag[odd] * wr
                    real[odd] = real[even] - vr
                    imag[odd] = imag[even] - vi
                    real[even] += vr
                    imag[even] += vi
                }
                base += len
            }
            len = len shl 1
        }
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

    private fun templates(commandsJson: String): List<Pair<String, List<FloatArray>>> {
        if (cachedJson == commandsJson) return cachedTemplates
        synchronized(this) {
            if (cachedJson == commandsJson) return cachedTemplates
            val parsed = ArrayList<Pair<String, List<FloatArray>>>()
            try {
                val commands = JSONArray(commandsJson)
                for (i in 0 until commands.length()) {
                    val item = commands.optJSONObject(i) ?: continue
                    val phrase = item.optString("phrase").trim()
                    val variants = item.optJSONArray("variants") ?: continue
                    for (j in 0 until variants.length()) {
                        val frames = try { decode(variants.getString(j)) } catch (_: Exception) { emptyList() }
                        if (phrase.isNotBlank() && frames.size >= 5) parsed.add(phrase to frames)
                    }
                }
            } catch (_: Exception) {}
            cachedTemplates = parsed
            cachedJson = commandsJson
            return parsed
        }
    }

    fun bestMatch(input: List<FloatArray>, commandsJson: String): String? {
        if (input.size < 5) return null

        // Несколько записанных вариантов одной фразы считаются одной командой.
        // Это позволяет сравнивать именно разные команды, а не дубли шаблонов.
        val phraseScores = linkedMapOf<String, Double>()
        for ((phrase, template) in templates(commandsJson)) {
            val score = dtw(input, template)
            val key = phrase.trim().lowercase()
            val previous = phraseScores[key]
            if (previous == null || score < previous) phraseScores[key] = score
        }
        if (phraseScores.isEmpty()) return null

        val ranked = phraseScores.entries.sortedBy { it.value }
        val best = ranked[0]
        // При нескольких командах требуем не только хорошее совпадение,
        // но и заметный отрыв от второго результата. Иначе не выполняем ничего.
        if (best.value > 0.64) return null
        if (ranked.size > 1) {
            val second = ranked[1]
            if (best.value > 0.60 || second.value - best.value < 0.05) return null
        }
        return best.key
    }

    private fun dtw(a: List<FloatArray>, b: List<FloatArray>): Double {
        val n = a.size; val m = b.size
        if (n == 0 || m == 0 || abs(n - m) > max(n, m) * 0.65) return Double.MAX_VALUE
        var prev = DoubleArray(m + 1) { Double.POSITIVE_INFINITY }
        var cur = DoubleArray(m + 1) { Double.POSITIVE_INFINITY }
        var prevLen = IntArray(m + 1)
        var curLen = IntArray(m + 1)
        prev[0] = 0.0
        val band = max(10, max(n, m) / 4 + abs(n - m))
        for (i in 1..n) {
            cur.fill(Double.POSITIVE_INFINITY)
            curLen.fill(0)
            val center = (i.toDouble() * m / n).roundToInt()
            val from = max(1, center - band)
            val to = min(m, center + band)
            for (j in from..to) {
                val x = a[i - 1]; val y = b[j - 1]
                var dot = 0.0
                val size = min(x.size, y.size)
                for (k in 0 until size) dot += x[k] * y[k]
                val cost = (1.0 - dot.coerceIn(-1.0, 1.0)) / 2.0
                var bestCost = prev[j - 1]
                var bestLen = prevLen[j - 1]
                if (prev[j] < bestCost) { bestCost = prev[j]; bestLen = prevLen[j] }
                if (cur[j - 1] < bestCost) { bestCost = cur[j - 1]; bestLen = curLen[j - 1] }
                if (bestCost.isFinite()) {
                    cur[j] = cost + bestCost
                    curLen[j] = bestLen + 1
                }
            }
            val swap = prev; prev = cur; cur = swap
            val lenSwap = prevLen; prevLen = curLen; curLen = lenSwap
        }
        val pathLength = prevLen[m]
        return if (pathLength > 0) prev[m] / pathLength else Double.MAX_VALUE
    }
}