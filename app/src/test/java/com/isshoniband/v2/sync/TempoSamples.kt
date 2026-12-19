package com.isshoniband.v2.sync

import kotlin.random.Random

/** 一次测试进程共用四个随机速度。可从测试报告复制随机种子，设置 ISSHONI_BPM_SEED 复现。 */
internal object TempoSamples {
    val seed = System.getenv("ISSHONI_BPM_SEED")?.toLongOrNull() ?: Random.nextLong()
    private val random = Random(seed)
    private val split = (RoomBpmRange.first + RoomBpmRange.last) / 2
    private fun below() = random.nextInt(RoomBpmRange.first, split + 1)
    private fun above() = random.nextInt(split + 1, RoomBpmRange.last)
    private fun fraction() = random.nextInt(1, 100)
    val four = listOf(Grid().withManualTempo(below()), Grid().withManualTempo(above()),
        Grid().withAutoTempo(below() * 100 + fraction()), Grid().withAutoTempo(above() * 100 + fraction()))

    init {
        println("ISSHONI_BPM_SEED=$seed BPM=" + four.joinToString { it.tempoLabel })
    }
}
