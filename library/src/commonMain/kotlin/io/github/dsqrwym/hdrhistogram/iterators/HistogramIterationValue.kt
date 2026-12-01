package io.github.dsqrwym.hdrhistogram.iterators

/**
 * Represents a value point visited while iterating through a histogram, together with its
 * cumulative statistics.
 *
 * **Reuse warning:** Built-in iterators reuse and mutate a **single** [HistogramIterationValue]
 * instance across all steps to stay allocation-free (matching the official Java implementation).
 * Do not store the yielded reference directly in a collection; extract the fields you need inside
 * the loop or call [copy] to take an independent snapshot.
 *
 * 表示直方图迭代过程中访问到的一个数据点及其累计统计信息。
 *
 * **复用提示：** 内置迭代器会在整次遍历中**原地复用同一个** [HistogramIterationValue] 实例
 * 以避免堆分配（与官方 Java 实现一致）。不要把迭代返回的对象引用直接放进集合；请在循环内提取
 * 需要的字段，或调用 [copy] 获取独立快照
 */
class HistogramIterationValue internal constructor() {
    /**
     * The value level iterated to in this step
     *
     * 本步迭代到达的目标刻度
     */
    var valueIteratedTo: Long = 0L
        private set

    /**
     * The value level iterated from like the previous step's [valueIteratedTo] `0` on first step
     *
     * 本步迭代的起始刻度 即 上一步的 [valueIteratedTo] 首部为 `0`
     */
    var valueIteratedFrom: Long = 0L
        private set

    /**
     * The count recorded in bucket corresponding to [valueIteratedTo]
     *
     * [valueIteratedTo] 所对应的刻度桶中的计数
     */
    var countAtValueIteratedTo: Long = 0L
        private set

    /**
     * Cumulative count of all recorded values up to and including [valueIteratedTo].
     *
     * 截至 [valueIteratedTo]（含）的累计记录总数
     */
    var totalCountToThisValue: Long = 0L
        private set

    /**
     * The count added to [totalCountToThisValue] during this iteration step.
     * May be smaller than [countAtValueIteratedTo] (even `0`) when multiple iteration steps stop
     * within the same equivalent value bucket, for example, several percentile ticks landing on
     * one heavily populated bucket.
     *
     * 本步迭代向 [totalCountToThisValue] 新累加的计数。
     * 当多个迭代步停留在同一个等价桶内（例如多个百分位刻度落在同一个高密桶）时，该值可能小于 [countAtValueIteratedTo]甚至为 `0`
     */
    var countAddedInThisIterationStep: Long = 0L
        private set

    /**
     * Cumulative sum of `count * highestEquivalentValue` up to and including [valueIteratedTo].`
     *
     * 截至 [valueIteratedTo]（含）的累计值总和 按 `count * highestEquivalentValue` 累加
     */
    var totalValueToThisValue: Long = 0L
        private set

    /**
     * Actual cumulative percentile (`0.0..100.0`) reached at [valueIteratedTo].
     *
     * 截至 [valueIteratedTo] 实际达到的累计百分位（`0.0..100.0`）
     */
    var percentile: Double = 0.0
        private set

    /**
     * The percentile level requested/iterated to by the iterator in this step.
     *
     * 迭代器在本步 目标推进到 的百分位刻度。
     */
    var percentileLevelIteratedTo: Double = 0.0
        private set

    internal fun set(
        valueIteratedTo: Long,
        valueIteratedFrom: Long,
        countAtValueIteratedTo: Long,
        countAddedInThisIterationStep: Long,
        totalCountToThisValue: Long,
        totalValueToThisValue: Long,
        percentile: Double,
        percentileLevelIteratedTo: Double,
    ) {
        this.valueIteratedTo = valueIteratedTo
        this.valueIteratedFrom = valueIteratedFrom
        this.countAtValueIteratedTo = countAtValueIteratedTo
        this.countAddedInThisIterationStep = countAddedInThisIterationStep
        this.totalCountToThisValue = totalCountToThisValue
        this.totalValueToThisValue = totalValueToThisValue
        this.percentile = percentile
        this.percentileLevelIteratedTo = percentileLevelIteratedTo
    }

    internal fun reset() {
        valueIteratedTo = 0L
        valueIteratedFrom = 0L
        countAtValueIteratedTo = 0L
        countAddedInThisIterationStep = 0L
        totalCountToThisValue = 0L
        totalValueToThisValue = 0L
        percentile = 0.0
        percentileLevelIteratedTo = 0.0
    }

    /**
     * Create an independent snapshot of the current iteration value.
     *
     * Use this when you need to retain values after the iterator advances, for example, collecting
     * iteration results into a list
     *
     * 创建当前迭代值的独立副本
     *
     * 当你需要在迭代器继续推进后保留数据例如收集到列表中时调用此方法
     *
     * @return A new [HistogramIterationValue] containing the same field values.
     *         包含相同字段值的新 [HistogramIterationValue] 实例
     */
    fun copy(): HistogramIterationValue = HistogramIterationValue().also {
        it.set(
            valueIteratedTo = valueIteratedTo,
            valueIteratedFrom = valueIteratedFrom,
            countAtValueIteratedTo = countAtValueIteratedTo,
            countAddedInThisIterationStep = countAddedInThisIterationStep,
            totalCountToThisValue = totalCountToThisValue,
            totalValueToThisValue = totalValueToThisValue,
            percentile = percentile,
            percentileLevelIteratedTo = percentileLevelIteratedTo,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistogramIterationValue) return false
        return valueIteratedTo == other.valueIteratedTo
                && valueIteratedFrom == other.valueIteratedFrom
                && countAtValueIteratedTo == other.countAtValueIteratedTo
                && countAddedInThisIterationStep == other.countAddedInThisIterationStep
                && totalCountToThisValue == other.totalCountToThisValue
                && totalValueToThisValue == other.totalValueToThisValue
                && percentile.toBits() == other.percentile.toBits()
                && percentileLevelIteratedTo.toBits() == other.percentileLevelIteratedTo.toBits()
    }

    override fun hashCode(): Int {
        var result = valueIteratedTo.hashCode()
        result = 31 * result + valueIteratedFrom.hashCode()
        result = 31 * result + countAtValueIteratedTo.hashCode()
        result = 31 * result + countAddedInThisIterationStep.hashCode()
        result = 31 * result + totalCountToThisValue.hashCode()
        result = 31 * result + totalValueToThisValue.hashCode()
        result = 31 * result + percentile.toBits().hashCode()
        result = 31 * result + percentileLevelIteratedTo.toBits().hashCode()
        return result
    }

    override fun toString(): String {
        return "HistogramIterationValue(" +
                "valueIteratedTo=$valueIteratedTo," +
                " valueIteratedFrom=$valueIteratedFrom," +
                " countAtValueIteratedTo=$countAtValueIteratedTo," +
                " countAddedInThisIterationStep=$countAddedInThisIterationStep," +
                " totalCountToThisValue=$totalCountToThisValue," +
                " totalValueToThisValue=$totalValueToThisValue," +
                " percentile=$percentile," +
                " percentileLevelIteratedTo=$percentileLevelIteratedTo" +
                ")"
    }
}