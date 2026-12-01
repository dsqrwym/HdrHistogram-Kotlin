package io.github.dsqrwym.hdrhistogram.iterators

import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg

/**
 * An iterator that aggregates histogram counts into fixed-width linear buckets of size
 * [valueUnitsPerBucket] (e.g. `0..9`, `10..19`, `20..29` for step `10`), terminating once all
 * recorded values have been exhausted.
 *
 * The yielded [HistogramIterationValue] instance is reused across steps (zero allocation). For
 * repeated traversals, keep one [LinearIterator] instance and call [reset] before each pass
 *
 * **Usage example / 使用示例:**
 * ```kotlin
 * val iterator = LinearIterator(histogram, valueUnitsPerBucket = 100L)
 * while (iterator.hasNext()) {
 *     val v = iterator.next()
 *     println("<= ${v.valueIteratedTo}: +${v.countAddedInThisIterationStep}")
 * }
 * ```
 *
 * 按固定等宽步长 [valueUnitsPerBucket] 分箱聚合遍历直方图的迭代器
 * （例如步长 10 时依次汇报 `0..9`、`10..19`、`20..29`……），直到所有已记录样本耗尽
 *
 * 迭代返回的 [HistogramIterationValue] 会在各步之间原地复用（零分配）。如需高频重复遍历，
 * 可复用同一个 [LinearIterator] 实例并在每轮前调用 [reset]
 *
 * @param histogram The histogram to iterate over. Must not be modified during iteration.
 *        要遍历的直方图。迭代期间不得被修改
 * @param valueUnitsPerBucket Fixed width (in value units) of each linear bucket. Must be > 0.
 *        每个线性分箱的固定宽度（数值单位），必须 > 0
 * @throws IllegalArgumentException if [valueUnitsPerBucket] <= 0.
 *         如果 [valueUnitsPerBucket] <= 0 则抛出异常
 *
 * @see HistogramCoreAlg.linearBucketValues
 * @see HistogramIterationValue
 */
class LinearIterator(
    histogram: HistogramCoreAlg,
    valueUnitsPerBucket: Long,
) : AbstractHistogramIterator(histogram) {
    // 每个线性分箱的宽
    private var valueUnitsPerBucket: Long = 0L

    // 当前箱子要汇报的右边界
    private var currentStepHighestValueReportingLevel: Long = 0L

    // 当前箱子右边界对应的底层抽屉左边界（用于和 currentValueAtIndex 精准对齐比较）
    private var currentStepLowestValueReportingLevel: Long = 0L

    init {
        reset(histogram, valueUnitsPerBucket)
    }

    /**
     * Reset this iterator on the same histogram with a new [valueUnitsPerBucket]
     *
     * 在同一张直方图上使用新的线性步长 [valueUnitsPerBucket] 重置此迭代器
     */
    fun reset(valueUnitsPerBucket: Long) {
        reset(histogram, valueUnitsPerBucket)
    }

    /**
     * Reset this iterator on another [histogram] with a new [valueUnitsPerBucket]
     *
     * 切换到另一张 [histogram] 并使用新的线性步长 [valueUnitsPerBucket] 重置此迭代器
     */
    fun reset(histogram: HistogramCoreAlg, valueUnitsPerBucket: Long) {
        require(valueUnitsPerBucket > 0L) {
            "valueUnitsPerBucket must be > 0, was $valueUnitsPerBucket"
        }
        this.valueUnitsPerBucket = valueUnitsPerBucket
        super.reset(histogram)
    }

    override fun resetSubclassState() {
        currentStepHighestValueReportingLevel = valueUnitsPerBucket - 1L
        currentStepLowestValueReportingLevel =
            histogram.lowestEquivalentValue(currentStepHighestValueReportingLevel)
    }

    override fun hasNext(): Boolean {
        if (super.hasNext()) return true
        // 若下一步边界仍落在当前非空物理槽的等价区间内，继续吐完该槽（与官方 Java 一致）
        return currentStepHighestValueReportingLevel < nextValueAtIndex
    }

    override fun incrementIterationLevel() {
        currentStepHighestValueReportingLevel += valueUnitsPerBucket
        currentStepLowestValueReportingLevel = histogram.lowestEquivalentValue(currentStepHighestValueReportingLevel)
    }

    override fun getValueIteratedTo(): Long = currentStepHighestValueReportingLevel

    override fun reachedIterationLevel(): Boolean {
        return currentValueAtIndex >= currentStepLowestValueReportingLevel
                || currentIndex >= histogram.countsArrayLength - 1
    }
}