package com.multimarket.analyzer

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

data class MirrorPatternResult(
    val direction: String,
    val similarityPct: Int,
    val stage: String,
    val referenceHigh: Double,
    val referenceLow: Double,
    val target1: Double,
    val target2: Double,
    val stopLoss: Double
)

/**
 * Searches the supplied historical monthly series for two non-overlapping,
 * similarly shaped price movements. Price levels are measured from the
 * second matched segment and are historical/theoretical, not live signals.
 */
object MirrorPatternScanner {
    fun scan(input: List<Candle>): MirrorPatternResult? {
        // Bound the workload to the latest 30 years of monthly candles.
        val data = input.asSequence().filter {
            it.date.isNotBlank() && it.close.isFinite() && it.close > 0.0 &&
                it.high.isFinite() && it.low.isFinite() && it.high >= it.low && it.low > 0.0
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
                    val segmentHigh = second.maxOf { it.high }
                    val segmentLow = second.minOf { it.low }
                    val range = segmentHigh - segmentLow
                    if (!range.isFinite() || range <= 0.0) continue
                    val direction = if (second.last().close >= second.first().close) "صاعد" else "هابط"
                    val target1: Double
                    val target2: Double
                    val stop: Double
                    if (direction == "صاعد") {
                        target1 = segmentHigh + range
                        target2 = segmentHigh + range * 1.618
                        stop = segmentLow
                    } else {
                        target1 = (segmentLow - range).coerceAtLeast(0.0)
                        target2 = (segmentLow - range * 1.618).coerceAtLeast(0.0)
                        stop = segmentHigh
                    }
                    val candidate = MirrorPatternResult(
                        direction, similarity, "مكتمل على الشارت التاريخي",
                        segmentHigh, segmentLow, target1, target2, stop
                    )
                    if (best == null || candidate.similarityPct > best.similarityPct) best = candidate
                }
            }
        }
        return best
    }
}
