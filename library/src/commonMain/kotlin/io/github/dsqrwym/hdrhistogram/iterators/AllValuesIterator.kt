package io.github.dsqrwym.hdrhistogram.iterators

import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg

/**
 * An iterator that visits every bucket in the histogram's counts array (including zero-count
 * buckets) from index `0` to `countsArrayLength - 1`.
 *
 * Unlike [RecordedValuesIterator], this iterator always visits all `countsArrayLength` slots even
 * on an empty histogram (where `percentile` is `Double.NaN` because `totalCount == 0`)
 *
 * **Usage example / 使用示例:**
 * ```kotlin
 * val iterator = AllValuesIterator(histogram)
 * while (iterator.hasNext()) {
 *     val v = iterator.next()
 *     println("${v.valueIteratedTo}: ${v.countAtValueIteratedTo}")
 * }
 * ```
 *
 * 从下标 `0` 到 `countsArrayLength - 1` 遍历直方图全部计数桶（包括计数为 0 的空桶）的迭代器
 *
 * 与 [RecordedValuesIterator] 不同，即使在空直方图上它也会遍历全部 `countsArrayLength` 个槽位
 * （此时因 `totalCount == 0`，`percentile` 为 `Double.NaN`，与官方 Java 一致）
 *
 * @param histogram The histogram to iterate over. Must not be modified during iteration.
 *        要遍历的直方图。迭代期间不得被修改
 *
 * @see HistogramCoreAlg.allValues
 * @see HistogramIterationValue
 */
class AllValuesIterator(histogram: HistogramCoreAlg) : AbstractHistogramIterator(histogram) {
    private var visitedIndex: Int = -1

    init {
        reset(histogram)
    }

    override fun resetSubclassState() {
        visitedIndex = -1
    }

    override fun incrementIterationLevel() {
        visitedIndex = currentIndex
    }

    override fun reachedIterationLevel(): Boolean {
        return visitedIndex != currentIndex
    }

    override fun hasNext(): Boolean {
        if (histogram.totalCount != arrayTotalCount) {
            throw IllegalStateException("Histogram has been modified during iteration")
        }
        // 与官方 AllValuesIterator 一致：走完所有物理槽位才结束
        return currentIndex < histogram.countsArrayLength - 1
    }
}