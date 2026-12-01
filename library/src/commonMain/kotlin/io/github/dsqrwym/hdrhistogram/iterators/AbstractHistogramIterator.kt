package io.github.dsqrwym.hdrhistogram.iterators

import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg

/**
 * Base iterator shared by all built-in histogram iterators.
 *
 * This class is `sealed` and cannot be subclassed outside this library. Use the traversal methods
 * on [HistogramCoreAlg] (such as [HistogramCoreAlg.recordedValues] or [HistogramCoreAlg.percentiles])
 * for general iteration, or instantiate a concrete iterator (e.g. [PercentileIterator]) and call
 * `reset(...)` between passes when zero-allocation reuse is required
 *
 * **Concurrent modification:** If the histogram's `totalCount` changes while iterating, [hasNext]
 * and [next] throw [IllegalStateException]
 *
 * 所有内置直方图迭代器的公共基类。
 *
 * 本类为密封类（`sealed`），外部代码不可继承。常规遍历请直接调用 [HistogramCoreAlg] 上的方法
 * （如 [HistogramCoreAlg.recordedValues]、[HistogramCoreAlg.percentiles]）；
 * 若需要零分配高频复用，可直接实例化具体迭代器（如 [PercentileIterator]）并在每轮遍历前调用 `reset(...)`
 *
 * **并发修改检测：** 迭代期间若直方图 `totalCount` 发生变化，[hasNext] 与 [next] 会抛出
 * [IllegalStateException]
 */
sealed class AbstractHistogramIterator(internal var histogram: HistogramCoreAlg) : Iterator<HistogramIterationValue> {
    internal var arrayTotalCount: Long = 0L

    internal var currentIndex: Int = 0

    /** `valueFromIndex(currentIndex)` 即左边界*/
    internal var currentValueAtIndex: Long = 0L

    /** `valueFromIndex(currentIndex + 1)` 即下个桶对的左边界 或者当前桶的右边界 + 1*/
    internal var nextValueAtIndex: Long = 0L

    internal var prevValueIteratedTo: Long = 0L
    internal var totalCountToPrevIndex: Long = 0L

    internal var totalCountToCurrentIndex: Long = 0L
    internal var totalValueToCurrentIndex: Long = 0L

    /** `histogram.countAtIndex(currentIndex)`当前桶的计数*/
    internal var countAtThisValue: Long = 0L

    // 防止多个迭代器停留在同一个计数槽时重复累加 countAtThisValue
    private var freshSubBucket: Boolean = true
    private val currentIterationValue = HistogramIterationValue()

    /**
     * Reset this iterator to run a fresh pass over the same histogram with the current settings
     *
     * 在同一张直方图上沿用当前配置重置此迭代器，以便零分配重新遍历
     */
    fun reset() {
        reset(histogram)
    }

    /**
     * Reset this iterator to run a fresh pass over another [histogram] with the current settings
     *
     * 切换到另一张 [histogram] 并沿用当前配置重置此迭代器，以便零分配复用
     *
     * @param histogram The new histogram to iterate over.
     *        要遍历的新直方图
     */
    fun reset(histogram: HistogramCoreAlg) {
        resetIterator(histogram)
        resetSubclassState()
    }

    internal abstract fun resetSubclassState()
    private fun resetIterator(histogramCoreAlg: HistogramCoreAlg) {
        histogram = histogramCoreAlg
        arrayTotalCount = histogramCoreAlg.totalCount
        currentIndex = 0
        currentValueAtIndex = 0L
        nextValueAtIndex = 1L shl histogramCoreAlg.unitMagnitude
        prevValueIteratedTo = 0L
        totalCountToPrevIndex = 0L
        totalCountToCurrentIndex = 0L
        totalValueToCurrentIndex = 0L
        countAtThisValue = 0L
        freshSubBucket = true
        currentIterationValue.reset()
    }

    internal abstract fun incrementIterationLevel()
    internal abstract fun reachedIterationLevel(): Boolean

    internal open fun getPercentileIteratedTo(): Double {
        return (100.0 * totalCountToCurrentIndex.toDouble()) / arrayTotalCount
    }

    internal open fun getValueIteratedTo(): Long {
        return histogram.highestEquivalentValue(currentValueAtIndex)
    }

    private fun exhaustedSubBuckets(): Boolean {
        return currentIndex >= histogram.countsArrayLength
    }

    private fun incrementSubBucket() {
        freshSubBucket = true
        currentIndex++
        currentValueAtIndex = nextValueAtIndex
        nextValueAtIndex = histogram.valueFromIndex(currentIndex + 1)
    }

    /**
     * Returns `true` if the iteration has more elements
     *
     * 如果迭代中还有下一个元素，返回 `true`
     *
     * @throws IllegalStateException if the histogram was modified during iteration.
     *         如果在迭代期间直方图被修改则抛出异常
     */
    override fun hasNext(): Boolean {
        if (histogram.totalCount != arrayTotalCount) {
            throw IllegalStateException("Histogram has been modified during iteration")
        }
        return totalCountToCurrentIndex < arrayTotalCount
    }

    /**
     * Returns the next [HistogramIterationValue] in the iteration.
     *
     * **Note:** The returned [HistogramIterationValue] instance is reused and mutated in place on
     * subsequent calls; extract fields inside the loop or call [HistogramIterationValue.copy]
     * before advancing the iterator
     *
     * 返回迭代中的下一个 [HistogramIterationValue]。
     *
     * **注意：** 返回的 [HistogramIterationValue] 实例会在后续调用中被原地复用覆写；
     * 如需在循环外保存结果，请在推进迭代前提取所需字段或调用 [HistogramIterationValue.copy]
     *
     * @throws NoSuchElementException if the iteration has no more elements.
     *         如果已没有更多元素则抛出异常
     * @throws IllegalStateException if the histogram was modified during iteration.
     *         如果在迭代期间直方图被修改则抛出异常
     */
    override fun next(): HistogramIterationValue {
        while (!exhaustedSubBuckets()) {
            countAtThisValue = histogram.countAtIndex(currentIndex)

            // 第一次进入才需要累加；空槽跳过 highestEquivalentValue 位运算
            if (freshSubBucket) {
                if (countAtThisValue != 0L) {
                    totalCountToCurrentIndex += countAtThisValue
                    totalValueToCurrentIndex += countAtThisValue * histogram.highestEquivalentValue(currentValueAtIndex)
                }
                freshSubBucket = false
            }

            // 到达汇报点
            if (reachedIterationLevel()) {
                val valueIteratedTo = getValueIteratedTo()
                currentIterationValue.set(
                    valueIteratedTo = valueIteratedTo,
                    valueIteratedFrom = prevValueIteratedTo,
                    countAtValueIteratedTo = countAtThisValue,
                    countAddedInThisIterationStep = totalCountToCurrentIndex - totalCountToPrevIndex,
                    totalCountToThisValue = totalCountToCurrentIndex,
                    totalValueToThisValue = totalValueToCurrentIndex,
                    percentile = (100.0 * totalCountToCurrentIndex.toDouble()) / arrayTotalCount,
                    percentileLevelIteratedTo = getPercentileIteratedTo(),
                )
                prevValueIteratedTo = valueIteratedTo
                totalCountToPrevIndex = totalCountToCurrentIndex
                incrementIterationLevel()
                if (histogram.totalCount != arrayTotalCount) {
                    throw IllegalStateException("Histogram has been modified during iteration")
                }
                return currentIterationValue
            }

            incrementSubBucket()
        }

        if (histogram.totalCount != arrayTotalCount || totalCountToCurrentIndex > arrayTotalCount) {
            throw IllegalStateException("Histogram has been modified during iteration")
        }

        throw NoSuchElementException("No more elements in iteration")
    }
}