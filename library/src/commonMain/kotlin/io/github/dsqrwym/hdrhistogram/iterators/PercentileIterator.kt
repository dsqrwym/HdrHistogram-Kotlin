package io.github.dsqrwym.hdrhistogram.iterators

import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import kotlin.math.ln
import kotlin.math.pow

/**
 * An iterator that steps through histogram values at exponentially denser percentile levels,
 * dividing each remaining half-distance to `100%` into [percentileTicksPerHalfDistance] equal
 * steps and always finishing with a final `100%` point on non-empty histograms
 *
 * The yielded [HistogramIterationValue] instance is reused across steps (zero allocation). For
 * repeated reporting loops, keep one [PercentileIterator] instance and call [reset] before each
 * pass
 *
 * **Usage example / 使用示例:**
 * ```kotlin
 * val iterator = PercentileIterator(histogram, percentileTicksPerHalfDistance = 5)
 * while (iterator.hasNext()) {
 *     val v = iterator.next()
 *     println("p${v.percentileLevelIteratedTo} = ${v.valueIteratedTo}")
 * }
 * // Reuse on another snapshot without allocating / 零分配复用：
 * iterator.reset(nextHistogram)
 * ```
 *
 * 按指数加密百分位刻度遍历直方图的迭代器：从 `0%` 起，将每个“距离 100% 的剩余半程”均分为
 * [percentileTicksPerHalfDistance] 个等距刻度，非空直方图最后必定补一个 `100%` 收尾点
 *
 * 迭代返回的 [HistogramIterationValue] 会在各步之间原地复用（零分配）。在高频上报场景中，
 * 可复用同一个 [PercentileIterator] 实例并在每轮遍历前调用 [reset]
 *
 * @param histogram The histogram to iterate over. Must not be modified during iteration
 *        要遍历的直方图。迭代期间不得被修改
 * @param percentileTicksPerHalfDistance Number of equal-sized ticks per remaining half-distance
 *        to `100%`. Must be >= 1. Defaults to 5
 *        每个剩余半程切分的等距刻度数，必须 >= 1，默认为 5
 * @throws IllegalArgumentException if [percentileTicksPerHalfDistance] < 1.
 *         如果 [percentileTicksPerHalfDistance] < 1 则抛出异常
 *
 * @see HistogramCoreAlg.percentiles
 * @see HistogramIterationValue
 */
class PercentileIterator(
    histogram: HistogramCoreAlg,
    percentileTicksPerHalfDistance: Int = 5,
) : AbstractHistogramIterator(histogram) {
    // 每个半程切几刀
    private var percentileTicksPerHalfDistance: Int = 0
    private var percentileLevelToIterateTo: Double = 0.0
    private var reachedLastRecordedValue: Boolean = false

    init {
        reset(histogram, percentileTicksPerHalfDistance)
    }

    /**
     * Reset this iterator to run a fresh pass over the same histogram.
     *
     * 在同一张直方图上重置此迭代器，以便零分配重新遍历
     *
     * @param percentileTicksPerHalfDistance Number of ticks per half-distance (must be >= 1).
     *        每个剩余半程的刻度数（必须 >= 1）
     * @throws IllegalArgumentException if [percentileTicksPerHalfDistance] < 1.
     *         如果 [percentileTicksPerHalfDistance] < 1 则抛出异常
     */
    fun reset(percentileTicksPerHalfDistance: Int) {
        reset(histogram, percentileTicksPerHalfDistance)
    }

    /**
     * Reset this iterator to run a fresh pass over another [histogram].
     *
     * 切换到另一张 [histogram] 并重置此迭代器，以便零分配复用
     *
     * @param histogram The new histogram to iterate over.
     *        要遍历的新直方图。
     * @param percentileTicksPerHalfDistance Number of ticks per half-distance (must be >= 1).
     *        每个剩余半程的刻度数（必须 >= 1）
     * @throws IllegalArgumentException if [percentileTicksPerHalfDistance] < 1.
     *         如果 [percentileTicksPerHalfDistance] < 1 则抛出异常
     */
    fun reset(histogram: HistogramCoreAlg, percentileTicksPerHalfDistance: Int) {
        require(percentileTicksPerHalfDistance >= 1) {
            "percentileTicksPerHalfDistance must be >= 1, was $percentileTicksPerHalfDistance"
        }
        this.percentileTicksPerHalfDistance = percentileTicksPerHalfDistance
        super.reset(histogram)
    }

    override fun resetSubclassState() {
        percentileLevelToIterateTo = 0.0
        reachedLastRecordedValue = false
    }

    override fun hasNext(): Boolean {
        if (super.hasNext()) return true

        // 样本全部扫完后（totalCountToCurrentIndex == arrayTotalCount）： 只要直方图不是空的，且还没补过 100% 终结点，就再强制多跑最后一步 100%
        if (!reachedLastRecordedValue && arrayTotalCount > 0L) {
            percentileLevelToIterateTo = 100.0
            reachedLastRecordedValue = true
            return true
        }
        return false
    }

    override fun incrementIterationLevel() {
        // 如果已经到了 100.0%，不要再往下算（避免 100.0 / (100.0 - 100.0) 除以 0 得到 Infinity）
        if (percentileLevelToIterateTo >= 100.0) return

        // 算当前已经跨过了几个半程：halfDistance = floor(log2(100 / (100 - p)))
        val halfDistance = (ln(100.0 / (100.0 - percentileLevelToIterateTo)) / ln(2.0)).toLong()

        // 算当前尺度下把 0~100% 等分成多少份：ticks * 2^(halfDistance + 1)
        val percentileReportingTicks = percentileTicksPerHalfDistance * 2.0.pow((halfDistance + 1L).toDouble()).toLong()

        // 目标百分位往前推进 1 格
        percentileLevelToIterateTo += 100.0 / percentileReportingTicks
    }

    override fun reachedIterationLevel(): Boolean {
        if (countAtThisValue == 0L) return false

        // 算截至当前抽屉的实际累计百分比
        val currentPercentile = (100.0 * totalCountToCurrentIndex.toDouble()) / arrayTotalCount

        // 只要实际累计百分比已经追上 即 >= 目标百分位，就汇报
        return currentPercentile >= percentileLevelToIterateTo
    }

    override fun getPercentileIteratedTo(): Double = percentileLevelToIterateTo
}