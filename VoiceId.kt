package uz.bilol.assistant

import android.content.Context
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

object VoiceId {
    private const val PREFS = "bilol_voice_id_v2"
    private const val KEY_SAMPLES = "owner_voice_samples"
    private const val MAX_SAMPLES = 5
    private const val FFT_SIZE = 512
    private const val FEAT_SIZE = 26 // 22 log-mel/spectral bands + centroid + ZCR + low/high ratio + pitch proxy

    fun sampleCount(context: Context): Int = loadSamples(context).size

    fun maxSamples(): Int = MAX_SAMPLES

    fun isEnrolled(context: Context): Boolean = loadSamples(context).isNotEmpty()

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_SAMPLES).apply()
    }

    /**
     * Telefon mikrofonidan olingan PCM16 (16 kHz mono) ovoz namunasini tahlil qilib,
     * faqat telefonning yopiq xotirasiga qo'shadi (3-5 ta namuna tavsiya etiladi).
     */
    fun enrollSample(context: Context, pcm16: ByteArray): Int {
        val vec = extractVector(pcm16) ?: return -1
        val samples = loadSamples(context).toMutableList()
        if (samples.size >= MAX_SAMPLES) samples.removeAt(0)
        samples.add(vec)
        saveSamples(context, samples)
        return samples.size
    }

    // Eski chaqiruvlar bilan moslik
    fun enroll(context: Context, pcm16: ByteArray): Boolean = enrollSample(context, pcm16) > 0

    fun matchesOwner(context: Context, pcm16: ByteArray, minScore: Double = 0.84): Boolean {
        val samples = loadSamples(context)
        if (samples.isEmpty()) return true // Agar hali yozib olinmagan bo'lsa, birinchi marta o'tkazadi
        val cur = extractVector(pcm16) ?: return false

        // 1) O'rtacha (centroid) ovoz iziga o'xshashlik
        val centroid = DoubleArray(FEAT_SIZE)
        for (s in samples) for (i in 0 until FEAT_SIZE) centroid[i] += s[i]
        normalize(centroid)
        val centroidScore = cosine(centroid, cur)

        // 2) Eng yaqin alohida namunaga o'xshashlik
        val bestSampleScore = samples.maxOfOrNull { cosine(it, cur) } ?: 0.0

        val combined = centroidScore * 0.6 + bestSampleScore * 0.4
        return combined >= minScore
    }

    private fun loadSamples(context: Context): List<DoubleArray> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SAMPLES, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(";").mapNotNull { line ->
            val arr = line.split(",").mapNotNull { it.toDoubleOrNull() }.toDoubleArray()
            if (arr.size == FEAT_SIZE) arr else null
        }
    }

    private fun saveSamples(context: Context, samples: List<DoubleArray>) {
        val raw = samples.joinToString(";") { vec ->
            vec.joinToString(",") { "%.5f".format(it) }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SAMPLES, raw).apply()
    }

    private fun extractVector(pcm16: ByteArray): DoubleArray? {
        val n = pcm16.size / 2
        if (n < FFT_SIZE * 3) return null
        val samples = DoubleArray(n)
        for (i in 0 until n) {
            val lo = pcm16[i * 2].toInt() and 0xFF
            val hi = pcm16[i * 2 + 1].toInt()
            samples[i] = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
        }

        // Pre-emphasis (yuqori chastotalardagi tembrni ajratib ko'rsatish)
        val pre = DoubleArray(n)
        pre[0] = samples[0]
        for (i in 1 until n) pre[i] = samples[i] - 0.95 * samples[i - 1]

        // Hann oynasi
        val window = DoubleArray(FFT_SIZE) { i ->
            0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
        }

        val hop = FFT_SIZE / 2
        val half = FFT_SIZE / 2
        val bandCount = 22
        val bandSum = DoubleArray(bandCount)
        var voicedFrames = 0
        var zcrSum = 0.0
        var centroidSum = 0.0
        var lowEnergySum = 0.0
        var highEnergySum = 0.0
        var pitchProxySum = 0.0

        // Logaritmik chastota chegaralari (80 Hz .. 7600 Hz @ 16 kHz)
        val minBin = 3
        val maxBin = half - 1
        val bandEdges = IntArray(bandCount + 1) { b ->
            val t = b.toDouble() / bandCount
            val f = minBin * Math.pow(maxBin.toDouble() / minBin, t)
            f.toInt().coerceIn(minBin, maxBin)
        }

        var frameEnergyMax = 0.0
        var pos = 0
        while (pos + FFT_SIZE <= n) {
            var e = 0.0
            for (i in 0 until FFT_SIZE) e += samples[pos + i] * samples[pos + i]
            if (e > frameEnergyMax) frameEnergyMax = e
            pos += hop
        }
        val energyGate = (frameEnergyMax * 0.06).coerceAtLeast(1e-4)

        val re = DoubleArray(FFT_SIZE)
        val im = DoubleArray(FFT_SIZE)
        pos = 0
        while (pos + FFT_SIZE <= n) {
            var frameE = 0.0
            var zcr = 0.0
            for (i in 0 until FFT_SIZE) {
                val s = samples[pos + i]
                frameE += s * s
                if (i > 0 && ((s >= 0) != (samples[pos + i - 1] >= 0))) zcr += 1.0
            }
            if (frameE < energyGate) {
                pos += hop
                continue
            }

            for (i in 0 until FFT_SIZE) {
                re[i] = pre[pos + i] * window[i]
                im[i] = 0.0
            }
            fft(re, im)

            val mag = DoubleArray(half)
            var magSum = 1e-9
            var weightedSum = 0.0
            var lowE = 0.0
            var highE = 0.0
            for (k in minBin until half) {
                val m = sqrt(re[k] * re[k] + im[k] * im[k])
                mag[k] = m
                magSum += m
                weightedSum += k * m
                if (k < 28) lowE += m else highE += m
            }

            for (b in 0 until bandCount) {
                val s = bandEdges[b]
                val e = bandEdges[b + 1].coerceAtLeast(s + 1).coerceAtMost(half)
                var sum = 0.0
                for (k in s until e) sum += mag[k]
                bandSum[b] += ln(1.0 + sum * 4.0)
            }

            // Ovoz balandligi (asosiy chastota proxy) — autokorrelyatsiya (70..350 Hz oralig'i)
            var bestCorr = 0.0
            var bestLag = 80
            for (lag in 46..220 step 2) {
                var corr = 0.0
                var i = 0
                while (i + lag < FFT_SIZE) {
                    corr += samples[pos + i] * samples[pos + i + lag]
                    i += 2
                }
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }

            zcrSum += zcr / FFT_SIZE
            centroidSum += (weightedSum / magSum) / half
            lowEnergySum += lowE
            highEnergySum += highE
            pitchProxySum += (16000.0 / bestLag) / 350.0
            voicedFrames++
            pos += hop
        }

        if (voicedFrames < 4) return null

        val vec = DoubleArray(FEAT_SIZE)
        var meanBand = 0.0
        for (b in 0 until bandCount) {
            vec[b] = bandSum[b] / voicedFrames
            meanBand += vec[b]
        }
        meanBand /= bandCount
        // Ovoz balandligi o'zgarishiga chidamli bo'lishi uchun o'rtachani ayiramiz (CMN uslubi)
        for (b in 0 until bandCount) vec[b] -= meanBand

        vec[22] = (centroidSum / voicedFrames) * 2.5
        vec[23] = (zcrSum / voicedFrames) * 2.5
        vec[24] = ln(1.0 + (lowEnergySum / (highEnergySum + 1e-6))) * 0.6
        vec[25] = (pitchProxySum / voicedFrames) * 2.0

        return if (normalize(vec)) vec else null
    }

    private fun normalize(vec: DoubleArray): Boolean {
        val norm = sqrt(vec.sumOf { it * it })
        if (norm < 1e-6) return false
        for (i in vec.indices) vec[i] /= norm
        return true
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom < 1e-9) 0.0 else abs(dot / denom)
    }

    /** Tezkor radix-2 Cooley-Tukey FFT */
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenR = cos(ang)
            val wlenI = sin(ang)
            var i = 0
            while (i < n) {
                var wr = 1.0
                var wi = 0.0
                for (k in 0 until len / 2) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + len / 2] * wr - im[i + k + len / 2] * wi
                    val vI = re[i + k + len / 2] * wi + im[i + k + len / 2] * wr
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + len / 2] = uR - vR
                    im[i + k + len / 2] = uI - vI
                    val nwr = wr * wlenR - wi * wlenI
                    wi = wr * wlenI + wi * wlenR
                    wr = nwr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
