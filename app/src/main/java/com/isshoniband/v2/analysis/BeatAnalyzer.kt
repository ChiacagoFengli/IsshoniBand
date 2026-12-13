package com.isshoniband.v2.analysis

import kotlin.math.*

/** beatUs anchors a pulse, not necessarily the first downbeat. */
data class BeatEstimate(val bpmCenti: Int, val beatUs: Long, val reliable: Boolean, val confidence: Double)

/** Streaming constant-tempo analysis. Retains only onset strengths at 200 Hz. */
class BeatAnalyzer(sampleRate: Int, private val channels: Int) {
    init { require(sampleRate >= 1000 && channels > 0) }

    private val hop = (sampleRate / 200.0).roundToInt()
    private val hz = sampleRate.toDouble() / hop
    private val bass = 1 - exp(-2 * PI * 160 / sampleRate)
    private val treble = 1 - exp(-2 * PI * 2800 / sampleRate)
    private val low = DoubleArray(channels)
    private val mid = DoubleArray(channels)
    private val energy = DoubleArray(3)
    private val background = DoubleArray(3)
    private var envelope = FloatArray(16384)
    // 密集混音里镲片和吉他的细分会盖过鼓点，保留独立的低、 高频起音证据。
    private var lowAttacks = FloatArray(envelope.size)
    private var highAttacks = FloatArray(envelope.size)
    private var size = 0
    private var samples = 0

    fun add(pcm: ShortArray) {
        for (sample in pcm) {
            val c = samples % channels
            val x = sample.toDouble()
            low[c] += bass * (x - low[c])
            mid[c] += treble * (x - mid[c])
            // Accumulate separately to avoid cancellation in wide stereo mixes.
            energy[0] += abs(low[c])
            energy[1] += abs(mid[c] - low[c])
            energy[2] += abs(x - mid[c])
            if (++samples == hop * channels) {
                if (size == envelope.size) {
                    envelope = envelope.copyOf(size * 2)
                    lowAttacks = lowAttacks.copyOf(size * 2)
                    highAttacks = highAttacks.copyOf(size * 2)
                }
                var flux = 0.0
                for (i in energy.indices) {
                    val level = ln(1 + energy[i] / (samples * 20.0))
                    val rise = max(0.0, level - background[i])
                    flux += rise
                    if (i == 0) lowAttacks[size] = rise.toFloat()
                    if (i == 2) highAttacks[size] = rise.toFloat()
                    background[i] += (level - background[i]) * 0.42
                    energy[i] = 0.0
                }
                envelope[size++] = flux.toFloat()
                samples = 0
            }
        }
    }

    private data class Hit(val t: Int, val weight: Double)

    private fun peaks(signal: FloatArray, floor: Double): List<Hit> {
        val result = ArrayList<Hit>()
        var sum = 0.0
        for (i in 0 until size) {
            sum += signal[i]
            if (i >= 200) sum -= signal[i - 200]
            val v = signal[i].toDouble()
            if (v < max(floor, 1.8 * sum / (i + 1).coerceIn(10, 200))) continue
            if ((max(0, i - 9)..min(size - 1, i + 9)).any {
                    signal[it] > v || it < i && signal[it].toDouble() == v
                }) continue
            result.add(Hit(i, min(5.0, v)))
        }
        return result
    }

    // Weighted autocorrelation of sparse onsets. Compare consecutive beats and
    // multiple longer lags so a half-time candidate loses missing interleaved hits.
    private fun periods(hits: List<Hit>): List<Int> {
        val lags = DoubleArray((hz * 12).roundToInt() + 1)
        for (i in hits.indices) {
            for (j in i + 1 until hits.size) {
                val d = hits[j].t - hits[i].t
                if (d >= lags.size) break
                lags[d] += hits[i].weight * hits[j].weight
            }
        }
        fun strength(lag: Double): Double {
            var s = 0.0
            for (i in lag.roundToInt() - 8..lag.roundToInt() + 8) {
                if (i in lags.indices) s += lags[i] * exp(-(i - lag).pow(2) / 22)
            }
            return s
        }
        val scores = DoubleArray(3251)
        for (step in 300..3250) {
            val bpm = step / 10.0
            val p = hz * 60 / bpm
            var score = 0.0
            val n = min(16, floor(bpm / 5).toInt())
            for (k in 1..n) score += strength(k * p)
            score = score / n + 0.25 * strength(p)
            val preference = exp(-0.25 * ln(bpm / 130).pow(2))
            scores[step] = score * preference
        }
        // 例如连续八分音符可能被解释为每三个音一次。保留不同局部峰和常见倍比，
        // 稍后按跨段落的相位一致性选择，避免只细化一个错误的速度。
        val centers = ArrayList<Int>()
        fun consider(b: Int) {
            if (b in 3000..32500 && centers.none { abs(it - b) < 95 }) centers.add(b)
        }
        val maxima = (300..3250).filter { scores[it] > 0 &&
            scores[it] >= scores[it - 1] && (it == 3250 || scores[it] >= scores[it + 1]) }
            .sortedByDescending { scores[it] }
        for (i in maxima.take(6)) consider(i * 10)
        maxima.firstOrNull()?.let { top ->
            for (ratio in listOf(.5, 2.0, 1.5, 2.0 / 3)) consider((top * 10 * ratio).roundToInt())
        }
        return centers
    }

    private fun error(t: Double, p: Double) = t - round(t / p) * p

    fun finish(): BeatEstimate? {
        val mixed = peaks(envelope, .12)
        val bassHits = peaks(lowAttacks, .065)
        val highs = peaks(highAttacks, .07)
        val channels = listOf(mixed, bassHits, highs).filter { it.size >= 6 }
        if (channels.isEmpty()) return null
        val candidates = linkedSetOf<Int>()
        for ((i, hits) in channels.withIndex()) {
            for (center in periods(hits).take(if (i == 0) 9 else 3)) {
                if (candidates.none { abs(it - center) < 80 }) candidates.add(center)
            }
        }
        if (candidates.isEmpty()) return null
        // 频段各自提出候选。以混合起音对齐，弱鼓或镲声过密时再从独立频段找落点。
        val estimates = candidates.mapNotNull { align(channels.first(), it) }.toMutableList()
        if (estimates.none { it.reliable && it.confidence >= .65 }) {
            for (hits in channels.drop(1)) {
                for (center in candidates) align(hits, center)?.let { estimates.add(it) }
            }
        }
        return estimates.maxByOrNull { e ->
            val agreement = estimates.count { abs(it.bpmCenti - e.bpmCenti) <= 5 && it.confidence >= .35 }
            val preference = exp(-.15 * ln(e.bpmCenti / 13500.0).pow(2))
            (if (e.reliable) 1.0 else 0.0) + e.confidence * preference * (1 + .07 * (agreement - 1))
        }
    }

    private fun align(hits: List<Hit>, center: Int): BeatEstimate? {
        // Fold all onsets into a pulse histogram. Refine to hundredths of
        // BPM over the full song, where small errors accumulate into phase drift.
        var best = 0.0
        var phase = 0.0
        var tempo = 0
        val bins = DoubleArray(128)
        for (b in max(3000, center - 60)..min(32500, center + 60)) {
            val p = hz * 6000 / b
            bins.fill(0.0)
            for (h in hits) {
                val bin = (h.t * 128 / p).roundToInt() and 127
                bins[bin] += h.weight
            }
            val radius = (128 * 6 / p).roundToInt().coerceIn(2, 16)
            for (i in bins.indices) {
                var score = 0.0
                for (j in -radius..radius) {
                    score += bins[(i + j) and 127] * (1 - abs(j) / (radius + 1.0))
                }
                if (score > best) {
                    best = score
                    phase = p * i / 128
                    tempo = b
                }
            }
        }
        // Regress the aligned onset times against their integer pulse numbers.
        // A binned phase maximum can be several hundredths off on shorter clips.
        if (tempo == 0) return null
        val initial = hz * 6000 / tempo
        val fit = hits.filter { abs(error(it.t - phase, initial)) <= min(5.0, initial * 0.12) }
        if (fit.size < 4) return null
        val meanTime = fit.sumOf { it.weight * it.t } / fit.sumOf { it.weight }
        val meanIndex = (meanTime - phase) / initial
        var covariance = 0.0
        var variance = 0.0
        for (h in fit) {
            val x = round((h.t - phase) / initial) - meanIndex
            covariance += h.weight * x * (h.t - meanTime)
            variance += h.weight * x * x
        }
        if (covariance <= 0) return null
        tempo = (hz * 6000 * variance / covariance).roundToInt().coerceIn(3000, 32500)
        val p = hz * 6000 / tempo
        phase += (p - initial) * -meanIndex
        val tolerance = min(7.0, p * 0.15)
        val aligned = hits.filter { abs(error(it.t - phase, p)) <= tolerance }
        if (aligned.size < 4) return null
        val weight = aligned.sumOf { it.weight }
        phase += aligned.sumOf { it.weight * error(it.t - phase, p) } / weight
        val strong = aligned.filter { it.weight >= weight / aligned.size * 0.35 }
        if (strong.size < 4) return null
        val index = (0 until strong.size - 2).firstOrNull {
            strong[it + 2].t - strong[it].t <= 4.2 * p
        }
        val first = strong[index ?: 0]
        val anchor = first.t - error(first.t - phase, p)
        val coverage = min(1.0, strong.size / (1 + (strong.last().t - strong.first().t) / p))
        val fraction = weight / hits.sumOf { it.weight }
        // Active sections must agree independently. Quiet introductions carry
        // little weight, while a second tempo reduces the global confidence.
        val sections = hits.groupBy { it.t / 1600 }
        val inconsistent = sections.values.sumOf { part ->
            val total = part.sumOf { it.weight }
            val onGrid = part.sumOf { if (abs(error(it.t - phase, p)) <= tolerance) it.weight else 0.0 }
            if (onGrid < total * max(0.23, fraction * 0.52)) total else 0.0
        } / hits.sumOf { it.weight }
        // 快速拍网格本身就可能覆盖 30% 的随机起音。扣除这种偶合，避免挑了很多候选后
        // 把纯噪声中恰好对齐的一段当成节拍。按权重计算有效样本量，避免大音量瞬态主导。
        val chance = 2.0 * tolerance / p
        val totalWeight = hits.sumOf { it.weight }
        val effectiveHits = totalWeight * totalWeight / hits.sumOf { it.weight * it.weight }
        val evidence = (fraction - chance) * sqrt(effectiveHits / (chance * (1.0 - chance)))
        val confidence = sqrt(coverage * fraction) * (1 - inconsistent)
        val reliable = strong.size >= 12 && coverage >= 0.5 && fraction >= 0.3 &&
            inconsistent < 0.15 && confidence >= 0.45 && evidence >= 4.8
        return BeatEstimate(tempo, max(0L, (anchor * 1e6 / hz).roundToLong()), reliable,
            confidence * (evidence / 4.8).coerceIn(0.0, 1.0))
    }
}
