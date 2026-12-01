package io.github.dsqrwym.hdrhistogram.iterators

import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg

/**
 * An iterator that aggregates histogram counts into logarithmically growing buckets starting at
 * [valueUnitsInFirstBucket] and multiplying the bucket boundary by [logBase] on each step,
 * terminating once all recorded values have been exhausted
 *
 * The yielded [HistogramIterationValue] instance is reused across steps (zero allocation). For
 * repeated traversals, keep one [LogarithmicIterator] instance and call [reset] before each pass.
 *
 * **Usage example / 使用示例:**
 * ```kotlin
 * val iterator = LogarithmicIterator(histogram, valueUnitsInFirstBucket = 10L, logBase = 2.0)
 * while (iterator.hasNext()) {
 *     val v = iterator.next()
 *     println("<= ${v.valueIteratedTo}: +${v.countAddedInThisIterationStep}")
 * }
 * ```
 *
 * 从 [valueUnitsInFirstBucket] 起、每步按倍率 [logBase] 指数增长分箱聚合遍历直方图的迭代器，
 * 直到所有已记录样本耗尽
 *
 * 迭代返回的 [HistogramIterationValue] 会在各步之间原地复用（零分配）。如需高频重复遍历，
 * 可复用同一个 [LogarithmicIterator] 实例并在每轮前调用 [reset]
 *
 * @param histogram The histogram to iterate over. Must not be modified during iteration.
 *        要遍历的直方图。迭代期间不得被修改
 * @param valueUnitsInFirstBucket Width (in value units) of the first bucket. Must be > 0.
 *        第一个分箱的宽度（数值单位），必须 > 0
 * @param logBase Multiplier applied to the bucket boundary on each step. Must be finite and > 1.0.
 *        每步边界的放大倍率，必须为有限值且 > 1.0
 * @throws IllegalArgumentException if [valueUnitsInFirstBucket] <= 0 or [logBase] is not finite
 *         and > 1.0
 *         如果 [valueUnitsInFirstBucket] <= 0 或 [logBase] 非有限值或 <= 1.0 则抛出异常
 *
 * @see HistogramCoreAlg.logarithmicBucketValues
 * @see HistogramIterationValue
 */
class LogarithmicIterator(
    histogram: HistogramCoreAlg,
    valueUnitsInFirstBucket: Long,
    logBase: Double,
) : AbstractHistogramIterator(histogram) {
    private var valueUnitsInFirstBucket: Long = 0L
    private var logBase: Double = 0.0
    private var nextValueReportingLevel: Double = 0.0
    private var currentStepHighestValueReportingLevel: Long = 0L
    private var currentStepLowestValueReportingLevel: Long = 0L

    init {
        reset(histogram, valueUnitsInFirstBucket, logBase)
    }

    /**
     * Reset this iterator on the same histogram with new logarithmic bucket parameters
     *
     * 在同一张直方图上使用新的对数分箱参数重置此迭代器
     */
    fun reset(valueUnitsInFirstBucket: Long, logBase: Double) {
        reset(histogram, valueUnitsInFirstBucket, logBase)
    }

    /**
     * Reset this iterator on another [histogram] with new logarithmic bucket parameters
     *
     * 切换到另一张 [histogram] 并使用新的对数分箱参数重置此迭代器
     */
    fun reset(histogram: HistogramCoreAlg, valueUnitsInFirstBucket: Long, logBase: Double) {
        require(valueUnitsInFirstBucket > 0L) {
            "valueUnitsInFirstBucket must be > 0, was $valueUnitsInFirstBucket"
        }
        require(logBase > 1.0 && !logBase.isNaN() && !logBase.isInfinite()) {
            "logBase must be finite and > 1.0, was $logBase"
        }
        this.valueUnitsInFirstBucket = valueUnitsInFirstBucket
        this.logBase = logBase
        super.reset(histogram)
    }

    override fun resetSubclassState() {
        nextValueReportingLevel = valueUnitsInFirstBucket.toDouble()
        currentStepHighestValueReportingLevel = nextValueReportingLevel.toLong() - 1L
        currentStepLowestValueReportingLevel = histogram.lowestEquivalentValue(currentStepHighestValueReportingLevel)
    }

    override fun hasNext(): Boolean {
        // 与官方 Java 一致：检查下一个对数边界所在的底层抽屉是否还在当前非空抽屉范围内
        return super.hasNext() || histogram.lowestEquivalentValue(nextValueReportingLevel.toLong()) < nextValueAtIndex
    }

    override fun incrementIterationLevel() {
        nextValueReportingLevel *= logBase
        currentStepHighestValueReportingLevel = nextValueReportingLevel.toLong() - 1L
        currentStepLowestValueReportingLevel = histogram.lowestEquivalentValue(currentStepHighestValueReportingLevel)
    }

    override fun getValueIteratedTo(): Long = currentStepHighestValueReportingLevel

    override fun reachedIterationLevel(): Boolean {
        return currentValueAtIndex >= currentStepLowestValueReportingLevel
                || currentIndex >= histogram.countsArrayLength - 1
    }
}
