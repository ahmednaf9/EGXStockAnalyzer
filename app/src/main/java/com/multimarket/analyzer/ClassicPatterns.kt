package com.multimarket.analyzer

// Build validation marker: symmetrical-triangle detector refinement.

import kotlin.math.abs

data class PatternChartPoint(val index: Int, val price: Double, val label: String)
data class PatternChartLine(val startIndex: Int, val startPrice: Double, val endIndex: Int, val endPrice: Double, val label: String)

data class ClassicPatternResult(
    val name: String,
    val bias: String,
    val status: String,
    val trigger: Double,
    val targetSuccess: Double,
    val targetFailure: Double,
    val invalidation: Double,
    val explanation: String,
    val confidence: Int,
    val confidenceDetails: String,
    val stage: String = "مكتمل",
    val entryPrice: Double = trigger,
    val volumeRatio: Double = 0.0,
    val averageDailyValue: Double = 0.0,
    val riskReward: Double = 0.0,
    val chartPoints: List<PatternChartPoint> = emptyList(),
    val chartLines: List<PatternChartLine> = emptyList(),
    val bulkowskiFailureRatePct: Double? = null,
    val bulkowskiSuccessRatePct: Double? = null,
    val bulkowskiStatsNote: String = "لا توجد إحصائية موثقة لهذا النموذج في قاعدة البرنامج حتى الآن"
)

/**
 * Heuristic classical-pattern scan using recent swing pivots and measured moves.
 * Signals are descriptive candidates, not guaranteed forecasts.
 */
object ClassicPatternScanner {
    /**
     * Public results contain only patterns that remain technically valid.
     * Failed detections stay available to internal tests through scanIncludingFailed().
     */
    fun scan(input: List<Candle>): List<ClassicPatternResult> =
        scanIncludingFailed(input).filter { it.stage != "فاشل" && it.status != "فاشل" }

    /**
     * Full diagnostic scan for internal validation and detector-quality testing.
     * Do not use this list for reports, recommendations, ranking, or chart rendering.
     */
    internal fun scanIncludingFailed(input: List<Candle>): List<ClassicPatternResult> {
        val data = input.filter {
            it.date.isNotBlank() && it.open.isFinite() && it.high.isFinite() &&
                it.low.isFinite() && it.close.isFinite() && it.volume.isFinite() &&
                it.open > 0.0 && it.high > 0.0 && it.low > 0.0 && it.close > 0.0 &&
                it.volume >= 0.0 && it.high >= maxOf(it.open, it.close, it.low) &&
                it.low <= minOf(it.open, it.close)
        }.takeLast(180)
        if (data.size < 40) return emptyList()
        // Detect local pivots, then suppress nearby same-type noise using a minimum spacing.
        val rawPivots = mutableListOf<Pair<Int, Boolean>>() // index, high?
        for (i in 2 until data.size - 2) {
            if (data[i].high >= data[i-1].high && data[i].high >= data[i-2].high &&
                data[i].high > data[i+1].high && data[i].high > data[i+2].high) rawPivots += i to true
            if (data[i].low <= data[i-1].low && data[i].low <= data[i-2].low &&
                data[i].low < data[i+1].low && data[i].low < data[i+2].low) rawPivots += i to false
        }
        val pivots = mutableListOf<Pair<Int, Boolean>>()
        rawPivots.sortedBy { it.first }.forEach { pivot ->
            val previousSame = pivots.lastOrNull { it.second == pivot.second }
            if (previousSame == null || pivot.first - previousSame.first >= 4) {
                pivots += pivot
            } else {
                val oldValue = if (previousSame.second) data[previousSame.first].high else data[previousSame.first].low
                val newValue = if (pivot.second) data[pivot.first].high else data[pivot.first].low
                val moreExtreme = if (pivot.second) newValue > oldValue else newValue < oldValue
                if (moreExtreme) pivots[pivots.indexOf(previousSame)] = pivot
            }
        }
        // Require pivots to alternate; if consecutive same-type pivots remain, retain the more extreme one.
        val alternating = mutableListOf<Pair<Int, Boolean>>()
        pivots.sortedBy { it.first }.forEach { pivot ->
            val previous = alternating.lastOrNull()
            if (previous == null || previous.second != pivot.second) alternating += pivot
            else {
                val oldValue = if (pivot.second) data[previous.first].high else data[previous.first].low
                val newValue = if (pivot.second) data[pivot.first].high else data[pivot.first].low
                if ((pivot.second && newValue > oldValue) || (!pivot.second && newValue < oldValue))
                    alternating[alternating.lastIndex] = pivot
            }
        }
        val out = mutableListOf<ClassicPatternResult>()
        val last = data.last().close
        val highs = alternating.filter { it.second }.takeLast(7).map { data[it.first].high }
        val lows = alternating.filter { !it.second }.takeLast(7).map { data[it.first].low }

        // Wolfe Waves: scan five consecutive alternating pivots using Bill Wolfe's
        // point structure. The EPA target is the 1-4 line evaluated at the
        // forward intersection (ETA) of the 1-3 and 2-4 boundary lines.
        if (alternating.size >= 5) {
            fun lineValue(x1: Int, y1: Double, x2: Int, y2: Double, x: Double): Double {
                val dx = (x2 - x1).toDouble()
                if (dx == 0.0) return Double.NaN
                val slope = (y2 - y1) / dx
                return y1 + slope * (x - x1)
            }
            fun wolfeCandidate(points: List<Pair<Int, Boolean>>, bullish: Boolean) {
                val (i1, _) = points[0]
                val (i2, _) = points[1]
                val (i3, _) = points[2]
                val (i4, _) = points[3]
                val (i5, _) = points[4]
                val p1 = if (bullish) data[i1].low else data[i1].high
                val p2 = if (bullish) data[i2].high else data[i2].low
                val p3 = if (bullish) data[i3].low else data[i3].high
                val p4 = if (bullish) data[i4].high else data[i4].low
                val p5 = if (bullish) data[i5].low else data[i5].high

                val structureValid = if (bullish) {
                    p2 > p1 && p3 < p1 && p4 > p3 && p4 < p2 && p4 > p1
                } else {
                    p2 < p1 && p3 > p1 && p4 < p3 && p4 > p2 && p4 < p1
                }
                if (!structureValid) return

                val line13At5 = lineValue(i1, p1, i3, p3, i5.toDouble())
                val line24At5 = lineValue(i2, p2, i4, p4, i5.toDouble())
                if (!line13At5.isFinite() || !line24At5.isFinite() || line13At5 <= 0.0) return

                // Point 5 must test/overshoot the 1-3 boundary without being
                // an arbitrarily distant swing; this filters loose visual matches.
                val overshootPct = if (bullish)
                    (line13At5 - p5) / line13At5 * 100.0
                else
                    (p5 - line13At5) / line13At5 * 100.0
                if (overshootPct !in -1.5..8.0) return

                val slope13 = (p3 - p1) / (i3 - i1).toDouble()
                val slope24 = (p4 - p2) / (i4 - i2).toDouble()
                val denominator = slope13 - slope24
                if (abs(denominator) < 0.0000001) return
                val intercept13 = p1 - slope13 * i1
                val intercept24 = p2 - slope24 * i2
                val etaX = (intercept24 - intercept13) / denominator
                if (!etaX.isFinite() || etaX <= i5.toDouble() || etaX > data.size + 500.0) return

                val epa = lineValue(i1, p1, i4, p4, etaX)
                if (!epa.isFinite() || epa <= 0.0) return
                if ((bullish && epa <= last) || (!bullish && epa >= last)) return

                val trigger = line13At5
                val failure = if (bullish) p5 * 0.99 else p5 * 1.01
                val direction = if (bullish) "صاعد" else "هابط"
                val description = if (bullish) {
                    "موجة وولف صاعدة من خمس نقاط: النقطة 3 أسفل 1، والنقطة 4 أعلى 1 وداخل بنية النموذج، ثم تختبر النقطة 5 خط 1–3. الهدف النظري هو خط EPA الواصل بين 1 و4 عند زمن تقاطع خطي 1–3 و2–4. يُلغى السيناريو بتجاوز قاع النقطة 5."
                } else {
                    "موجة وولف هابطة من خمس نقاط: النقطة 3 أعلى 1، والنقطة 4 أسفل 1 وداخل بنية النموذج، ثم تختبر النقطة 5 خط 1–3. الهدف النظري هو خط EPA الواصل بين 1 و4 عند زمن تقاطع خطي 1–3 و2–4. يُلغى السيناريو بتجاوز قمة النقطة 5."
                }
                val pointPrices = listOf(p1, p2, p3, p4, p5)
                val chartPoints = points.mapIndexed { index, pivot -> PatternChartPoint(pivot.first, pointPrices[index], (index + 1).toString()) }
                val chartLines = listOf(
                    PatternChartLine(i1, p1, i3, p3, "1-3"),
                    PatternChartLine(i2, p2, i4, p4, "2-4"),
                    PatternChartLine(i1, p1, i4, p4, "EPA 1-4")
                )
                out += candidate("موجات وولف (Wolfe Waves)", direction, trigger,
                    epa, failure, last, description).copy(chartPoints = chartPoints, chartLines = chartLines)
            }

            for (start in 0..(alternating.size - 5)) {
                val points = alternating.subList(start, start + 5)
                val types = points.map { it.second }
                if (types == listOf(false, true, false, true, false)) {
                    wolfeCandidate(points, true)
                } else if (types == listOf(true, false, true, false, true)) {
                    wolfeCandidate(points, false)
                }
            }
        }

        // Reversal formations are evaluated from consecutive chronological pivots.
        // This prevents unrelated highs/lows from being paired across different swings.
        val recent3 = alternating.takeLast(3)
        if (recent3.size == 3 && recent3[0].second && !recent3[1].second && recent3[2].second) {
            val firstTop = data[recent3[0].first].high
            val valley = data[recent3[1].first].low
            val secondTop = data[recent3[2].first].high
            val averageTop = (firstTop + secondTop) / 2.0
            val height = averageTop - valley
            if (height > 0.0 && abs(firstTop - secondTop) / maxOf(firstTop, secondTop) < 0.045) {
                out += candidate("القمة المزدوجة", "هابط", valley, valley - height, valley + height, last,
                    "يتكوّن النموذج من قمتين عند مستوى متقارب يفصل بينهما قاع. يكتمل التأكيد الهابط عندما يغلق السعر أسفل هذا القاع.").copy(
                    chartPoints = recent3.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                    chartLines = listOf(PatternChartLine(recent3[1].first, valley, recent3[2].first, valley, "خط الرقبة"))
                )
            }
        }
        if (recent3.size == 3 && !recent3[0].second && recent3[1].second && !recent3[2].second) {
            val firstBottom = data[recent3[0].first].low
            val peak = data[recent3[1].first].high
            val secondBottom = data[recent3[2].first].low
            val averageBottom = (firstBottom + secondBottom) / 2.0
            val height = peak - averageBottom
            if (height > 0.0 && abs(firstBottom - secondBottom) / maxOf(firstBottom, secondBottom) < 0.045) {
                out += candidate("القاع المزدوج", "صاعد", peak, peak + height, peak - height, last,
                    "يتكوّن النموذج من قاعين عند مستوى متقارب يفصل بينهما ارتفاع. يكتمل التأكيد الصاعد عندما يخترق السعر هذه القمة.").copy(
                    chartPoints = recent3.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                    chartLines = listOf(PatternChartLine(recent3[1].first, peak, recent3[2].first, peak, "خط المقاومة"))
                )
            }
        }

        val recent5 = alternating.takeLast(5)
        if (recent5.size == 5 && recent5.map { it.second } == listOf(true, false, true, false, true)) {
            val leftShoulder = data[recent5[0].first].high
            val firstNeck = data[recent5[1].first].low
            val head = data[recent5[2].first].high
            val secondNeck = data[recent5[3].first].low
            val rightShoulder = data[recent5[4].first].high
            val neck = (firstNeck + secondNeck) / 2.0
            val height = head - neck
            val shouldersSimilar = abs(leftShoulder - rightShoulder) / maxOf(leftShoulder, rightShoulder) < 0.08
            val necklineBalanced = abs(firstNeck - secondNeck) / maxOf(firstNeck, secondNeck) < 0.07
            val headDominant = head > maxOf(leftShoulder, rightShoulder) * 1.025
            val swingSpacingValid = recent5.zipWithNext().all { (a, b) -> b.first - a.first >= 4 }
            if (headDominant && shouldersSimilar && necklineBalanced && swingSpacingValid && height > 0.0) {
                out += candidate("الرأس والكتفين", "هابط", neck, neck - height, neck + height, last,
                    "يتكوّن من ثلاث قمم: قمة وسطى أعلى (الرأس) وبينها قمتان جانبيتان متقاربتان (الكتفان). يتأكد الهبوط بكسر خط الرقبة.").copy(
                    chartPoints = recent5.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, listOf("كتف أيسر","رقبة 1","رأس","رقبة 2","كتف أيمن")[i]) },
                    chartLines = listOf(PatternChartLine(recent5[1].first, firstNeck, recent5[3].first, secondNeck, "خط الرقبة")),
                    bulkowskiFailureRatePct = 19.0,
                    bulkowskiSuccessRatePct = 81.0,
                    bulkowskiStatsNote = "بولونيسكي: سوق صاعد، أكثر من 2,800 حالة؛ النجاح يعني حركة 5% على الأقل بعد الاختراق"
                )
            }
        }
        if (recent5.size == 5 && recent5.map { it.second } == listOf(false, true, false, true, false)) {
            val leftShoulder = data[recent5[0].first].low
            val firstNeck = data[recent5[1].first].high
            val head = data[recent5[2].first].low
            val secondNeck = data[recent5[3].first].high
            val rightShoulder = data[recent5[4].first].low
            val neck = (firstNeck + secondNeck) / 2.0
            val height = neck - head
            val shouldersSimilar = abs(leftShoulder - rightShoulder) / maxOf(leftShoulder, rightShoulder) < 0.08
            val necklineBalanced = abs(firstNeck - secondNeck) / maxOf(firstNeck, secondNeck) < 0.07
            val headDominant = head < minOf(leftShoulder, rightShoulder) * 0.975
            val swingSpacingValid = recent5.zipWithNext().all { (a, b) -> b.first - a.first >= 4 }
            if (headDominant && shouldersSimilar && necklineBalanced && swingSpacingValid && height > 0.0) {
                out += candidate("الرأس والكتفين المقلوب", "صاعد", neck, neck + height, neck - height, last,
                    "يتكوّن من ثلاثة قيعان: قاع أوسط أعمق (الرأس) وبينهما قاعان جانبيان متقاربان (الكتفان). يتأكد الصعود باختراق خط الرقبة.").copy(
                    chartPoints = recent5.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, listOf("كتف أيسر","رقبة 1","رأس","رقبة 2","كتف أيمن")[i]) },
                    chartLines = listOf(PatternChartLine(recent5[1].first, firstNeck, recent5[3].first, secondNeck, "خط الرقبة")),
                    bulkowskiFailureRatePct = 11.0,
                    bulkowskiSuccessRatePct = 89.0,
                    bulkowskiStatsNote = "بولونيسكي: سوق صاعد، 3,197 حالة؛ النجاح يعني حركة 5% على الأقل بعد الاختراق"
                )
            }
        }

        // Triple tops/bottoms require five consecutive alternating pivots.
        if (recent5.size == 5 && recent5.map { it.second } == listOf(true, false, true, false, true)) {
            val top1 = data[recent5[0].first].high
            val valley1 = data[recent5[1].first].low
            val top2 = data[recent5[2].first].high
            val valley2 = data[recent5[3].first].low
            val top3 = data[recent5[4].first].high
            val averageTop = (top1 + top2 + top3) / 3.0
            val valley = minOf(valley1, valley2)
            val height = averageTop - valley
            val topSpreadPct = (maxOf(top1, top2, top3) - minOf(top1, top2, top3)) / averageTop * 100.0
            val topSpacingValid = recent5.zipWithNext().all { (a, b) -> b.first - a.first >= 4 }
            if (height > 0.0 && topSpreadPct < 4.0 && topSpacingValid) {
                out += candidate("القمة الثلاثية", "هابط", valley, valley - height, valley + height, last,
                    "يتكوّن النموذج من ثلاث قمم متقاربة يفصل بينها قاعان. يتأكد الاتجاه الهابط عند كسر منطقة الدعم أسفل القمم.").copy(
                    chartPoints = recent5.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                    bulkowskiFailureRatePct = 25.0,
                    bulkowskiSuccessRatePct = 75.0,
                    bulkowskiStatsNote = "بولونيسكي: سوق صاعد، 1,964 حالة؛ النجاح يعني هبوط 5% على الأقل بعد الاختراق"
                )
            }
        }
        if (recent5.size == 5 && recent5.map { it.second } == listOf(false, true, false, true, false)) {
            val bottom1 = data[recent5[0].first].low
            val peak1 = data[recent5[1].first].high
            val bottom2 = data[recent5[2].first].low
            val peak2 = data[recent5[3].first].high
            val bottom3 = data[recent5[4].first].low
            val averageBottom = (bottom1 + bottom2 + bottom3) / 3.0
            val peak = maxOf(peak1, peak2)
            val height = peak - averageBottom
            val bottomSpreadPct = (maxOf(bottom1, bottom2, bottom3) - minOf(bottom1, bottom2, bottom3)) / averageBottom * 100.0
            val bottomSpacingValid = recent5.zipWithNext().all { (a, b) -> b.first - a.first >= 4 }
            if (height > 0.0 && bottomSpreadPct < 4.0 && bottomSpacingValid) {
                out += candidate("القاع الثلاثي", "صاعد", peak, peak + height, peak - height, last,
                    "يتكوّن النموذج من ثلاثة قيعان متقاربة تفصل بينها قمتان. يتأكد الاتجاه الصاعد عند اختراق منطقة المقاومة أعلى القيعان.").copy(
                    chartPoints = recent5.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                    bulkowskiFailureRatePct = 13.0,
                    bulkowskiSuccessRatePct = 87.0,
                    bulkowskiStatsNote = "بولونيسكي: سوق صاعد، أكثر من 2,500 حالة؛ النجاح يعني صعود 5% على الأقل بعد الاختراق"
                )
            }
        }
        // Three Valleys and a River: three progressively lower valleys and lower
        // intervening peaks form a descending channel ("river"). The upper boundary
        // is projected to the latest session; a close above it is the bullish trigger.
        // The measured objective uses the full first-peak-to-third-valley height.
        if (alternating.size >= 6) {
            for (start in 0..(alternating.size - 6)) {
                val formation = alternating.subList(start, start + 6)
                if (formation.map { it.second } != listOf(true, false, true, false, true, false)) continue

                val peak1 = data[formation[0].first].high
                val valley1 = data[formation[1].first].low
                val peak2 = data[formation[2].first].high
                val valley2 = data[formation[3].first].low
                val peak3 = data[formation[4].first].high
                val valley3 = data[formation[5].first].low
                val spacingValid = formation.zipWithNext().all { (a, b) -> b.first - a.first >= 4 }
                val peaksDescending = peak2 < peak1 * 0.995 && peak3 < peak2 * 0.995
                val valleysDescending = valley2 < valley1 * 0.995 && valley3 < valley2 * 0.995
                val overallDecline = (peak1 - valley3) / peak1
                if (!spacingValid || !peaksDescending || !valleysDescending ||
                    overallDecline !in 0.06..0.55) continue

                val firstPeakIndex = formation[0].first
                val thirdPeakIndex = formation[4].first
                val peakSlope = (peak3 - peak1) / (thirdPeakIndex - firstPeakIndex).toDouble()
                if (peakSlope >= 0.0) continue
                val riverAtLast = peak1 + peakSlope * (data.lastIndex - firstPeakIndex)
                if (!riverAtLast.isFinite() || riverAtLast <= valley3) continue

                val distanceToRiverPct = abs(last - riverAtLast) / riverAtLast * 100.0
                if (distanceToRiverPct > 12.0) continue

                val measuredHeight = peak1 - valley3
                val target = riverAtLast + measuredHeight
                if (target <= riverAtLast || target <= last) continue

                out += candidate(
                    "ثلاثة وديان ونهر (Three Valleys and a River)",
                    "صاعد",
                    riverAtLast,
                    target,
                    valley3,
                    last,
                    "يتكوّن النموذج من ثلاثة قيعان متتابعة أدنى من بعضها، تفصل بينها قمم هابطة ترسم مجرى هابطًا (النهر). إغلاق السعر أعلى الحد العلوي الهابط يؤكد الإشارة مبدئيًا. الهدف النظري يُقاس بإضافة ارتفاع التكوين من القمة الأولى إلى القاع الثالث فوق مستوى الاختراق، ويُبطل السيناريو بكسر القاع الثالث."
                ).copy(
                    chartPoints = formation.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                    chartLines = listOf(
                        PatternChartLine(firstPeakIndex, peak1, thirdPeakIndex, peak3, "خط النهر"),
                        PatternChartLine(formation[1].first, valley1, formation[5].first, valley3, "خط الوديان")
                    )
                )
            }
        }

        // Cup-and-handle: validate a broad U-shaped cup, balanced rims and a shallow upper-half handle.
        if (data.size >= 55) {
            val window = data.takeLast(55)
            val cup = window.dropLast(10)
            val handle = window.takeLast(10)
            val leftSection = cup.take(12)
            val middleSection = cup.drop(12).take(21)
            val rightSection = cup.takeLast(12)
            val leftRim = leftSection.maxOf { it.high }
            val rightRim = rightSection.maxOf { it.high }
            val rim = (leftRim + rightRim) / 2.0
            val bottom = middleSection.minOf { it.low }
            val bottomIndex = middleSection.indices.minByOrNull { middleSection[it].low } ?: 10
            val depth = rim - bottom
            val leftCloseAvg = leftSection.map { it.close }.average()
            val centerCloseAvg = middleSection.map { it.close }.average()
            val rightCloseAvg = rightSection.map { it.close }.average()
            val handleLow = handle.minOf { it.low }
            val handleHigh = handle.maxOf { it.high }
            val handleRange = handleHigh - handleLow
            val rimsBalanced = rim > 0.0 && abs(leftRim - rightRim) / rim < 0.07
            val cupDepthValid = depth > rim * 0.08 && depth < rim * 0.40
            val bottomIsCentral = bottomIndex in 4..16
            val roundedShape = centerCloseAvg < leftCloseAvg && centerCloseAvg < rightCloseAvg &&
                centerCloseAvg < rim * 0.94
            val handleInUpperHalf = handleLow > bottom + depth * 0.50 && handleLow < rim * 0.99
            val handleCompact = handleRange < depth * 0.45 && handleHigh < rim * 1.04
            val handleNotRisingSharply = handle.last().close <= handle.first().close * 1.04
            if (rimsBalanced && cupDepthValid && bottomIsCentral && roundedShape &&
                handleInUpperHalf && handleCompact && handleNotRisingSharply) {
                out += candidate("الكوب والعروة", "صاعد", rim, rim + depth, rim - depth, last,
                    "يتخذ السعر شكل كوب ذي قاع مستدير وحافتين متقاربتين، ثم يتراجع قليلًا مكوّنًا عروة صغيرة. يتأكد النموذج باختراق حافة الكوب لأعلى.")
            }
        }
        // Wedges: use chronological swing pivots to validate both boundary slopes and convergence.
        if (data.size >= 30) {
            val startIndex = data.size - 30
            val windowPivots = alternating.filter { it.first >= startIndex }
            val swingHighs = windowPivots.filter { it.second }
            val swingLows = windowPivots.filter { !it.second }
            if (swingHighs.size >= 2 && swingLows.size >= 2) {
                val firstHigh = swingHighs.first()
                val lastHigh = swingHighs.last()
                val firstLow = swingLows.first()
                val lastLow = swingLows.last()
                val highStart = data[firstHigh.first].high
                val highEnd = data[lastHigh.first].high
                val lowStart = data[firstLow.first].low
                val lowEnd = data[lastLow.first].low
                val highSlope = (highEnd - highStart) / (lastHigh.first - firstHigh.first).toDouble()
                val lowSlope = (lowEnd - lowStart) / (lastLow.first - firstLow.first).toDouble()
                val initialWidth = highStart - lowStart
                val finalWidth = highEnd - lowEnd
                val converging = initialWidth > 0.0 && finalWidth > 0.0 &&
                    finalWidth < initialWidth * 0.82
                val enoughSwingSpacing = lastHigh.first - firstHigh.first >= 6 &&
                    lastLow.first - firstLow.first >= 6
                val risingWedge = highSlope > 0.0 && lowSlope > highSlope * 1.10
                val fallingWedge = lowSlope < 0.0 && highSlope < lowSlope * 1.10
                if (converging && enoughSwingSpacing && risingWedge) {
                    val trigger = lowEnd
                    val height = initialWidth.coerceAtLeast(last * 0.03)
                    out += candidate("الوتد الصاعد", "هابط", trigger, trigger - height, highEnd + height, last,
                        "يتحرك السعر صعودًا داخل نطاق يضيق تدريجيًا، ويكون الحد السفلي أكثر ميلًا من العلوي. كسر الحد السفلي يؤكد الإشارة الهابطة.").copy(
                        chartPoints = listOf(firstHigh, firstLow, lastHigh, lastLow).mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                        chartLines = listOf(PatternChartLine(firstHigh.first, highStart, lastHigh.first, highEnd, "الحد العلوي"), PatternChartLine(firstLow.first, lowStart, lastLow.first, lowEnd, "الحد السفلي"))
                    )
                } else if (converging && enoughSwingSpacing && fallingWedge) {
                    val trigger = highEnd
                    val height = initialWidth.coerceAtLeast(last * 0.03)
                    out += candidate("الوتد الهابط", "صاعد", trigger, trigger + height, lowEnd - height, last,
                        "يتحرك السعر هبوطًا داخل نطاق يضيق تدريجيًا حتى تتقارب حدوده. اختراق الحد العلوي يؤكد الإشارة الصاعدة.").copy(
                        chartPoints = listOf(firstHigh, firstLow, lastHigh, lastLow).mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                        chartLines = listOf(PatternChartLine(firstHigh.first, highStart, lastHigh.first, highEnd, "الحد العلوي"), PatternChartLine(firstLow.first, lowStart, lastLow.first, lowEnd, "الحد السفلي"))
                    )
                }
            }
        }
        // Range and triangle validation using contraction, horizontal-boundary tolerance and swing separation.
        val recent = data.takeLast(30)
        val firstHalf = recent.take(15)
        val secondHalf = recent.takeLast(15)
        val ceiling = recent.maxOf { it.high }
        val floor = recent.minOf { it.low }
        val range = ceiling - floor
        if (range > 0.0 && last > 0.0 && range / last < 0.22) {
            val firstHigh = firstHalf.maxOf { it.high }
            val secondHigh = secondHalf.maxOf { it.high }
            val firstLow = firstHalf.minOf { it.low }
            val secondLow = secondHalf.minOf { it.low }
            val upperContraction = firstHigh - secondHigh
            val lowerContraction = secondLow - firstLow
            val upperFlat = abs(secondHigh - firstHigh) / firstHigh < 0.025
            val lowerFlat = abs(secondLow - firstLow) / firstLow < 0.025
            val contracting = upperContraction > range * 0.04 && lowerContraction > range * 0.04
            val higherLows = secondLow > firstLow + range * 0.04
            val lowerHighs = secondHigh < firstHigh - range * 0.04
            val rangePivots = alternating.filter { it.first >= data.size - 30 }
            val pivotHighs = rangePivots.filter { it.second }
            val pivotLows = rangePivots.filter { !it.second }
            val ceilingTouches = pivotHighs.filter {
                data[it.first].high >= ceiling * 0.985
            }.map { it.first }
            val floorTouches = pivotLows.filter {
                data[it.first].low <= floor * 1.015
            }.map { it.first }
            val repeatedCeilingTests = ceilingTouches.size >= 2 &&
                ceilingTouches.zipWithNext().any { (a, b) -> b - a >= 4 }
            val repeatedFloorTests = floorTouches.size >= 2 &&
                floorTouches.zipWithNext().any { (a, b) -> b - a >= 4 }
            val enoughSwings = repeatedCeilingTests && repeatedFloorTests
            val pivotSlopesAvailable = pivotHighs.size >= 2 && pivotLows.size >= 2 &&
                pivotHighs.last().first > pivotHighs.first().first &&
                pivotLows.last().first > pivotLows.first().first
            val upperPivotSlope = if (pivotSlopesAvailable) {
                (data[pivotHighs.last().first].high - data[pivotHighs.first().first].high) /
                    (pivotHighs.last().first - pivotHighs.first().first).toDouble()
            } else 0.0
            val lowerPivotSlope = if (pivotSlopesAvailable) {
                (data[pivotLows.last().first].low - data[pivotLows.first().first].low) /
                    (pivotLows.last().first - pivotLows.first().first).toDouble()
            } else 0.0
            val upperPivotFlat = pivotSlopesAvailable && abs(upperPivotSlope) * 15.0 < range * 0.08
            val lowerPivotFlat = pivotSlopesAvailable && abs(lowerPivotSlope) * 15.0 < range * 0.08
            val ascendingLowerBoundary = pivotSlopesAvailable && lowerPivotSlope * 15.0 > range * 0.08
            val descendingUpperBoundary = pivotSlopesAvailable && upperPivotSlope * 15.0 < -range * 0.08
            if (upperPivotFlat && ascendingLowerBoundary && enoughSwings) {
                out += candidate("المثلث الصاعد", "صاعد", ceiling, ceiling + range, floor - range, last,
                    "تظهر مقاومة أفقية تقريبًا، بينما يرتفع كل قاع عن القاع السابق؛ ما يعني أن ضغط الشراء يزداد. يتأكد النموذج بإغلاق أعلى المقاومة.").copy(
                    chartPoints = (pivotHighs.takeLast(2) + pivotLows.takeLast(2)).sortedBy { it.first }.mapIndexed { i, p -> PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString()) },
                    chartLines = listOf(
                        PatternChartLine(pivotHighs.first().first, data[pivotHighs.first().first].high, pivotHighs.last().first, data[pivotHighs.last().first].high, "المقاومة الأفقية"),
                        PatternChartLine(pivotLows.first().first, data[pivotLows.first().first].low, pivotLows.last().first, data[pivotLows.last().first].low, "الدعم الصاعد")
                    ),
                    bulkowskiFailureRatePct = 17.0,
                    bulkowskiSuccessRatePct = 83.0,
                    bulkowskiStatsNote = "بولونيسكي: سوق صاعد واختراق لأعلى، أكثر من 1,400 حالة؛ النجاح يعني صعود 5% على الأقل"
                )
            } else if (lowerPivotFlat && descendingUpperBoundary && enoughSwings) {
                out += candidate("المثلث الهابط", "هابط", floor, floor - range, ceiling + range, last,
                    "يظهر دعم أفقي تقريبًا، بينما تنخفض كل قمة عن القمة السابقة؛ ما يعني أن ضغط البيع يزداد. يتأكد النموذج بإغلاق أسفل الدعم.")
            } else if (pivotSlopesAvailable && upperPivotSlope < 0.0 && lowerPivotSlope > 0.0 &&
                contracting && pivotHighs.size >= 2 && pivotLows.size >= 2 &&
                pivotHighs.last().first - pivotHighs.first().first >= 8 &&
                pivotLows.last().first - pivotLows.first().first >= 8) {
                // Validate a true symmetrical triangle from pivot-derived boundaries,
                // not merely shrinking half-window extremes.
                val firstHighPivot = pivotHighs.first()
                val lastHighPivot = pivotHighs.last()
                val firstLowPivot = pivotLows.first()
                val lastLowPivot = pivotLows.last()
                val highStartIndex = firstHighPivot.first
                val lowStartIndex = firstLowPivot.first
                val commonStart = maxOf(highStartIndex, lowStartIndex)
                val commonEnd = maxOf(lastHighPivot.first, lastLowPivot.first)
                val upperStartPrice = data[highStartIndex].high
                val lowerStartPrice = data[lowStartIndex].low
                val upperIntercept = upperStartPrice - upperPivotSlope * highStartIndex
                val lowerIntercept = lowerStartPrice - lowerPivotSlope * lowStartIndex
                val widthAtStart = (upperPivotSlope * commonStart + upperIntercept) -
                    (lowerPivotSlope * commonStart + lowerIntercept)
                val widthAtEnd = (upperPivotSlope * commonEnd + upperIntercept) -
                    (lowerPivotSlope * commonEnd + lowerIntercept)
                val intersectionDenominator = upperPivotSlope - lowerPivotSlope
                val apexIndex = if (abs(intersectionDenominator) > 0.0000001)
                    (lowerIntercept - upperIntercept) / intersectionDenominator else Double.NaN
                val upperTouches = pivotHighs.count { pivot ->
                    val linePrice = upperPivotSlope * pivot.first + upperIntercept
                    linePrice > 0.0 && abs(data[pivot.first].high - linePrice) / linePrice <= 0.035
                }
                val lowerTouches = pivotLows.count { pivot ->
                    val linePrice = lowerPivotSlope * pivot.first + lowerIntercept
                    linePrice > 0.0 && abs(data[pivot.first].low - linePrice) / linePrice <= 0.035
                }
                val boundariesConverge = widthAtStart > 0.0 && widthAtEnd > 0.0 &&
                    widthAtEnd < widthAtStart * 0.80
                val apexIsForward = apexIndex.isFinite() && apexIndex > commonEnd &&
                    apexIndex <= data.lastIndex + 35.0
                val touchesValid = upperTouches >= 2 && lowerTouches >= 2
                if (boundariesConverge && apexIsForward && touchesValid) {
                    val upperNow = upperPivotSlope * data.lastIndex + upperIntercept
                    val lowerNow = lowerPivotSlope * data.lastIndex + lowerIntercept
                    val validCurrentChannel = upperNow > lowerNow && lowerNow > 0.0
                    if (validCurrentChannel) {
                        out += candidate("المثلث المتماثل", "محايد", (upperNow + lowerNow) / 2.0,
                            upperNow, lowerNow, last,
                            "تكوّن المثلث من قمم هابطة وقيعان صاعدة تلامس حدّين متقاربين. نقطة الالتقاء مستقبلية، ويظل النموذج محايدًا حتى إغلاق مؤكد خارج أحد الحدين.")
                            .copy(
                                chartPoints = (pivotHighs + pivotLows).sortedBy { it.first }.mapIndexed { i, p ->
                                    PatternChartPoint(p.first, if (p.second) data[p.first].high else data[p.first].low, (i + 1).toString())
                                },
                                chartLines = listOf(
                                    PatternChartLine(firstHighPivot.first, upperStartPrice, lastHighPivot.first,
                                        data[lastHighPivot.first].high, "الحد العلوي الهابط"),
                                    PatternChartLine(firstLowPivot.first, lowerStartPrice, lastLowPivot.first,
                                        data[lastLowPivot.first].low, "الحد السفلي الصاعد")
                                )
                            )
                    }
                }
            } else if (upperPivotFlat && lowerPivotFlat && enoughSwings) {
                out += candidate("المستطيل (النطاق)", "محايد", ceiling, ceiling + range, floor - range, last,
                    "يتحرك السعر بين حد علوي وحد سفلي شبه أفقيين، مع تكرار اختبار كل حد. يظل الاتجاه غير محدد حتى يغلق السعر خارج النطاق.")
            }
        }
        // Flags: require a strong directional pole and a compact, counter-trend or sideways pause.
        if (data.size >= 35) {
            val window = data.takeLast(35)
            val pole = window.take(25)
            val pause = window.takeLast(10)
            val poleStart = pole.first().close
            val poleEnd = pole.last().close
            val poleMove = abs(poleEnd - poleStart)
            val poleRange = pole.maxOf { it.high } - pole.minOf { it.low }
            val pauseHigh = pause.maxOf { it.high }
            val pauseLow = pause.minOf { it.low }
            val pauseRange = pauseHigh - pauseLow
            val poleAverageVolume = pole.map { it.volume }.average()
            val pauseAverageVolume = pause.map { it.volume }.average()
            val volumeContractionValid = poleAverageVolume <= 0.0 || pauseAverageVolume <= 0.0 ||
                pauseAverageVolume <= poleAverageVolume * 0.95
            val pauseFirstMid = (pause.take(5).maxOf { it.high } + pause.take(5).minOf { it.low }) / 2.0
            val pauseLastMid = (pause.takeLast(5).maxOf { it.high } + pause.takeLast(5).minOf { it.low }) / 2.0
            val pauseSlope = pauseLastMid - pauseFirstMid
            val poleStrong = poleStart > 0.0 && poleMove / poleStart >= 0.08 &&
                poleRange > 0.0 && poleMove / poleRange >= 0.55
            val compactPause = poleRange > 0.0 && pauseRange / poleRange <= 0.55
            if (poleStrong && compactPause && volumeContractionValid && poleEnd > poleStart &&
                pauseSlope <= pauseRange * 0.35 && pause.last().close > poleStart) {
                val trigger = pauseHigh
                out += candidate("العلم الصاعد", "صاعد", trigger, trigger + poleMove, pauseLow, last,
                    "يرتفع السعر بقوة (السارية)، ثم يتحرك في نطاق ضيق أو يتراجع قليلًا (العلم). اختراق أعلى النطاق يؤكد النموذج، والهدف النظري يساوي طول السارية.")
            } else if (poleStrong && compactPause && volumeContractionValid && poleEnd < poleStart &&
                pauseSlope >= -pauseRange * 0.35 && pause.last().close < poleStart) {
                val trigger = pauseLow
                out += candidate("العلم الهابط", "هابط", trigger, trigger - poleMove, pauseHigh, last,
                    "يهبط السعر بقوة (السارية)، ثم يتحرك في نطاق ضيق أو يرتد قليلًا (العلم). كسر أسفل النطاق يؤكد النموذج، والهدف النظري يساوي طول السارية.")
            }
        }
        // High-tight flag: exceptional advance followed by a shallow, compact consolidation.
        if (data.size >= 45) {
            val window = data.takeLast(45)
            val pole = window.take(30)
            val pause = window.takeLast(15)
            val poleStart = pole.first().close
            val poleEnd = pole.last().close
            val poleHigh = pole.maxOf { it.high }
            val poleMove = poleHigh - poleStart
            val pauseHigh = pause.maxOf { it.high }
            val pauseLow = pause.minOf { it.low }
            val pauseRange = pauseHigh - pauseLow
            val poleAverageVolume = pole.map { it.volume }.average()
            val pauseAverageVolume = pause.map { it.volume }.average()
            val volumeContractionValid = poleAverageVolume <= 0.0 || pauseAverageVolume <= 0.0 ||
                pauseAverageVolume <= poleAverageVolume * 0.95
            val retracement = if (poleMove > 0.0) (poleHigh - pauseLow) / poleMove else 1.0
            val advancePct = if (poleStart > 0.0) poleMove / poleStart else 0.0
            val pauseContained = pauseHigh <= poleHigh * 1.03 &&
                pauseLow > poleStart + poleMove * 0.70
            val compactPause = poleMove > 0.0 && pauseRange <= poleMove * 0.35
            if (advancePct >= 0.90 && poleEnd > poleStart && volumeContractionValid &&
                retracement in 0.0..0.30 && pauseContained && compactPause &&
                pause.last().close > poleStart + poleMove * 0.65) {
                val trigger = pauseHigh
                out += candidate("العلم الصاعد عالي الشدّة (High-Tight Flag)", "صاعد",
                    trigger, trigger + poleMove, pauseLow, last,
                    "ارتفاع استثنائي يقارب 90% أو أكثر خلال مرحلة السارية، يتبعه تماسك ضحل لا يسترد أكثر من 30% من الاندفاع؛ اختراق قمة التماسك يؤكد النموذج.")
            }
        }
        // Additional formations: channel, broadening, pennant and rounded bases.
        if (data.size >= 40) {
            val channelPivots = alternating.filter { it.first >= data.size - 40 }
            val channelHighs = channelPivots.filter { it.second }
            val channelLows = channelPivots.filter { !it.second }
            if (channelHighs.size >= 2 && channelLows.size >= 2) {
                val firstHighPivot = channelHighs.first()
                val lastHighPivot = channelHighs.last()
                val firstLowPivot = channelLows.first()
                val lastLowPivot = channelLows.last()
                val upper1 = data[firstHighPivot.first].high
                val upper2 = data[lastHighPivot.first].high
                val lower1 = data[firstLowPivot.first].low
                val lower2 = data[lastLowPivot.first].low
                val highBars = lastHighPivot.first - firstHighPivot.first
                val lowBars = lastLowPivot.first - firstLowPivot.first
                val upperSlope = if (highBars > 0) (upper2 - upper1) / highBars.toDouble() else 0.0
                val lowerSlope = if (lowBars > 0) (lower2 - lower1) / lowBars.toDouble() else 0.0
                val initialWidth = upper1 - lower1
                val finalWidth = upper2 - lower2
                val averageWidth = (initialWidth + finalWidth) / 2.0
                val slopeDifference = abs(upperSlope - lowerSlope) * 20.0
                val parallelBoundaries = initialWidth > 0.0 && finalWidth > 0.0 &&
                    slopeDifference < averageWidth * 0.18
                val stableWidth = initialWidth > 0.0 && finalWidth / initialWidth in 0.70..1.30
                val enoughSpan = highBars >= 8 && lowBars >= 8
                val risingChannel = upperSlope > 0.0 && lowerSlope > 0.0 &&
                    (upperSlope + lowerSlope) / 2.0 > 0.0
                val fallingChannel = upperSlope < 0.0 && lowerSlope < 0.0 &&
                    (upperSlope + lowerSlope) / 2.0 < 0.0
                val channelValid = parallelBoundaries && stableWidth && enoughSpan
                if (channelValid && risingChannel) {
                    out += candidate("القناة الصاعدة","صاعد",upper2,upper2+averageWidth,lower2-averageWidth,last,
                        "قمم وقيعان محورية تصعد بميول متقاربة وتحافظ على عرض القناة؛ تجاوز الحد العلوي هو مستوى التفعيل المرجعي.")
                } else if (channelValid && fallingChannel) {
                    out += candidate("القناة الهابطة","هابط",lower2,lower2-averageWidth,upper2+averageWidth,last,
                        "قمم وقيعان محورية تهبط بميول متقاربة وتحافظ على عرض القناة؛ كسر الحد السفلي هو مستوى التفعيل المرجعي.")
                }
            }
            val broadeningPivots = alternating.filter { it.first >= data.size - 40 }
            val broadeningHighs = broadeningPivots.filter { it.second }
            val broadeningLows = broadeningPivots.filter { !it.second }
            if (broadeningHighs.size >= 3 && broadeningLows.size >= 3) {
                val highValues = broadeningHighs.map { data[it.first].high }
                val lowValues = broadeningLows.map { data[it.first].low }
                val highsExpand = highValues.zipWithNext().count { (a, b) -> b > a * 1.002 } >= 2
                val lowsExpand = lowValues.zipWithNext().count { (a, b) -> b < a * 0.998 } >= 2
                val highSpan = broadeningHighs.last().first - broadeningHighs.first().first
                val lowSpan = broadeningLows.last().first - broadeningLows.first().first
                val pivotSpacingValid = highSpan >= 8 && lowSpan >= 8
                val pivotRange = highValues.last() - lowValues.last()
                val priorPivotRange = highValues.first() - lowValues.first()
                val expansionValid = priorPivotRange > 0.0 &&
                    pivotRange > priorPivotRange * 1.15
                if (highsExpand && lowsExpand && pivotSpacingValid && expansionValid) {
                    out += candidate("التشكيل المتسع (Broadening)", "محايد",
                        highValues.last(), highValues.last() + pivotRange,
                        lowValues.last() - pivotRange, last,
                        "يتسع نطاق حركة السعر؛ القمم تصبح أعلى والقيعان أدنى، وتزداد المسافة بين الحدين. لا يتحدد الاتجاه إلا بعد اختراق أو كسر واضح.")
                }
            }
        }
        if (data.size >= 35) {
            val windowStart = data.size - 35
            val window = data.takeLast(35)
            val pole = window.take(22)
            val pause = window.takeLast(13)
            val pauseStart = windowStart + 22
            val poleStart = pole.first().close
            val poleEnd = pole.last().close
            val poleMove = abs(poleEnd - poleStart)
            val pauseHigh = pause.maxOf { it.high }
            val pauseLow = pause.minOf { it.low }
            val pauseWidth = pauseHigh - pauseLow
            val poleAverageVolume = pole.map { it.volume }.average()
            val pauseAverageVolume = pause.map { it.volume }.average()
            // Volume contraction supports continuation; skip this filter when volume is unavailable.
            val volumeContractionValid = poleAverageVolume <= 0.0 || pauseAverageVolume <= 0.0 ||
                pauseAverageVolume <= poleAverageVolume * 0.95
            val pauseHighPivots = alternating.filter { it.first >= pauseStart && it.second }
            val pauseLowPivots = alternating.filter { it.first >= pauseStart && !it.second }
            val upperConverges = pauseHighPivots.size >= 2 &&
                data[pauseHighPivots.last().first].high < data[pauseHighPivots.first().first].high
            val lowerConverges = pauseLowPivots.size >= 2 &&
                data[pauseLowPivots.last().first].low > data[pauseLowPivots.first().first].low
            val pivotSpacingValid = pauseHighPivots.size >= 2 && pauseLowPivots.size >= 2 &&
                pauseHighPivots.last().first - pauseHighPivots.first().first >= 3 &&
                pauseLowPivots.last().first - pauseLowPivots.first().first >= 3
            val poleStrong = poleStart > 0.0 && poleMove / poleStart >= 0.08 &&
                poleMove / (pole.maxOf { it.high } - pole.minOf { it.low }).coerceAtLeast(poleStart * 0.001) >= 0.50
            val pennantCompact = poleMove > 0.0 && pauseWidth / poleMove in 0.08..0.55
            val pennantShape = upperConverges && lowerConverges && pivotSpacingValid &&
                pauseWidth > 0.0
            val bullishPoleRange = (pole.maxOf { it.high } - poleStart).coerceAtLeast(0.0)
            val bearishPoleRange = (poleStart - pole.minOf { it.low }).coerceAtLeast(0.0)
            val bullishRetracement = if (bullishPoleRange > 0.0)
                (pole.maxOf { it.high } - pauseLow) / bullishPoleRange else 1.0
            val bearishRetracement = if (bearishPoleRange > 0.0)
                (pauseHigh - pole.minOf { it.low }) / bearishPoleRange else 1.0
            val bullishPauseValid = bullishRetracement in 0.0..0.50 &&
                pause.last().close > poleStart + bullishPoleRange * 0.50
            val bearishPauseValid = bearishRetracement in 0.0..0.50 &&
                pause.last().close < poleStart - bearishPoleRange * 0.50
            if (poleStrong && pennantCompact && pennantShape && volumeContractionValid &&
                poleEnd > poleStart && bullishPauseValid) {
                out += candidate("الراية الصاعدة (Pennant)", "صاعد", pauseHigh,
                    pauseHigh + poleMove, pauseLow, last,
                    "سارية صاعدة قوية يعقبها مثلث تماسك متقارب مع انكماش حجم التداول أثناء التماسك عند توافر بياناته؛ الاختراق أعلى الراية يفعّل هدف طول السارية.")
            } else if (poleStrong && pennantCompact && pennantShape && volumeContractionValid &&
                poleEnd < poleStart && bearishPauseValid) {
                out += candidate("الراية الهابطة (Pennant)", "هابط", pauseLow,
                    pauseLow - poleMove, pauseHigh, last,
                    "سارية هابطة قوية يعقبها مثلث تماسك متقارب مع انكماش حجم التداول أثناء التماسك عند توافر بياناته؛ الكسر أسفل الراية يفعّل هدف طول السارية.")
            }
        }
        // Rounded bottom/top: validate a gradual five-stage curve, central extreme and balanced rims.
        if (data.size >= 60) {
            val base = data.takeLast(60)
            val sections = (0 until 5).map { i -> base.drop(i * 12).take(12) }
            val sectionAvg = sections.map { it.map(Candle::close).average() }
            val leftRim = base.take(12).maxOf { it.high }
            val rightRim = base.takeLast(12).maxOf { it.high }
            val bottom = base.drop(12).take(36).minOf { it.low }
            val bottomIndex = base.drop(12).take(36).indices.minByOrNull { base[12 + it].low } ?: 18
            val rim = (leftRim + rightRim) / 2.0
            val depth = rim - bottom
            val rimsBalanced = rim > 0.0 && abs(leftRim - rightRim) / rim <= 0.08
            val bottomCentral = bottomIndex in 8..27
            val depthValid = depth > rim * 0.07 && depth < rim * 0.35
            val bowlCurve = sectionAvg[0] > sectionAvg[1] &&
                sectionAvg[1] > sectionAvg[2] * 0.985 &&
                sectionAvg[3] > sectionAvg[2] * 0.985 &&
                sectionAvg[4] > sectionAvg[3] &&
                sectionAvg[2] < sectionAvg[0] * 0.94 &&
                sectionAvg[2] < sectionAvg[4] * 0.94
            val recovery = sectionAvg[4] >= sectionAvg[0] * 0.88 &&
                base.takeLast(8).last().close > base.takeLast(8).first().close
            if (rimsBalanced && bottomCentral && depthValid && bowlCurve && recovery) {
                out += candidate("القاع المستدير (قاعدة صحن)", "صاعد", rim, rim + depth, rim - depth, last,
                    "يتكوّن قاع مستدير تدريجيًا، ثم يتعافى السعر حتى يقترب من مستوى بداية الهبوط. اختراق هذه الحافة يؤكد النموذج.")
            }

            val leftCeiling = base.take(12).minOf { it.low }
            val rightCeiling = base.takeLast(12).minOf { it.low }
            val top = base.drop(12).take(36).maxOf { it.high }
            val topIndex = base.drop(12).take(36).indices.maxByOrNull { base[12 + it].high } ?: 18
            val ceiling = (leftCeiling + rightCeiling) / 2.0
            val topHeight = top - ceiling
            val ceilingsBalanced = ceiling > 0.0 && abs(leftCeiling - rightCeiling) / ceiling <= 0.08
            val topCentral = topIndex in 8..27
            val heightValid = topHeight > ceiling * 0.07 && topHeight < ceiling * 0.35
            val domeCurve = sectionAvg[0] < sectionAvg[1] &&
                sectionAvg[1] < sectionAvg[2] * 1.015 &&
                sectionAvg[3] < sectionAvg[2] * 1.015 &&
                sectionAvg[4] < sectionAvg[3] &&
                sectionAvg[2] > sectionAvg[0] * 1.06 &&
                sectionAvg[2] > sectionAvg[4] * 1.06
            val weakening = sectionAvg[4] <= sectionAvg[0] * 1.12 &&
                base.takeLast(8).last().close < base.takeLast(8).first().close
            if (ceilingsBalanced && topCentral && heightValid && domeCurve && weakening) {
                out += candidate("القمة المستديرة", "هابط", ceiling, ceiling - topHeight, ceiling + topHeight, last,
                    "تتكوّن قمة مستديرة تدريجيًا، ثم يبدأ السعر في التراجع نحو مستوى الدعم. كسر هذا الدعم يؤكد النموذج.")
            }
        }
        if (data.size >= 30) {
            val w=data.takeLast(30); val early=w.take(15); val late=w.takeLast(15)
            val eH=early.maxOf{it.high}; val eL=early.minOf{it.low}; val lH=late.maxOf{it.high}; val lL=late.minOf{it.low}
            if (eH>0 && eL>0 && lH>eH*1.02 && lL>eL*1.02 && (lH-lL)>(eH-eL)*1.10) {
                out += candidate("التشكيل المتسع الصاعد","صاعد",lH,lH+(lH-lL),lL,last,
                    "يتسع نطاق التداول بينما تتحرك حدوده إلى أعلى. اختراق الحد العلوي قد يدعم استمرار الصعود، لكنه يحتاج إلى تأكيد بالإغلاق.")
            } else if (eH>0 && lH<eH*.98 && lL<eL*.98 && (lH-lL)>(eH-eL)*1.10) {
                out += candidate("التشكيل المتسع الهابط","هابط",lL,lL-(lH-lL),lH,last,
                    "يتسع نطاق التداول بينما تتحرك حدوده إلى أسفل. كسر الحد السفلي قد يدعم استمرار الهبوط، لكنه يحتاج إلى تأكيد بالإغلاق.")
            }
        }
        // Diamond reversals: require expanding then contracting swing boundaries and a prior trend.
        if (data.size >= 50) {
            val d = data.takeLast(50)
            val offset = data.size - d.size
            val diamondPivots = alternating.filter { it.first >= offset }
            val pivotHighs = diamondPivots.filter { it.second }
            val pivotLows = diamondPivots.filter { !it.second }
            if (pivotHighs.size >= 3 && pivotLows.size >= 3) {
                val firstHighs = pivotHighs.take(2).map { data[it.first].high }
                val lastHighs = pivotHighs.takeLast(2).map { data[it.first].high }
                val firstLows = pivotLows.take(2).map { data[it.first].low }
                val lastLows = pivotLows.takeLast(2).map { data[it.first].low }
                val highExpansion = firstHighs.last() > firstHighs.first() * 1.005
                val lowExpansion = firstLows.last() < firstLows.first() * 0.995
                val highContraction = lastHighs.last() < lastHighs.first() * 0.995
                val lowContraction = lastLows.last() > lastLows.first() * 1.005
                val firstRange = d.take(18).let { it.maxOf { c -> c.high } - it.minOf { c -> c.low } }
                val middleRange = d.drop(12).take(26).let { it.maxOf { c -> c.high } - it.minOf { c -> c.low } }
                val finalRange = d.takeLast(12).let { it.maxOf { c -> c.high } - it.minOf { c -> c.low } }
                val rangeShape = firstRange > 0.0 && middleRange > firstRange * 1.10 &&
                    finalRange < middleRange * 0.82
                val enoughSpacing = pivotHighs.last().first - pivotHighs.first().first >= 12 &&
                    pivotLows.last().first - pivotLows.first().first >= 12
                val highValues = pivotHighs.map { data[it.first].high }
                val lowValues = pivotLows.map { data[it.first].low }
                val expandedThenContracted = highExpansion && lowExpansion &&
                    highContraction && lowContraction &&
                    highValues.maxOrNull()!! > firstHighs.maxOrNull()!! * 1.015 &&
                    lowValues.minOrNull()!! < firstLows.minOrNull()!! * 0.985
                val prior = d.take(12)
                val priorUp = prior.last().close > prior.first().close * 1.04
                val priorDown = prior.last().close < prior.first().close * 0.96
                val shapeValid = rangeShape && enoughSpacing && expandedThenContracted
                if (shapeValid && priorUp) {
                    val trigger = d.takeLast(12).minOf { it.low }
                    val invalidation = d.takeLast(12).maxOf { it.high }
                    val height = (middleRange * 0.70).coerceAtLeast(last * 0.025)
                    out += candidate("الماسية القمة (Diamond Top)", "هابط", trigger,
                        trigger - height, invalidation, last,
                        "اتساع موثق بقمم أعلى وقيعان أدنى ثم انكماش بقمم أدنى وقيعان أعلى بعد اتجاه صاعد؛ كسر قاع التكوين يؤكد الانعكاس.")
                } else if (shapeValid && priorDown) {
                    val trigger = d.takeLast(12).maxOf { it.high }
                    val invalidation = d.takeLast(12).minOf { it.low }
                    val height = (middleRange * 0.70).coerceAtLeast(last * 0.025)
                    out += candidate("الماسية القاع (Diamond Bottom)", "صاعد", trigger,
                        trigger + height, invalidation, last,
                        "اتساع موثق بقمم أعلى وقيعان أدنى ثم انكماش بقمم أدنى وقيعان أعلى بعد اتجاه هابط؛ اختراق قمة التكوين يؤكد الانعكاس.")
                }
            }
        }
        // Measured Move: require a clear impulse, a controlled retracement, and a lower/higher correction pivot.
        if (alternating.size >= 4) {
            val q = alternating.takeLast(4)
            val values = q.map { if (it.second) data[it.first].high else data[it.first].low }
            val spacingValid = q.zipWithNext().all { (a, b) -> b.first - a.first >= 3 }
            val bullishShape = q.map { it.second } == listOf(false, true, false, true)
            val bearishShape = q.map { it.second } == listOf(true, false, true, false)
            if (spacingValid && bullishShape) {
                val a = values[0]; val b = values[1]; val c = values[2]; val d = values[3]
                val impulse = b - a
                val retracement = if (impulse > 0.0) (b - c) / impulse else 0.0
                val correctionRecovery = if (impulse > 0.0) (d - c) / impulse else 0.0
                val impulseDuration = q[1].first - q[0].first
                val correctionDuration = q[3].first - q[2].first
                val validImpulse = impulse > last * 0.06 && impulseDuration >= 4
                val validCorrection = retracement in 0.25..0.65 &&
                    correctionRecovery in 0.15..0.75 && c > a && d < b
                val balancedTiming = correctionDuration >= 3 &&
                    correctionDuration <= impulseDuration * 2
                if (validImpulse && validCorrection && balancedTiming) {
                    out += candidate("الحركة المقاسة الصاعدة (Measured Move)", "صاعد", b,
                        b + impulse, c, last,
                        "يتحرك السعر صعودًا من A إلى B، ثم يصحح إلى C قبل محاولة استكمال الصعود نحو D. تجاوز القمة B يؤكد الاستمرار، والهدف النظري يساوي طول الموجة AB.")
                }
            } else if (spacingValid && bearishShape) {
                val a = values[0]; val b = values[1]; val c = values[2]; val d = values[3]
                val impulse = a - b
                val retracement = if (impulse > 0.0) (c - b) / impulse else 0.0
                val correctionDecline = if (impulse > 0.0) (c - d) / impulse else 0.0
                val impulseDuration = q[1].first - q[0].first
                val correctionDuration = q[3].first - q[2].first
                val validImpulse = impulse > last * 0.06 && impulseDuration >= 4
                val validCorrection = retracement in 0.25..0.65 &&
                    correctionDecline in 0.15..0.75 && c < a && d > b
                val balancedTiming = correctionDuration >= 3 &&
                    correctionDuration <= impulseDuration * 2
                if (validImpulse && validCorrection && balancedTiming) {
                    out += candidate("الحركة المقاسة الهابطة (Measured Move)", "هابط", b,
                        b - impulse, c, last,
                        "يتحرك السعر هبوطًا من A إلى B، ثم يرتد إلى C قبل محاولة استكمال الهبوط نحو D. كسر القاع B يؤكد الاستمرار، والهدف النظري يساوي طول الموجة AB.")
                }
            }
        }
        if (data.size >= 45) {
            val w = data.takeLast(45)
            val first = w.take(22)
            val second = w.takeLast(23)
            val firstVol = first.map { it.volume }.average()
            val secondVol = second.map { it.volume }.average()
            val range = w.maxOf { it.high } - w.minOf { it.low }
            // A quiet consolidation followed by a close outside the range and a volume pickup.
            if (firstVol > 0.0 && secondVol > 0.0 && secondVol < firstVol * 1.35 && range > last * 0.025) {
                val priorBreakoutBars = second.dropLast(1)
                val priorBreakoutVolume = priorBreakoutBars.map { it.volume }.average()
                val breakoutVolume = second.last().volume
                // Volume confirmation is optional when the feed has no usable volume values.
                val breakoutVolumeValid = priorBreakoutVolume <= 0.0 || breakoutVolume <= 0.0 ||
                    breakoutVolume >= priorBreakoutVolume * 1.10
                val localHigh = priorBreakoutBars.maxOf { it.high }
                val localLow = priorBreakoutBars.minOf { it.low }
                if (last > localHigh && breakoutVolumeValid) out += candidate("اختراق نطاق التماسك", "صاعد", localHigh,
                    localHigh + range * 0.65, localLow, last,
                    "تماسك نسبي ثم إغلاق أعلى سقف الجزء السابق مع تحسن حجم شمعة الاختراق عند توافر بياناته.")
                else if (last < localLow && breakoutVolumeValid) out += candidate("كسر نطاق التماسك", "هابط", localLow,
                    localLow - range * 0.65, localHigh, last,
                    "تماسك نسبي ثم إغلاق أسفل أرضية الجزء السابق مع تحسن حجم شمعة الكسر عند توافر بياناته.")
            }
        }
        // Adam/Eve formations: require a prior trend, balanced retests and measurable sharp/rounded shapes.
        val adamEvePivots = alternating.takeLast(3)
        if (adamEvePivots.size == 3 &&
            adamEvePivots[0].second && !adamEvePivots[1].second && adamEvePivots[2].second) {
            val firstIndex = adamEvePivots[0].first
            val valleyIndex = adamEvePivots[1].first
            val secondIndex = adamEvePivots[2].first
            val firstTop = data[firstIndex].high
            val valley = data[valleyIndex].low
            val secondTop = data[secondIndex].high
            val averageTop = (firstTop + secondTop) / 2.0
            val height = averageTop - valley
            val prior = data.take(firstIndex).takeLast(8)
            val priorUptrend = prior.size >= 6 && prior.last().close > prior.first().close * 1.04
            val firstShapeCount = (maxOf(0, firstIndex - 4)..minOf(data.lastIndex, firstIndex + 4))
                .count { data[it].high >= firstTop * 0.985 }
            val secondShapeCount = (maxOf(0, secondIndex - 4)..minOf(data.lastIndex, secondIndex + 4))
                .count { data[it].high >= secondTop * 0.985 }
            val firstIsAdam = firstShapeCount <= 2
            val secondIsAdam = secondShapeCount <= 2
            val firstIsEve = firstShapeCount >= 3
            val secondIsEve = secondShapeCount >= 3
            val spacingValid = secondIndex - firstIndex in 7..35 &&
                valleyIndex - firstIndex >= 3 && secondIndex - valleyIndex >= 3
            val topsBalanced = abs(firstTop - secondTop) / averageTop < 0.045
            val valleyDepthValid = height > averageTop * 0.035
            if (priorUptrend && spacingValid && topsBalanced && valleyDepthValid &&
                (firstIsAdam || firstIsEve) && (secondIsAdam || secondIsEve)) {
                val name = when {
                    firstIsAdam && secondIsEve -> "قمة آدم وحواء (Adam & Eve Top)"
                    firstIsEve && secondIsAdam -> "قمة حواء وآدم (Eve & Adam Top)"
                    firstIsAdam && secondIsAdam -> "قمتا آدم (Adam-Adam Top)"
                    else -> "قمتا حواء (Eve-Eve Top)"
                }
                out += candidate(name, "هابط", valley, valley - height, valley + height, last,
                    "يظهر النموذج بعد صعود ويتكوّن من قمتين: قمة حادة (آدم) وأخرى مستديرة أو ممتدة (حواء). يتأكد الهبوط بكسر القاع بين القمتين.")
            }
        }
        if (adamEvePivots.size == 3 &&
            !adamEvePivots[0].second && adamEvePivots[1].second && !adamEvePivots[2].second) {
            val firstIndex = adamEvePivots[0].first
            val peakIndex = adamEvePivots[1].first
            val secondIndex = adamEvePivots[2].first
            val firstBottom = data[firstIndex].low
            val peak = data[peakIndex].high
            val secondBottom = data[secondIndex].low
            val averageBottom = (firstBottom + secondBottom) / 2.0
            val height = peak - averageBottom
            val prior = data.take(firstIndex).takeLast(8)
            val priorDowntrend = prior.size >= 6 && prior.last().close < prior.first().close * 0.96
            val firstShapeCount = (maxOf(0, firstIndex - 4)..minOf(data.lastIndex, firstIndex + 4))
                .count { data[it].low <= firstBottom * 1.015 }
            val secondShapeCount = (maxOf(0, secondIndex - 4)..minOf(data.lastIndex, secondIndex + 4))
                .count { data[it].low <= secondBottom * 1.015 }
            val firstIsAdam = firstShapeCount <= 2
            val secondIsAdam = secondShapeCount <= 2
            val firstIsEve = firstShapeCount >= 3
            val secondIsEve = secondShapeCount >= 3
            val spacingValid = secondIndex - firstIndex in 7..35 &&
                peakIndex - firstIndex >= 3 && secondIndex - peakIndex >= 3
            val bottomsBalanced = abs(firstBottom - secondBottom) / averageBottom < 0.045
            val peakHeightValid = height > averageBottom * 0.035
            if (priorDowntrend && spacingValid && bottomsBalanced && peakHeightValid &&
                (firstIsAdam || firstIsEve) && (secondIsAdam || secondIsEve)) {
                val name = when {
                    firstIsAdam && secondIsEve -> "قاع آدم وحواء (Adam & Eve Bottom)"
                    firstIsEve && secondIsAdam -> "قاع حواء وآدم (Eve & Adam Bottom)"
                    firstIsAdam && secondIsAdam -> "قاعا آدم (Adam-Adam Bottom)"
                    else -> "قاعا حواء (Eve-Eve Bottom)"
                }
                out += candidate(name, "صاعد", peak, peak + height, peak - height, last,
                    "يظهر النموذج بعد هبوط ويتكوّن من قاعين: قاع حاد (آدم) وآخر مستدير أو ممتد (حواء). يتأكد الصعود باختراق القمة بين القاعين.")
            }
        }
        // V-shaped reversals: require two meaningful impulse legs and a compact turning point.
        if (data.size >= 25) {
            val v = data.takeLast(25)
            val lowIndex = v.indices.minByOrNull { v[it].low } ?: 12
            if (lowIndex in 5..19) {
                val low = v[lowIndex].low
                val leftHigh = v.take(lowIndex).maxOfOrNull { it.high } ?: low
                val rightHigh = v.drop(lowIndex + 1).maxOfOrNull { it.high } ?: low
                val leftMove = (leftHigh - low) / low.coerceAtLeast(0.000001)
                val rightMove = (rightHigh - low) / low.coerceAtLeast(0.000001)
                val leftBars = lowIndex
                val rightBars = v.lastIndex - lowIndex
                val legBalance = minOf(leftBars, rightBars).toDouble() /
                    maxOf(leftBars, rightBars).coerceAtLeast(1)
                val recoveryStart = v.getOrNull(lowIndex + 1)?.close ?: low
                val recentRecovery = v.takeLast(5).first().close
                if (leftMove >= 0.07 && rightMove >= 0.06 &&
                    legBalance >= 0.30 && last >= low * 1.06 &&
                    last > recentRecovery && recoveryStart > low * 1.01) {
                    val trigger = maxOf(leftHigh, rightHigh)
                    val height = trigger - low
                    if (height > 0.0) {
                        out += candidate("القاع حرف V (V Bottom)", "صاعد", trigger, trigger + height, low, last,
                            "يهبط السعر بسرعة إلى قاع واضح ثم يرتد بسرعة، مع مقارنة قوة الهبوط بالارتداد ومدتهما. يتأكد النموذج باختراق المقاومة.")
                    }
                }
            }

            val highIndex = v.indices.maxByOrNull { v[it].high } ?: 12
            if (highIndex in 5..19) {
                val top = v[highIndex].high
                val leftLow = v.take(highIndex).minOfOrNull { it.low } ?: top
                val rightLow = v.drop(highIndex + 1).minOfOrNull { it.low } ?: top
                val leftMove = (top - leftLow) / top.coerceAtLeast(0.000001)
                val rightMove = (top - rightLow) / top.coerceAtLeast(0.000001)
                val leftBars = highIndex
                val rightBars = v.lastIndex - highIndex
                val legBalance = minOf(leftBars, rightBars).toDouble() /
                    maxOf(leftBars, rightBars).coerceAtLeast(1)
                val declineStart = v.getOrNull(highIndex + 1)?.close ?: top
                val recentDecline = v.takeLast(5).first().close
                if (leftMove >= 0.07 && rightMove >= 0.06 &&
                    legBalance >= 0.30 && last <= top * 0.94 &&
                    last < recentDecline && declineStart < top * 0.99) {
                    val trigger = minOf(leftLow, rightLow)
                    val height = top - trigger
                    if (height > 0.0) {
                        out += candidate("القمة حرف V المقلوب (Inverted V)", "هابط", trigger, trigger - height, top, last,
                            "يصعد السعر بسرعة إلى قمة واضحة ثم يهبط بسرعة، مع مقارنة قوة الصعود بالهبوط ومدتهما. يتأكد النموذج بكسر الدعم.")
                    }
                }
            }
        }
        // Pipe bottom/top: strong opposite candles after a clear trend, at a meaningful extreme.
        if (data.size >= 30) {
            val p = data.takeLast(30)
            val a = p[p.size - 2]
            val b = p.last()
            val prior = p.dropLast(2)
            val bodyA = abs(a.close - a.open)
            val bodyB = abs(b.close - b.open)
            val avgRange = prior.takeLast(20).map { it.high - it.low }.average()
                .coerceAtLeast(last * 0.001)
            val rangeA = (a.high - a.low).coerceAtLeast(last * 0.001)
            val rangeB = (b.high - b.low).coerceAtLeast(last * 0.001)
            val closePositionA = (a.close - a.low) / rangeA
            val closePositionB = (b.close - b.low) / rangeB
            val priorStart = prior.first().close
            val priorEnd = prior.last().close
            val priorLow = prior.minOf { it.low }
            val priorHigh = prior.maxOf { it.high }
            val pairLow = minOf(a.low, b.low)
            val pairHigh = maxOf(a.high, b.high)
            val strongCandles = bodyA >= avgRange * 1.0 && bodyB >= avgRange * 1.0 &&
                rangeA >= avgRange * 1.15 && rangeB >= avgRange * 1.15

            val bearishTrend = priorStart > 0.0 && priorEnd < priorStart * 0.95
            val bullishTrend = priorStart > 0.0 && priorEnd > priorStart * 1.05

            if (bearishTrend && a.close < a.open && b.close > b.open &&
                strongCandles && closePositionA <= 0.35 && closePositionB >= 0.65 &&
                pairLow <= priorLow * 1.025) {
                val trigger = pairHigh
                val height = trigger - pairLow
                if (height > 0.0) {
                    out += candidate("القاع الأنبوبي (Pipe Bottom)", "صاعد", trigger, trigger + height, pairLow, last,
                        "اتجاه هابط سابق أعقبته شمعتان قويتان متعاكستان قرب القاع؛ إغلاق الشمعة الثانية قرب أعلاها. التأكيد باختراق أعلى الشمعتين.")
                }
            }

            if (bullishTrend && a.close > a.open && b.close < b.open &&
                strongCandles && closePositionA >= 0.65 && closePositionB <= 0.35 &&
                pairHigh >= priorHigh * 0.975) {
                val trigger = pairLow
                val height = pairHigh - trigger
                if (height > 0.0) {
                    out += candidate("القمة الأنبوبية (Pipe Top)", "هابط", trigger, trigger - height, pairHigh, last,
                        "اتجاه صاعد سابق أعقبته شمعتان قويتان متعاكستان قرب القمة؛ إغلاق الشمعة الثانية قرب أدناها. التأكيد بكسر أدنى الشمعتين.")
                }
            }
        }
        // Three Drives: require progressive geometry, balanced reaction legs and comparable timing.
        if (alternating.size >= 6) {
            val q = alternating.takeLast(6)
            val vals = q.map { if (it.second) data[it.first].high else data[it.first].low }
            val drive1 = abs(vals[1] - vals[0])
            val drive2 = abs(vals[3] - vals[2])
            val drive3 = abs(vals[5] - vals[4])
            val isTop = q.map { it.second } == listOf(false, true, false, true, false, true)
            val isBottom = q.map { it.second } == listOf(true, false, true, false, true, false)
            val driveMin = minOf(drive1, drive2, drive3)
            val driveMax = maxOf(drive1, drive2, drive3)
            val similarDrives = driveMin > last * 0.025 && driveMax / driveMin < 1.85
            val leg1Bars = q[1].first - q[0].first
            val leg2Bars = q[3].first - q[2].first
            val leg3Bars = q[5].first - q[4].first
            val reaction1Bars = q[2].first - q[1].first
            val reaction2Bars = q[4].first - q[3].first
            val timingValues = listOf(leg1Bars, leg2Bars, leg3Bars, reaction1Bars, reaction2Bars)
            val timingValid = timingValues.all { it in 2..18 } &&
                maxOf(leg1Bars, leg2Bars, leg3Bars).toDouble() /
                minOf(leg1Bars, leg2Bars, leg3Bars).coerceAtLeast(1) < 2.5 &&
                abs(reaction1Bars - reaction2Bars) <= maxOf(reaction1Bars, reaction2Bars) * 0.8
            val validTop = isTop && vals[3] > vals[1] && vals[5] > vals[3] &&
                vals[2] > vals[0] && vals[4] > vals[2]
            val validBottom = isBottom && vals[1] < vals[3] && vals[3] < vals[5] &&
                vals[2] < vals[0] && vals[4] < vals[2]
            val topExhaustion = drive3 <= drive1 * 1.35 && drive3 >= drive1 * 0.55
            val bottomExhaustion = drive3 <= drive1 * 1.35 && drive3 >= drive1 * 0.55
            if (similarDrives && timingValid && validTop && topExhaustion) {
                val trigger = vals[4]
                val target = trigger - drive3
                out += candidate("نموذج ثلاث دفعات — قمة (Three Drives)", "هابط", trigger, target,
                    vals[5] + drive3 * 0.25, last,
                    "يتكوّن من ثلاث موجات صعود متتابعة، تفصل بينها تراجعات قصيرة؛ ويُفضّل تقارب أطوال الموجات والفترات الزمنية بينها. كسر قاع آخر تراجع يؤكد النموذج الهابط.")
            } else if (similarDrives && timingValid && validBottom && bottomExhaustion) {
                val trigger = vals[3]
                val target = trigger + drive3
                out += candidate("نموذج ثلاث دفعات — قاع (Three Drives)", "صاعد", trigger, target,
                    vals[4] - drive3 * 0.25, last,
                    "يتكوّن من ثلاث موجات هبوط متتابعة، تفصل بينها ارتدادات قصيرة؛ ويُفضّل تقارب أطوال الموجات والفترات الزمنية بينها. اختراق قمة آخر ارتداد يؤكد النموذج الصاعد.")
            }
        }
        // ABCD: validate the true A-B-C-D swing order, Fibonacci retracement and measured CD leg.
        if (alternating.size >= 4) {
            val q = alternating.takeLast(4)
            val v = q.map { if (it.second) data[it.first].high else data[it.first].low }
            val bullish = q.map { it.second } == listOf(false, true, false, true)
            val bearish = q.map { it.second } == listOf(true, false, true, false)
            val ab = abs(v[1] - v[0])
            val bc = abs(v[2] - v[1])
            val cd = abs(v[3] - v[2])
            val abBars = q[1].first - q[0].first
            val bcBars = q[2].first - q[1].first
            val cdBars = q[3].first - q[2].first
            val retracement = if (ab > 0.0) bc / ab else 0.0
            val projection = if (ab > 0.0) cd / ab else 0.0
            val spacingValid = abBars in 2..25 && bcBars in 2..25 && cdBars in 2..25 &&
                cdBars.toDouble() / abBars.coerceAtLeast(1) in 0.40..2.50
            val retracementValid = retracement in 0.382..0.886
            val projectionValid = projection in 0.90..1.35
            val bullishGeometry = bullish && v[2] > v[0] && v[2] < v[1] && v[3] > v[2]
            val bearishGeometry = bearish && v[2] < v[0] && v[2] > v[1] && v[3] < v[2]
            if (ab > last * 0.03 && bc > last * 0.01 && cd > last * 0.025 &&
                spacingValid && retracementValid && projectionValid &&
                (bullishGeometry || bearishGeometry)) {
                // The completed D pivot is confirmed by the pivot scanner; breaking B activates the trade.
                val trigger = v[1]
                val target = if (bullish) trigger + ab else trigger - ab
                val failure = if (bullish) v[2] - ab * 0.12 else v[2] + ab * 0.12
                val ratioText = String.format(java.util.Locale.US, "%.2f", retracement)
                val projectionText = String.format(java.util.Locale.US, "%.2f", projection)
                out += candidate("ABCD (نموذج فيبوناتشي)", if (bullish) "صاعد" else "هابط",
                    trigger, target, failure, last,
                    "ترتيب A-B-C-D صحيح، وتصحيح BC يساوي $ratioText من AB وامتداد CD يساوي $projectionText من AB؛ يكتمل النموذج عند D ويتأكد باختراق B في الصاعد أو كسره في الهابط.")
            }
        }

        // Island reversals: validate gap direction, gap magnitude, compact island and prior trend.
        if (data.size >= 18) {
            val w = data.takeLast(18)
            for (i in 5 until w.size - 4) {
                val island = w.subList(i - 2, i + 2)
                val firstIsland = w[i - 2]
                val lastIsland = w[i + 1]
                val beforeIsland = w[i - 3]
                val afterIsland = w[i + 2]
                val islandHigh = island.maxOf { it.high }
                val islandLow = island.minOf { it.low }
                val islandRange = islandHigh - islandLow
                // Positive values represent actual non-overlapping gaps in the stated direction.
                val gapIntoUp = firstIsland.low - beforeIsland.high
                val gapIntoDown = beforeIsland.low - firstIsland.high
                val gapOutDown = lastIsland.low - afterIsland.high
                val gapOutUp = afterIsland.low - lastIsland.high
                val averageRange = w.take(i - 2).takeLast(10)
                    .map { it.high - it.low }.average().coerceAtLeast(last * 0.001)
                val gapFloor = maxOf(last * 0.001, averageRange * 0.15)
                val meaningfulIsland = islandRange > 0.0 &&
                    islandRange < last * 0.08 && islandRange < averageRange * 5.0
                val prior = w.subList(i - 5, i - 2)
                val priorWasRising = prior.last().close > prior.first().close * 1.02
                val priorWasFalling = prior.last().close < prior.first().close * 0.98
                val bearishIsland = gapIntoUp > gapFloor && gapOutDown > gapFloor &&
                    meaningfulIsland && priorWasRising
                val bullishIsland = gapIntoDown > gapFloor && gapOutUp > gapFloor &&
                    meaningfulIsland && priorWasFalling
                if (bearishIsland) {
                    val trigger = islandLow
                    out += candidate("الجزيرة الانعكاسية الهابطة (Island)", "هابط",
                        trigger, trigger - islandRange, islandHigh, last,
                        "بعد اتجاه صاعد، تقفز الأسعار بفجوة لأعلى ثم تتحرك لفترة قصيرة بعيدًا عن الأسعار السابقة، قبل فجوة هابطة. كسر قاع هذه المنطقة يؤكد احتمال انعكاس الاتجاه.")
                }
                if (bullishIsland) {
                    val trigger = islandHigh
                    out += candidate("الجزيرة الانعكاسية الصاعدة (Island)", "صاعد",
                        trigger, trigger + islandRange, islandLow, last,
                        "بعد اتجاه هابط، تهبط الأسعار بفجوة ثم تتحرك لفترة قصيرة بعيدًا عن الأسعار السابقة، قبل فجوة صاعدة. اختراق قمة هذه المنطقة يؤكد احتمال انعكاس الاتجاه.")
                }
            }
        }
        // Spring / Upthrust: require a shallow false break followed by a prompt, decisive reclaim.
        if (data.size >= 25) {
            val w = data.takeLast(25)
            val prior = w.dropLast(3)
            val tail = w.takeLast(3)
            val support = prior.minOf { it.low }
            val resistance = prior.maxOf { it.high }
            // A valid level should have been tested at least twice, with separated contacts.
            val supportTouchIndices = prior.indices.filter { prior[it].low <= support * 1.015 }
            val resistanceTouchIndices = prior.indices.filter { prior[it].high >= resistance * 0.985 }
            val supportWasTested = supportTouchIndices.size >= 2 &&
                supportTouchIndices.last() - supportTouchIndices.first() >= 4
            val resistanceWasTested = resistanceTouchIndices.size >= 2 &&
                resistanceTouchIndices.last() - resistanceTouchIndices.first() >= 4
            val reclaim = tail.last()
            val range = resistance - support
            val candleRange = (reclaim.high - reclaim.low).coerceAtLeast(last * 0.001)
            val closePosition = (reclaim.close - reclaim.low) / candleRange
            val springBreak = tail.minByOrNull { it.low } ?: reclaim
            val upthrustBreak = tail.maxByOrNull { it.high } ?: reclaim
            val springDepthPct = if (support > 0.0) (support - springBreak.low) / support * 100.0 else 100.0
            val upthrustDepthPct = if (resistance > 0.0) (upthrustBreak.high - resistance) / resistance * 100.0 else 100.0
            val springBreakPrecedesReclaim = springBreak !== reclaim
            val upthrustBreakPrecedesReclaim = upthrustBreak !== reclaim
            val springDepthValid = springDepthPct in 0.5..3.5
            val upthrustDepthValid = upthrustDepthPct in 0.5..3.5
            val springReclaimControlled = reclaim.close <= support + range * 0.35
            val upthrustRejectionControlled = reclaim.close >= resistance - range * 0.35
            val spring = range > 0.0 && supportWasTested && springBreakPrecedesReclaim && springDepthValid &&
                springReclaimControlled && reclaim.close > support &&
                reclaim.close > reclaim.open && closePosition >= 0.65
            val upthrust = range > 0.0 && resistanceWasTested && upthrustBreakPrecedesReclaim && upthrustDepthValid &&
                upthrustRejectionControlled && reclaim.close < resistance &&
                reclaim.close < reclaim.open && closePosition <= 0.35
            val springDepthText = String.format(java.util.Locale.US, "%.2f", springDepthPct)
            val upthrustDepthText = String.format(java.util.Locale.US, "%.2f", upthrustDepthPct)
            if (spring) out += candidate("Spring (اختراق دعم وهمي)", "صاعد",
                support, support + range * 0.65, springBreak.low, last,
                "يهبط السعر أسفل دعم سبق اختباره مرتين على الأقل، ثم يعود فوقه خلال ثلاث شموع بشمعة صاعدة قوية. قد يكون هذا كسرًا وهميًا للدعم؛ وتظل متابعة حجم التداول وسياق السوق مهمة.")
            if (upthrust) out += candidate("Upthrust (اختراق مقاومة وهمي)", "هابط",
                resistance, resistance - range * 0.65, upthrustBreak.high, last,
                "يخترق السعر مقاومة سبق اختبارها مرتين على الأقل، ثم يعود أسفلها خلال ثلاث شموع بشمعة هابطة قوية. قد يكون هذا اختراقًا وهميًا للمقاومة؛ وتظل متابعة حجم التداول وسياق السوق مهمة.")
        }
        // Inverted cup-and-handle: broad rounded ceiling, balanced support rims and a shallow rebound handle.
        if (data.size >= 55) {
            val window = data.takeLast(55)
            val cup = window.dropLast(10)
            val handle = window.takeLast(10)
            val leftSection = cup.take(12)
            val middleSection = cup.drop(12).take(21)
            val rightSection = cup.takeLast(12)
            val leftSupport = leftSection.minOf { it.low }
            val rightSupport = rightSection.minOf { it.low }
            val support = (leftSupport + rightSupport) / 2.0
            val top = middleSection.maxOf { it.high }
            val topIndex = middleSection.indices.maxByOrNull { middleSection[it].high } ?: 10
            val depth = top - support
            val leftCloseAvg = leftSection.map { it.close }.average()
            val centerCloseAvg = middleSection.map { it.close }.average()
            val rightCloseAvg = rightSection.map { it.close }.average()
            val handleHigh = handle.maxOf { it.high }
            val handleLow = handle.minOf { it.low }
            val handleRange = handleHigh - handleLow
            val supportsBalanced = support > 0.0 && abs(leftSupport - rightSupport) / support < 0.07
            val cupDepthValid = depth > support * 0.08 && depth < support * 0.40
            val topIsCentral = topIndex in 4..16
            val roundedShape = centerCloseAvg > leftCloseAvg && centerCloseAvg > rightCloseAvg &&
                centerCloseAvg > support * 1.06
            val handleInLowerHalf = handleHigh < support + depth * 0.50 && handleHigh > support * 1.01
            val handleCompact = handleRange < depth * 0.45 && handleLow > support * 0.97
            val handleNotFallingSharply = handle.last().close >= handle.first().close * 0.96
            if (supportsBalanced && cupDepthValid && topIsCentral && roundedShape &&
                handleInLowerHalf && handleCompact && handleNotFallingSharply) {
                out += candidate("الكوب والعروة المقلوب", "هابط", support, support - depth, support + depth, last,
                    "قمة مقوسة عريضة بقاعين جانبيين متقاربين، تعقبها عروة ارتدادية ضحلة في النصف السفلي؛ التأكيد بكسر دعم حافتي النموذج.")
            }
        }
        // Bump-and-Run: gradual lead-in, accelerated bump, then a confirmed support break.
        if (data.size >= 60 && last > 0.0) {
            val w = data.takeLast(60)
            val lead = w.take(25)
            val bump = w.drop(25).take(15)
            val decline = w.takeLast(20)
            val leadStart = lead.first().close
            val leadEnd = lead.last().close
            val bumpStart = bump.first().close
            val peakIndex = bump.indices.maxByOrNull { bump[it].high } ?: 0
            val peak = bump[peakIndex].high
            val leadPct = if (leadStart > 0.0) (leadEnd - leadStart) / leadStart * 100.0 else 0.0
            val bumpPct = if (bumpStart > 0.0) (peak - bumpStart) / bumpStart * 100.0 else 0.0
            val leadSlope = leadPct / 25.0
            val bumpSlope = bumpPct / 15.0
            val postPeak = if (peakIndex < bump.lastIndex) bump.drop(peakIndex + 1) + decline else decline
            val support = bump.takeLast(5).minOf { it.low }
            val drawdownPct = if (peak > 0.0) (peak - decline.last().close) / peak * 100.0 else 0.0
            val breakdown = decline.last().close < support
            val accelerated = bumpSlope > leadSlope * 1.35 && bumpPct > 5.0
            val orderlyLeadIn = leadPct in 4.0..25.0 && leadEnd >= leadStart
            val peakNearBumpEnd = peakIndex >= 5
            val postPeakWeakness = postPeak.isNotEmpty() &&
                postPeak.last().close < peak * 0.96 &&
                decline.last().close < decline.first().close * 0.96
            if (orderlyLeadIn && accelerated && peakNearBumpEnd &&
                drawdownPct >= 6.0 && postPeakWeakness && breakdown) {
                val trigger = support
                val height = (peak - leadEnd).coerceAtLeast(peak * 0.04)
                out += candidate("Bump-and-Run (انعكاس هابط)", "هابط", trigger,
                    trigger - height, peak, last,
                    "اتجاه تمهيدي صاعد يعقبه تسارع واضح في الصعود (Bump)، ثم تراجع يكسر دعم منطقة التكوين؛ الهدف النظري يُقاس من ارتفاع مرحلة الاندفاع، والفشل أعلى القمة.")
            }
        }
        // Broadening formations: require outward-sloping pivot boundaries and repeated expansion.
        if (data.size >= 35) {
            val startIndex = data.size - 35
            val formationPivots = alternating.filter { it.first >= startIndex }
            val formationHighs = formationPivots.filter { it.second }
            val formationLows = formationPivots.filter { !it.second }
            if (formationHighs.size >= 3 && formationLows.size >= 3) {
                val firstHigh = formationHighs.first()
                val lastHigh = formationHighs.last()
                val firstLow = formationLows.first()
                val lastLow = formationLows.last()
                val highValues = formationHighs.map { data[it.first].high }
                val lowValues = formationLows.map { data[it.first].low }
                val higherHighCount = highValues.zipWithNext().count { (a, b) -> b > a * 1.002 }
                val lowerLowCount = lowValues.zipWithNext().count { (a, b) -> b < a * 0.998 }
                val highSpan = lastHigh.first - firstHigh.first
                val lowSpan = lastLow.first - firstLow.first
                val firstWidth = highValues.first() - lowValues.first()
                val finalWidth = highValues.last() - lowValues.last()
                val upperSlope = if (highSpan > 0)
                    (highValues.last() - highValues.first()) / highSpan.toDouble() else 0.0
                val lowerSlope = if (lowSpan > 0)
                    (lowValues.last() - lowValues.first()) / lowSpan.toDouble() else 0.0
                val expandsOutward = higherHighCount >= 2 && lowerLowCount >= 2 &&
                    highSpan >= 8 && lowSpan >= 8 && firstWidth > 0.0 &&
                    highValues.last() > highValues.first() * 1.01 &&
                    lowValues.last() < lowValues.first() * 0.99 &&
                    finalWidth > firstWidth * 1.15 &&
                    upperSlope > 0.0 && lowerSlope < 0.0
                if (expandsOutward) {
                    val upper = highValues.last()
                    val lower = lowValues.last()
                    val width = finalWidth
                    val firstMid = (highValues.first() + lowValues.first()) / 2.0
                    val lastMid = (upper + lower) / 2.0
                    val midlineSlope = upperSlope + lowerSlope
                    if (midlineSlope > 0.0 && lastMid > firstMid * 1.01) {
                        out += candidate("الوتد المتسع الصاعد (Broadening Wedge)", "صاعد",
                            upper, upper + width, lower, last,
                            "قمم محورية أعلى وقيعان أدنى متتابعة مع اتساع الحدين وميل متوسط صاعد؛ اختراق آخر قمة يؤكد النموذج.")
                    } else if (midlineSlope < 0.0 && lastMid < firstMid * 0.99) {
                        out += candidate("الوتد المتسع الهابط (Broadening Wedge)", "هابط",
                            lower, lower - width, upper, last,
                            "قمم محورية أعلى وقيعان أدنى متتابعة مع اتساع الحدين وميل متوسط هابط؛ كسر آخر قاع يؤكد النموذج.")
                    }
                }
            }
        }

        // Context-aware Japanese candlestick formations. Requiring a preceding trend
        // avoids labeling every hammer/star as a reversal in a sideways market.
        val candleWindow = data.takeLast(20)
        fun candleBody(c: Candle) = abs(c.close - c.open)
        fun candleRange(c: Candle) = (c.high - c.low).coerceAtLeast(0.0000001)
        fun upperShadow(c: Candle) = c.high - maxOf(c.open, c.close)
        fun lowerShadow(c: Candle) = minOf(c.open, c.close) - c.low
        // Measure the preceding trend before the reversal candle(s), not including
        // the current signal candle; otherwise the reversal itself can weaken its context.
        val trendReference = data.getOrNull((data.size - 11).coerceAtLeast(0))?.close ?: last
        val priorTrendClose = data[data.lastIndex - 1].close
        val priorTrendUp = priorTrendClose > trendReference * 1.025
        val priorTrendDown = priorTrendClose < trendReference * 0.975
        val currentCandle = data.last()
        val currentBody = candleBody(currentCandle)
        val currentRange = candleRange(currentCandle)
        val previousCandle = data[data.lastIndex - 1]
        val previousBody = candleBody(previousCandle)
        val averageRecentRange = candleWindow.map { candleRange(it) }.average().coerceAtLeast(0.0000001)

        // Bullish/bearish engulfing: current real body engulfs the prior real body.
        val bullishEngulfing = EngulfingRules.isBullish(data, data.lastIndex)
        if (bullishEngulfing) {
            out += candidate("الابتلاع الشرائي (Bullish Engulfing)", "صاعد",
                currentCandle.high, currentCandle.high + averageRecentRange * 1.8,
                currentCandle.low, last,
                "شمعة صاعدة ابتلعت جسم الشمعة السابقة بعد اتجاه هابط؛ التفعيل بإغلاق أعلى القمة.")
        }
        val bearishEngulfing = EngulfingRules.isBearish(data, data.lastIndex)
        if (bearishEngulfing) {
            out += candidate("الابتلاع البيعي (Bearish Engulfing)", "هابط",
                currentCandle.low, currentCandle.low - averageRecentRange * 1.8,
                currentCandle.high, last,
                "شمعة هابطة ابتلعت جسم الشمعة السابقة بعد اتجاه صاعد؛ التفعيل بإغلاق أسفل القاع.")

        }

        // Piercing Line and Dark Cloud Cover: two-candle reversals with trend context.
        val previousMid = (previousCandle.open + previousCandle.close) / 2.0
        val piercingLine = priorTrendDown &&
            previousCandle.close < previousCandle.open &&
            currentCandle.close > currentCandle.open &&
            currentCandle.open < previousCandle.close &&
            currentCandle.close > previousMid &&
            currentCandle.close < previousCandle.open
        if (piercingLine) {
            out += candidate("خط الاختراق الشرائي (Piercing Line)", "صاعد",
                currentCandle.high, currentCandle.high + averageRecentRange * 1.6,
                minOf(previousCandle.low, currentCandle.low), last,
                "شمعة صاعدة تفتح أسفل إغلاق السابقة الهابطة ثم تغلق فوق منتصف جسمها بعد اتجاه هابط.")
        }
        val darkCloudCover = priorTrendUp &&
            previousCandle.close > previousCandle.open &&
            currentCandle.close < currentCandle.open &&
            currentCandle.open > previousCandle.close &&
            currentCandle.close < previousMid &&
            currentCandle.close > previousCandle.open
        if (darkCloudCover) {
            out += candidate("الغطاء السحابي الداكن (Dark Cloud Cover)", "هابط",
                currentCandle.low, currentCandle.low - averageRecentRange * 1.6,
                maxOf(previousCandle.high, currentCandle.high), last,
                "شمعة هابطة تفتح أعلى إغلاق السابقة الصاعدة ثم تغلق أسفل منتصف جسمها بعد اتجاه صاعد.")
        }

        // Harami patterns identify contraction inside the previous real body.
        val previousBodyHigh = maxOf(previousCandle.open, previousCandle.close)
        val previousBodyLow = minOf(previousCandle.open, previousCandle.close)
        val currentBodyHigh = maxOf(currentCandle.open, currentCandle.close)
        val currentBodyLow = minOf(currentCandle.open, currentCandle.close)
        val bodyInsidePrevious = currentBodyHigh <= previousBodyHigh &&
            currentBodyLow >= previousBodyLow &&
            currentBody < previousBody * 0.65
        val bullishHarami = priorTrendDown && previousCandle.close < previousCandle.open &&
            currentCandle.close > currentCandle.open && bodyInsidePrevious
        if (bullishHarami) {
            out += candidate("هارامي شرائي (Bullish Harami)", "صاعد",
                currentCandle.high, currentCandle.high + averageRecentRange * 1.4,
                minOf(previousCandle.low, currentCandle.low), last,
                "جسم الشمعة الحالية الصغيرة داخل جسم شمعة هابطة كبيرة بعد اتجاه هابط؛ ينتظر تأكيدًا باختراق القمة.")
        }
        val bearishHarami = priorTrendUp && previousCandle.close > previousCandle.open &&
            currentCandle.close < currentCandle.open && bodyInsidePrevious
        if (bearishHarami) {
            out += candidate("هارامي بيعي (Bearish Harami)", "هابط",
                currentCandle.low, currentCandle.low - averageRecentRange * 1.4,
                maxOf(previousCandle.high, currentCandle.high), last,
                "جسم الشمعة الحالية الصغيرة داخل جسم شمعة صاعدة كبيرة بعد اتجاه صاعد؛ ينتظر تأكيدًا بكسر القاع.")
        }

        // Hammer and shooting-star shapes are accepted only with directional context.
        val hammerShape = lowerShadow(currentCandle) >= currentBody * 2.0 &&
            upperShadow(currentCandle) <= currentBody * 0.8 &&
            currentBody / currentRange <= 0.38
        if (hammerShape && priorTrendDown) {
            out += candidate("المطرقة (Hammer)", "صاعد", currentCandle.high,
                currentCandle.high + averageRecentRange * 1.5, currentCandle.low, last,
                "جسم صغير وظل سفلي طويل بعد اتجاه هابط؛ يلزم اختراق قمة المطرقة للتأكيد.")
        }
        val shootingStarShape = upperShadow(currentCandle) >= currentBody * 2.0 &&
            lowerShadow(currentCandle) <= currentBody * 0.8 &&
            currentBody / currentRange <= 0.38
        if (shootingStarShape && priorTrendUp) {
            out += candidate("الشهاب (Shooting Star)", "هابط", currentCandle.low,
                currentCandle.low - averageRecentRange * 1.5, currentCandle.high, last,
                "جسم صغير وظل علوي طويل بعد اتجاه صاعد؛ يلزم كسر قاع الشهاب للتأكيد.")
        }

        // Three-candle morning/evening stars use a compact middle candle and
        // a decisive third candle closing beyond the midpoint of the first body.
        if (data.size >= 3) {
            val first = data[data.lastIndex - 2]
            val middle = data[data.lastIndex - 1]
            val third = data.last()
            val firstMid = (first.open + first.close) / 2.0
            val middleSmall = candleBody(middle) <= candleBody(first) * 0.55
            val bullishMorningStar = priorTrendDown &&
                first.close < first.open && middleSmall &&
                third.close > third.open && third.close > firstMid
            if (bullishMorningStar) {
                out += candidate("نجمة الصباح (Morning Star)", "صاعد", third.high,
                    third.high + averageRecentRange * 2.0, minOf(first.low, middle.low, third.low), last,
                    "ثلاث شموع: هبوط قوي ثم تردد ثم تعافٍ يغلق فوق منتصف جسم الشمعة الأولى.")
            }
            val bearishEveningStar = priorTrendUp &&
                first.close > first.open && middleSmall &&
                third.close < third.open && third.close < firstMid
            if (bearishEveningStar) {
                out += candidate("نجمة المساء (Evening Star)", "هابط", third.low,
                    third.low - averageRecentRange * 2.0, maxOf(first.high, middle.high, third.high), last,
                    "ثلاث شموع: صعود قوي ثم تردد ثم هبوط يغلق أسفل منتصف جسم الشمعة الأولى.")
            }
        }

        // A doji is a pause/indecision signal, not a directional reversal by itself.
        if (currentBody / currentRange <= 0.08 && currentRange >= averageRecentRange * 0.65) {
            out += candidate("دوجي (Doji) — تردد سعري", "محايد", currentCandle.close,
                currentCandle.close + averageRecentRange, currentCandle.close - averageRecentRange, last,
                "تقارب الافتتاح والإغلاق مع مدى سعري ملحوظ؛ لا يُعامل كإشارة شراء أو بيع دون تأكيد لاحق.")
        }

        // Shark harmonic pattern (Scott Carney): scan the distinct O-X-A-B-C structure.
        // Ratios are checked as measured legs, not by visual resemblance:
        // OA/OX = 0.382-0.618; XB/XA = 1.13-1.618;
        // BC/AB = 1.618-2.24; C completes in the 0.886 retracement to 1.13 extension zone of OX.
        if (alternating.size >= 5) {
            for (start in 0..(alternating.size - 5)) {
                val q = alternating.subList(start, start + 5)
                val types = q.map { it.second }
                val bullish = types == listOf(false, true, false, true, false)
                val bearish = types == listOf(true, false, true, false, true)
                if (!bullish && !bearish) continue

                val o = if (bullish) data[q[0].first].low else data[q[0].first].high
                val x = if (bullish) data[q[1].first].high else data[q[1].first].low
                val a = if (bullish) data[q[2].first].low else data[q[2].first].high
                val b = if (bullish) data[q[3].first].high else data[q[3].first].low
                val c = if (bullish) data[q[4].first].low else data[q[4].first].high

                val ox = abs(x - o)
                val xa = abs(a - x)
                val oa = abs(a - o)
                val xb = abs(b - x)
                val ab = abs(b - a)
                val bc = abs(c - b)
                if (ox <= 0.0 || xa <= 0.0 || ab <= 0.0) continue

                val oaRetracement = oa / ox
                val xbExtension = xb / xa
                val bcExtension = bc / ab
                val completionRatio = if (bullish) (c - o) / ox else (o - c) / ox
                val spacingValid = q.zipWithNext().all { (first, second) ->
                    second.first - first.first in 2..35
                }
                val legsMaterial = ox >= last * 0.025 && xa >= last * 0.01 &&
                    ab >= last * 0.015 && bc >= last * 0.02
                val ratiosValid = oaRetracement in 0.382..0.618 &&
                    xbExtension in 1.13..1.618 &&
                    bcExtension in 1.618..2.24 &&
                    completionRatio in -0.13..0.114

                if (spacingValid && legsMaterial && ratiosValid) {
                    val direction = if (bullish) "صاعد" else "هابط"
                    // Carney describes the Shark as a reactive setup: the first
                    // objective is the nearer 50% reaction/5-0 PRZ measure.
                    val firstTarget = if (bullish) c + (b - c) * 0.50
                        else c - (c - b) * 0.50
                    // The 1.13 OX extension is the pattern's maximum stop boundary.
                    val stopLimit = if (bullish) o - ox * 0.13 else o + ox * 0.13
                    val ratioSummary = String.format(
                        java.util.Locale.US,
                        "OA/OX %.3f، XB/XA %.3f، BC/AB %.3f، ومنطقة C %.3f من OX",
                        oaRetracement, xbExtension, bcExtension, completionRatio
                    )
                    val points = q.mapIndexed { index, pivot ->
                        val price = listOf(o, x, a, b, c)[index]
                        PatternChartPoint(pivot.first, price, listOf("O", "X", "A", "B", "C")[index])
                    }
                    val lines = points.zipWithNext().map { (first, second) ->
                        PatternChartLine(first.index, first.price, second.index, second.price, "Shark")
                    }.toMutableList()
                    val prz886 = if (bullish) o + ox * 0.114 else o - ox * 0.114
                    val prz113 = if (bullish) o - ox * 0.13 else o + ox * 0.13
                    val przLow = minOf(prz886, prz113)
                    val przHigh = maxOf(prz886, prz113)
                    lines += PatternChartLine(q[4].first, przLow, data.lastIndex, przLow, "PRZ 1.13")
                    lines += PatternChartLine(q[4].first, przHigh, data.lastIndex, przHigh, "PRZ 0.886")
                    val explanation = if (bullish) {
                        "نموذج قرش توافقي صاعد وفق بنية O-X-A-B-C. ارتداد OA يساوي 38.2%-61.8% من OX، وامتداد XB يساوي 1.13-1.618 من XA، وامتداد BC يساوي 1.618-2.24 من AB، وتنتهي C داخل منطقة 0.886 إلى 1.13 المقاسة على OX. الهدف الأول تفاعل 50% من BC، والإبطال بتجاوز امتداد 1.13 أسفل O."
                    } else {
                        "نموذج قرش توافقي هابط وفق بنية O-X-A-B-C. ارتداد OA يساوي 38.2%-61.8% من OX، وامتداد XB يساوي 1.13-1.618 من XA، وامتداد BC يساوي 1.618-2.24 من AB، وتنتهي C داخل منطقة 0.886 إلى 1.13 المقاسة على OX. الهدف الأول تفاعل 50% من BC، والإبطال بتجاوز امتداد 1.13 أعلى O."
                    }
                    out += candidate(
                        "نموذج القرش (Shark Harmonic Pattern)",
                        direction,
                        c,
                        firstTarget,
                        stopLimit,
                        last,
                        "$explanation النسب المحسوبة: $ratioSummary."
                    ).copy(
                        invalidation = stopLimit,
                        chartPoints = points,
                        chartLines = lines
                    )
                }
            }
        }

        // Keep the strongest instance of each pattern name, then suppress near-identical
        // directional alerts around practically the same trigger level.
        val bestByName = out.groupBy { it.name }.values.mapNotNull { group ->
            group.maxByOrNull { it.confidence }
        }
        val ranked = bestByName.sortedWith(
            compareByDescending<ClassicPatternResult> { it.confidence }
                .thenByDescending { it.bias != "محايد" }
        )
        val filtered = mutableListOf<ClassicPatternResult>()
        ranked.forEach { item ->
            val duplicate = filtered.any { kept ->
                kept.bias == item.bias &&
                    abs(kept.trigger - item.trigger) / maxOf(kept.trigger, item.trigger, 0.0000001) < 0.006 &&
                    (kept.name.contains("اختراق") || kept.name.contains("كسر") ||
                     item.name.contains("اختراق") || item.name.contains("كسر"))
            }
            if (!duplicate) filtered += item
        }
        // Enrich detected patterns with a shared 20-session volume/liquidity window.
        val recent20 = data.takeLast(20)
        val averageVolume = recent20.map { it.volume }.average().takeIf { it.isFinite() } ?: 0.0
        val averageDailyValue = recent20.map { it.close * it.volume }.average().takeIf { it.isFinite() } ?: 0.0
        val currentVolume = data.last().volume
        val volumeRatio = if (averageVolume > 0.0) currentVolume / averageVolume else 0.0

        val enriched = filtered.map { item ->
            val failed = when (item.bias) {
                "صاعد" -> last <= item.invalidation
                "هابط" -> last >= item.invalidation
                else -> false
            }
            val beyondTrigger = when (item.bias) {
                "صاعد" -> last > item.trigger
                "هابط" -> last < item.trigger
                else -> false
            }
            val stage = when {
                failed -> "فاشل"
                beyondTrigger && volumeRatio >= 1.2 -> "اختراق مؤكد"
                else -> "مكتمل"
            }
            // Calculate reward/risk only when entry, target and invalidation
            // form a valid directional setup. Ignore missing/invalid volume data.
            val reward = when (item.bias) {
                "صاعد" -> item.targetSuccess - item.trigger
                "هابط" -> item.trigger - item.targetSuccess
                else -> 0.0
            }
            val risk = when (item.bias) {
                "صاعد" -> item.trigger - item.invalidation
                "هابط" -> item.invalidation - item.trigger
                else -> 0.0
            }
            val validPrices = item.trigger.isFinite() && item.targetSuccess.isFinite() &&
                item.invalidation.isFinite() && item.trigger > 0.0 &&
                item.targetSuccess > 0.0 && item.invalidation > 0.0
            val ratio = if (validPrices && reward > 0.0 && risk > 0.0) reward / risk else 0.0
            // Ensure every visible formation has a traceable price structure on the chart.
            // Prefer detector-provided pivots; otherwise use recent confirmed swing pivots.
            val geometryPoints = if (item.chartPoints.isNotEmpty()) {
                item.chartPoints
            } else {
                alternating.filter { it.first >= (data.size - 60).coerceAtLeast(0) }
                    .takeLast(6)
                    .mapIndexed { index, pivot ->
                        PatternChartPoint(
                            pivot.first,
                            if (pivot.second) data[pivot.first].high else data[pivot.first].low,
                            (index + 1).toString()
                        )
                    }
            }
            val swingLines = geometryPoints.zipWithNext().map { (first, second) ->
                PatternChartLine(first.index, first.price, second.index, second.price, "شكل النموذج")
            }
            val geometryLines = (item.chartLines + swingLines).distinctBy {
                listOf(it.startIndex, it.endIndex, it.startPrice.toBits(), it.endPrice.toBits())
            }
            item.copy(
                status = stage,
                stage = stage,
                entryPrice = item.trigger,
                volumeRatio = volumeRatio.takeIf { it.isFinite() && currentVolume > 0.0 && averageVolume > 0.0 } ?: 0.0,
                averageDailyValue = averageDailyValue.takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                riskReward = ratio.takeIf { it.isFinite() && it > 0.0 } ?: 0.0,
                chartPoints = geometryPoints,
                chartLines = geometryLines
            )
        }
        return enriched.take(50)
    }

    private fun candidate(name:String,bias:String,trigger:Double,targetSuccess:Double,targetFailure:Double,last:Double,explanation:String):ClassicPatternResult {
        val confirmed=when(bias) { "صاعد" -> last>trigger; "هابط" -> last<trigger; else -> false }
        val distancePct = if (trigger > 0.0) abs(last-trigger)/trigger*100.0 else 100.0
        val base = when {
            bias == "محايد" -> 42
            confirmed -> 72
            else -> 54
        }
        // Proximity-sensitive score: far-away unconfirmed setups are penalized,
        // while a modest confirmed move is preferred to an excessively extended breakout.
        val distancePenalty = (distancePct*1.6).toInt().coerceAtMost(24)
        val extensionPenalty = if (confirmed && distancePct > 8.0) ((distancePct-8.0)*1.2).toInt().coerceAtMost(12) else 0
        val confidence = (base-distancePenalty-extensionPenalty).coerceIn(20, 88)
        val qualityLabel = when {
            bias == "محايد" -> "محايد — يحتاج اتجاهًا"
            confirmed && distancePct <= 3.0 -> "تأكيد قريب من مستوى التفعيل"
            confirmed && distancePct <= 8.0 -> "تأكيد مبدئي — امتداد معتدل"
            confirmed -> "تأكيد مبدئي — السعر ممتد"
            distancePct <= 3.0 -> "قريب من مستوى التفعيل"
            else -> "بعيد عن مستوى التفعيل"
        }
        val status = when {
            bias == "محايد" -> "قيد التشكّل — بانتظار الاختراق"
            confirmed -> qualityLabel
            else -> "قيد التشكّل — غير مؤكد ($qualityLabel)"
        }
        val baseReason = when {
            bias == "محايد" -> "النموذج محايد الاتجاه (أساس 42)"
            confirmed -> "تجاوز السعر مستوى التفعيل مبدئيًا (أساس 72)"
            else -> "لم يتجاوز السعر مستوى التفعيل بعد (أساس 54)"
        }
        val distanceReason = "المسافة من مستوى التفعيل ${String.format(java.util.Locale.US, "%.2f", distancePct)}%، خصم المسافة ${distancePenalty} نقطة، وخصم الامتداد ${extensionPenalty} نقطة"
        // Keep invalidation separate from the opposite measured-move projection.
        // Use a directionally valid reference and limit extreme projection distances
        // so the invalidation marker remains a nearby reference, not a remote target.
        val invalidation = when (bias) {
            "صاعد" -> if (targetFailure > 0.0 && targetFailure < trigger)
                maxOf(targetFailure, trigger * 0.85) else trigger * 0.92
            "هابط" -> if (targetFailure > trigger)
                minOf(targetFailure, trigger * 1.15) else trigger * 1.08
            else -> targetFailure
        }
        // Show the theoretical reward-to-risk ratio only when both distances
        // are positive and directionally meaningful; never invent a ratio for neutral setups.
        val reward = when (bias) {
            "صاعد" -> targetSuccess - trigger
            "هابط" -> trigger - targetSuccess
            else -> 0.0
        }
        val risk = when (bias) {
            "صاعد" -> trigger - invalidation
            "هابط" -> invalidation - trigger
            else -> 0.0
        }
        val targetDistancePct = if (trigger > 0.0 && targetSuccess > 0.0)
            abs(targetSuccess - trigger) / trigger * 100.0 else 0.0
        val invalidationDistancePct = if (trigger > 0.0 && invalidation > 0.0)
            abs(invalidation - trigger) / trigger * 100.0 else 0.0
        val targetRiskDistanceReason = if (targetDistancePct > 0.0 && invalidationDistancePct > 0.0) {
            "مسافة الهدف النظري ${String.format(java.util.Locale.US, "%.2f", targetDistancePct)}%، ومسافة الإلغاء ${String.format(java.util.Locale.US, "%.2f", invalidationDistancePct)}%"
        } else {
            "مسافة الهدف أو الإلغاء غير متاحة"
        }
        val riskRewardReason = if (reward > 0.0 && risk > 0.0) {
            val ratio = reward / risk
            "العائد النظري إلى المخاطرة ${String.format(java.util.Locale.US, "%.2f", ratio)}:1"
        } else {
            "نسبة العائد إلى المخاطرة غير متاحة لهذا النموذج"
        }
        val details = "$baseReason؛ $distanceReason؛ $targetRiskDistanceReason؛ $riskRewardReason؛ الحالة: $qualityLabel. الدرجة ناتجة عن قواعد تقييم محددة، وليست احتمالًا إحصائيًا لنجاح النموذج."
        return ClassicPatternResult(name,bias,status,trigger,targetSuccess,targetFailure,invalidation,explanation,confidence,details)
    }
}
