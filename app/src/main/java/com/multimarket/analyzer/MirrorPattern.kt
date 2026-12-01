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
 * Searches the complete supplied historical series for two non-overlapping,
 * similarly shaped price movements. The caller supplies monthly candles when
 * the selected chart period is monthly.
 */
object MirrorPatternScanner {
    fun scan(input: List<Candle>): MirrorPatternResult? {
        // Bound the workload to the latest 30 years of monthly candles.
        // This prevents UI freezes while retaining a broad historical sample.
        val data = input.asSequence().filter {
            it.date.isNotBlank() && it.close.isFinite() && it.close > 0.0
        }.sortedBy { it.date }.toList().takeLast(360)
        if (data.size < 25) return null

        var best: MirrorPatternResult? = null
        val windows = listOf(12, 18, 24, 30).filter { it <= data.size / 2 }
        for (window in windows) {
            val lastStart = data.size - window
            for (firstStart in 0..(lastStart - window)) {
                val first = data.subList(firstStart, firstStart + window)
                val firstReturns = first.zipWithNext { a, b -> ln(b.close / a.close) }
                val amplitudeA = firstReturns.sumOf { abs(it) }
                if (amplitudeA <= 0.0001) continue

                for (secondStart in (firstStart + window)..lastStart) {
                    val second = data.subList(secondStart, secondStart + window)
                    val secondReturns = second.zipWithNext { a, b -> ln(b.close / a.close) }
                    val amplitudeB = secondReturns.sumOf { abs(it) }
                    if (amplitudeB <= 0.0001) continue
                    val amplitudeRatio = amplitudeB / amplitudeA
                    if (amplitudeRatio !in 0.35..2.85) continue

                    val meanA = firstReturns.average()
                    val meanB = secondReturns.average()
                    val numerator = firstReturns.indices.sumOf {
                        (firstReturns[it] - meanA) * (secondReturns[it] - meanB)
                    }
                    val varianceA = firstReturns.sumOf { (it - meanA) * (it - meanA) }
                    val varianceB = secondReturns.sumOf { (it - meanB) * (it - meanB) }
                    val denominator = sqrt(varianceA * varianceB)
                    if (denominator <= 0.0) continue
                    val correlation = (numerator / denominator).coerceIn(-1.0, 1.0)
                    if (correlation < 0.78) continue

                    val similarity = (correlation * 100.0).toInt().coerceIn(0, 100)
                    val direction = if (second.last().close >= second.first().close) "صاعد" else "هابط"
                    val candidate = MirrorPatternResult(direction, similarity, "مكتمل على الشارت التاريخي")
                    if (best == null || candidate.similarityPct > best.similarityPct) best = candidate
                }
            }
        }
        return best
    }
}
