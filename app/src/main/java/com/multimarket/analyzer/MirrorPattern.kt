package com.multimarket.analyzer

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

data class MirrorPatternResult(
    val direction: String,
    val similarityPct: Int,
    val stage: String
)

/**
 * Experimental detector for vertically mirrored consecutive price swings.
 * It is intentionally separate from the classical-pattern scanner and does
 * not contribute to the technical score or trading recommendations.
 */
object MirrorPatternScanner {
    fun scan(input: List<Candle>): MirrorPatternResult? {
        val data = input.filter {
            it.close.isFinite() && it.close > 0.0
        }.takeLast(180)
        if (data.size < 25) return null

        var best: MirrorPatternResult? = null
        val maxWindow = minOf(30, (data.size - 1) / 2)
        for (window in 12..maxWindow) {
            val split = data.size - window
            val first = data.subList(split - window, split)
            val second = data.subList(split, data.size)
            val firstReturns = first.zipWithNext { a, b -> ln(b.close / a.close) }
            val secondReturns = second.zipWithNext { a, b -> ln(b.close / a.close) }
            if (firstReturns.size != secondReturns.size) continue

            val a = firstReturns
            val b = secondReturns.map { -it }
            val meanA = a.average()
            val meanB = b.average()
            val numerator = a.indices.sumOf { (a[it] - meanA) * (b[it] - meanB) }
            val denominatorA = a.sumOf { (it - meanA) * (it - meanA) }
            val denominatorB = b.sumOf { (it - meanB) * (it - meanB) }
            val denominator = sqrt(denominatorA * denominatorB)
            if (denominator <= 0.0) continue
            val correlation = (numerator / denominator).coerceIn(-1.0, 1.0)
            val amplitudeA = a.sumOf { abs(it) }
            val amplitudeB = b.sumOf { abs(it) }
            if (amplitudeA <= 0.0001 || amplitudeB <= 0.0001) continue
            val amplitudeRatio = amplitudeB / amplitudeA
            if (correlation < 0.82 || amplitudeRatio !in 0.45..2.20) continue

            val similarity = (correlation * 100.0).toInt().coerceIn(0, 100)
            val direction = if (second.last().close > second.first().close) "صاعد" else "هابط"
            val candidate = MirrorPatternResult(direction, similarity, "تشابه مرآتي مرصود")
            if (best == null || candidate.similarityPct > best.similarityPct) best = candidate
        }
        return best
    }
}
