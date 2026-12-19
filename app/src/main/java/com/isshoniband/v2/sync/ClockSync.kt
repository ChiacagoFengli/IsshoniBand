package com.isshoniband.v2.sync

/**
 * 客户端侧时钟偏移测量（NTP 式四时间戳），全部用单调时钟微秒。
 *
 * offset = 客户端时钟 − 主机时钟（微秒）。本机时刻 = 主机时刻 + offset。
 *
 * - 只信 RTT 最小的样本：排队最少那次的 offset 最干净。
 * - 窗口只保留最近 [WINDOW] 个样本（500ms 一次 ≈ 8 秒），
 *   两台手机晶振有 ppm 级差异，offset 会慢慢变，窗口太长会跟不上。
 * - 样本数不足 [READY_SAMPLES] 时视为「对时中」，此时不能按计划出声。
 */
class ClockSync {

    private data class Sample(val rttUs: Long, val offsetUs: Double)

    private val samples = ArrayDeque<Sample>()
    private val candidates = ArrayDeque<Sample>()
    private var roomId = ""

    /** IP 可以复用，只有同一次建房的重连才能继承时钟。 */
    @Synchronized
    fun connectRoom(id: String) {
        if (id.isBlank() || id != roomId) reset()
        roomId = id
        candidates.clear()
    }

    /**
     * @param t1 客户端发出
     * @param t2 主机收到
     * @param t3 主机发出
     * @param t4 客户端收到
     */
    @Synchronized
    fun onPong(t1: Long, t2: Long, t3: Long, t4: Long) {
        val rtt = (t4 - t1) - (t3 - t2)
        if (rtt < 0 || rtt > 3_000_000) return
        val offset = ((t1 - t2) + (t4 - t3)) / 2.0
        val next = Sample(rtt, offset)
        val best = samples.minByOrNull { it.rttUs }
        // 允许单程排队引起的误差。单个离群点不替换低延迟样本，也不让演奏停下。
        if (samples.size >= READY_SAMPLES && best != null &&
            kotlin.math.abs(offset - best.offsetUs) > 100_000.0 + (rtt + best.rttUs) / 2.0) {
            val first = candidates.firstOrNull()
            if (first != null && kotlin.math.abs(first.offsetUs - offset) > 30_000.0 + (rtt + first.rttUs) / 2.0)
                candidates.clear()
            candidates.addLast(next)
            if (candidates.size < 3) return
            samples.clear()
            samples.addAll(candidates)
            candidates.clear()
            return
        }
        candidates.clear()
        samples.addLast(next)
        while (samples.size > WINDOW) samples.removeFirst()
    }

    @get:Synchronized
    val ready: Boolean get() = samples.size >= READY_SAMPLES

    /** @return (offsetUs, rttUs)，没有样本时 null */
    @Synchronized
    fun best(): Pair<Double, Long>? {
        val s = samples.minByOrNull { it.rttUs } ?: return null
        return s.offsetUs to s.rttUs
    }

    @Synchronized
    fun reset() {
        roomId = ""
        candidates.clear()
        samples.clear()
    }

    companion object {
        const val WINDOW = 16
        const val READY_SAMPLES = 5
    }
}
