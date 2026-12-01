package io.github.dsqrwym.hdrhistogram.iterators

import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg

/**
 * An iterator that visits every recorded (non-zero) value bucket in the histogram at its finest
 * underlying resolution, skipping empty buckets and stopping once all recorded samples are seen.
 *
 * The yielded [HistogramIterationValue] instance is reused across steps (zero allocation). For
 * repeated traversals, keep one [RecordedValuesIterator] and call [reset] before each pass
 *
 * **Usage example / 使用示例:**
 * ```kotlin
 * val iterator = RecordedValuesIterator(histogram)
 * while (iterator.hasNext()) {
 *     val v = iterator.next()
 *     println("${v.valueIteratedTo}: ${v.countAtValueIteratedTo}")
 * }
 * // Reuse on another snapshot without allocating / 零分配复用：
 * iterator.reset(nextHistogram)
 * ```
 *
 * 按直方图底层最细分辨率遍历所有非零记录桶的迭代器，自动跳过空桶，并在遍历完所有已记录样本后停止
 *
 * 迭代返回的 [HistogramIterationValue] 会在各步之间原地复用（零分配）。如需高频重复遍历，
 * 可复用同一个 [RecordedValuesIterator] 实例并在每轮前调用 [reset]
 *
 * @param histogram The histogram to iterate over. Must not be modified during iteration.
 *        要遍历的直方图。迭代期间不得被修改
 *
 * @see HistogramCoreAlg.recordedValues
 * @see HistogramIterationValue
 */
class RecordedValuesIterator(histogram: HistogramCoreAlg) : AbstractHistogramIterator(histogram) {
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
        return histogram.countAtIndex(currentIndex) != 0L && visitedIndex != currentIndex
    }
}