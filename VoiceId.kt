package uz.bilol.assistant

import android.content.Context
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

object VoiceId {
    private const val PREFS = "bilol_voice_id"
    private const val KEY_PROFILE = "owner_voice_vec"
    private const val BANDS = 16

    fun isEnrolled(context: Context): Boolean =
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PROFILE, "").isNullOrEmpty()

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PROFILE).apply()
    }

    fun enroll(context: Context, pcm16: ByteArray): Boolean {
        val vec = extractVector(pcm16) ?: return false
        val raw = vec.joinToString(",") { "%.5f".format(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PROFILE, raw).apply()
        return true
    }

    fun matchesOwner(context: Context, pcm16: ByteArray, minScore: Double = 0.80): Boolean {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PROFILE, "") ?: ""
        if (saved.isEmpty()) return true
        val ref = saved.split(",").mapNotNull { it.toDoubleOrNull() }.toDoubleArray()
        if (ref.size != BANDS) return true
        val cur = extractVector(pcm16) ?: return false
        return cosine(ref, cur) >= minScore
    }

    private fun extractVector(pcm16: ByteArray): DoubleArray? {
        val n = pcm16.size / 2
        if (n < 3200) return null
        val samples = DoubleArray(n)
        for (i in 0 until n) {
            val lo = pcm16[i * 2].toInt() and 0xFF
            val hi = pcm16[i * 2 + 1].toInt()
            samples[i] = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
        }
        val vec = DoubleArray(BANDS)
        val chunk = (n / BANDS).coerceAtLeast(1)
        for (b in 0 until BANDS) {
            val start = b * chunk
            val end = (start + chunk).coerceAtMost(n)
            var energy = 0.0
            var zcr = 0.0
            for (i in start until end) {
                val v = samples[i]
                energy += v * v
                if (i > start && ((v >= 0) != (samples[i - 1] >= 0))) zcr += 1.0
            }
            val rms = sqrt(energy / (end - start).coerceAtLeast(1))
            vec[b] = ln(1.0 + rms * 50.0) + (zcr / (end - start).coerceAtLeast(1)) * 2.0
        }
        val norm = sqrt(vec.sumOf { it * it })
        if (norm < 1e-6) return null
        for (i in vec.indices) vec[i] /= norm
        return vec
    }

    private fun cosine(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom < 1e-9) 0.0 else abs(dot / denom)
    }
}
