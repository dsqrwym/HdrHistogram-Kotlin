@file:Suppress("NOTHING_TO_INLINE")

package io.github.dsqrwym.hdrhistogram

import io.github.dsqrwym.hdrhistogram.iterators.*
import kotlin.math.ceil
import kotlin.math.nextDown
import kotlin.math.sqrt

abstract class HistogramCoreAlg(
    /**
     * 最小和分辨单位，以纳秒为基础。
     * 任何小于它的值都会被视为 0 .
     */
    val lowestDiscernibleValue: Long = 1_000,
    /**
     * 最大输入值
     */
    val highestTrackableValue: Long,
    /**
     * 精度等级，越大越精确
     * 0    -   100%   相对分辨率
     * 1    -   10%    相对分辨率
     * 2    -   1%     相对分辨率
     * 3    -   0.1%   相对分辨率
     * 4    -   0.01%  相对分辨率
     * 5    -   0.001% 相对分辨率
     */
    val numberOfSignificantValueDigits: Int = 3
) {

    init {
        require(lowestDiscernibleValue >= 1) { "lowestDiscernibleValue must be positive" }
        // 后面要进行 ×2 等计算，所以不能让 Long 溢出
        require(lowestDiscernibleValue <= Long.MAX_VALUE / 2L)
        // 至少要达到最低分辨率尺度的两倍，否则没有意义
        require(highestTrackableValue >= lowestDiscernibleValue * 2) { "highestTrackableValue must be bigger than or equal to twice of lowestDiscernibleValue" }
        // 必须先校验精度范围：subBucketCountMagnitude 会调用 powerOf10，
        // 精度超限时那边会先抛出指数越界，掩盖真正的错误原因。
        require(numberOfSignificantValueDigits in 0..5) { "numberOfSignificantValueDigits must be between 0 and 5" }
    }

    /**
     * 最低可辨识值的二进制数量级，用于确定 Histogram 内部的基础数值尺度即所有内部计算都会先除以这个基础缩放因子（通过右移实现）。
     */
    val unitMagnitude = lowestDiscernibleValue.floorLog2()

    /**
     * 根据用户要求的有效数字精度，计算一个 bucket 至少需要多少个 sub-bucket，并将这个数量向上取整到最接近的 2 的幂即数量级/指数
     */
    val subBucketCountMagnitude = (2L * powerOf10(numberOfSignificantValueDigits)).ceilLog2()

    init {
        // 两者之和超过 62 会让 bucketIndex 的 1L shl(...) 溢出，官方同样以此为上限
        require(subBucketCountMagnitude + unitMagnitude <= 62) {
            "Cannot represent $numberOfSignificantValueDigits significant digits beyond lowestDiscernibleValue"
        }
    }

    /** 最低可辨识值的位掩码，用于截断低位噪声 */
    val unitMagnitudeMask: Long = (1L shl unitMagnitude) - 1L

    /**
     * 子桶数量的一半即假设子桶总数 N = 2^k 得出 子桶总数的一半就是 N/2 = 2^K / 2
     */
    val subBucketHalfCountMagnitude = subBucketCountMagnitude - 1

    /**
     * 1 二进制中就是 01 左移子桶的指数得出子桶的数量
     */
    val subBucketCount = 1L shl subBucketCountMagnitude

    /**
     * 子桶总数的一半：将总数量右移 1 位 等于 (因为子桶永远是 2 的整数次方或者说偶数 所以结尾一定是 0 也就是说右移等于除以 2 )
     *（转换为 Int，因为子桶半数最大仅 13 万左右（numberOfSignificantValueDigits 最大值 5， 2*10^5），远小于 Int.MAX_VALUE）
     */
    val subBucketHalfCount = (subBucketCount shr 1).toInt()

    /**
     * 提取子桶索引的位掩码：用于截断高位防止越界。 而(subBucketCount - 1L) 利用 2^k - 1 产生 k 个连续的 1，再左移 unitMagnitude 位避开低位噪音
     */
    val subBucketMask = (subBucketCount - 1L) shl unitMagnitude

    /**
     * 前导零基准常数：64 位 Long 扣除低位噪声与子桶位后剩余的位数
     */
    val leadingZeroCountBase = Long.SIZE_BITS - unitMagnitude - subBucketCountMagnitude

    /**
     * 大桶总数
     */
    val bucketCount = bucketsNeededToCover(highestTrackableValue)

    /**
     * 物理计数数组的真实长度。
     *
     *  Bucket 0 包含高精度的完整数值区间，需要占用全部子桶空间 (2 * subBucketHalfCount)。
     *  从 Bucket 1 开始，其前半部分数值与前一个 Bucket 的后半部分重合，
     *  按照高精度优先原则，前半部分永远不会有数据写入，因此物理内存中直接剔除前半部分，
     *  后续每个 Bucket 仅需分配后半部分的物理空间 (1 * subBucketHalfCount)。
     *  数组最大元素量约 850 万 (65 * 131072)，绝不会超过 Int.MAX_VALUE (21 亿)，转 Int 绝对安全。
     */
    val countsArrayLength = (bucketCount + 1) * subBucketHalfCount

    /**
     * The highest value that the counts array can physically store.
     *
     * The array is sized in whole buckets, so this is usually **larger** than
     * [highestTrackableValue]. Java / .NET / JS / Python / Rust all record values in
     * `(highestTrackableValue, highestRecordableValue]`; C is the only official port that
     * rejects them. This is the physical upper bound used by `recordValue`, `countAtValue`
     * and `add`.
     *
     * 计数数组物理上能容纳的最高值。
     *
     * 数组按整桶分配，因此该值通常**大于** [highestTrackableValue]。
     * Java / .NET / JS / Python / Rust 都会记录
     * `(highestTrackableValue, highestRecordableValue]` 区间内的值，只有 C 会拒绝。
     * 它是 `recordValue`、`countAtValue` 与 `add` 共用的物理上界。
     */
    val highestRecordableValue: Long = highestEquivalentValue(valueFromIndex(countsArrayLength - 1))

    /**
     * A conservative estimate of this histogram's footprint in bytes.
     *
     * Counts array (`countsArrayLength * 8`) plus a fixed 64-byte object overhead. It does not
     * include JVM object headers, alignment, or the atomic wrapper used by [AtomicHistogram].
     *
     * 直方图占用字节数的保守估计。
     *
     * 等于计数数组（`countsArrayLength * 8`）加固定 64 字节对象开销；不包含 JVM 对象头、
     * 对齐填充，也不单独计算 [AtomicHistogram] 的原子包装
     */
    open val estimatedFootprintInBytes: Long =
        countsArrayLength.toLong() * Long.SIZE_BYTES + 64L

    /* 以下 abstract 是为了算法基类可以计算哈希值和正确的比较 */
    abstract val totalCount: Long
    abstract val maxValue: Long
    abstract val minNonZeroValue: Long
    abstract fun countAtIndex(index: Int): Long

    /**
     * Require [value] to be representable by the counts array.
     *
     * Values up to [highestRecordableValue] are accepted, including the
     * `(highestTrackableValue, highestRecordableValue]` gap that the array physically covers
     * (matching Java / .NET / JS / Python / Rust; C is the only port that rejects it).
     *
     * 要求 [value] 能被计数数组表示。
     *
     * 接受 [highestRecordableValue] 以内的值，包括
     * `(highestTrackableValue, highestRecordableValue]` 这段数组物理覆盖的区间
     * （与 Java / .NET / JS / Python / Rust 一致；只有 C 会拒绝）。
     */
    inline fun requireRecordable(value: Long) {
        require(value >= 0L) { "value must be >= 0, was $value" }
        require(value <= highestRecordableValue) {
            "value $value is outside the recordable range [0, $highestRecordableValue]"
        }
    }

    /**
     * 计算覆盖指定 value 所需的 Bucket（桶）总数。
     * 从 Bucket 0 的上限开始，每次左移 1 位（范围翻倍），直到范围能够完全容纳 value 为止。
     */
    internal fun bucketsNeededToCover(value: Long): Int {
        // Bucket 0 能涵盖的不可追踪临界值上限 (subBucketCount * 2^unitMagnitude)
        var smallestUntrackable = subBucketCount shl unitMagnitude
        var result = 1

        while (smallestUntrackable <= value) {
            result++
            // 避免 smallestUntrackable shl 1 发生 Long 溢出
            if (smallestUntrackable > Long.MAX_VALUE / 2L) break
            smallestUntrackable = smallestUntrackable shl 1
        }

        return result
    }

    /**
     * 计算数值对应的大桶 (Bucket) 索引。
     *
     * 【原理】：数值越大，前导零越少。用“基准值 - 前导零个数”可以直接算出桶的索引。
     * 【无分支优化】：
     *  - 使用 `(value or subBucketMask)` 替代 `if (value < bucket0上限)`。
     *  - 作用是给极小值（甚至 0）设立一个“最低高度基准”，强制填充低位。
     *  - 这样即使是 0，计算出的前导零数量也被固定，精准返回 Bucket 0，
     *    彻底消除了 CPU 分支预测失败的开销。
     */
    inline fun bucketIndex(value: Long): Int {
        // 使用 or 即位运算替代 if 避免分支预测的成本
        return leadingZeroCountBase - (value or subBucketMask).countLeadingZeroBits()
    }

    /**
     * 获取指定数值所在大桶的“刻度间距”（即该区间的步长/分辨率）。
     *
     * 【原理】：
     *  - 第 0 桶的最小步长为 2^unitMagnitude。
     *  - 之后桶的索引每增加 1，步长就翻倍一次（即左移 1 位）。
     *  - 该函数算出的步长（2 的幂次），将直接提供给 lowestEquivalentValue，
     *    用于指导该区间内所有的散列数值该如何向下对齐。
     */
    inline fun sizeOfEquivalentValueRange(value: Long): Long =
        1L shl (unitMagnitude + bucketIndex(value))

    /**
     * 将真实的 value 向下抹零对齐到其所在刻度区间的起始点（最低等价值）。
     *
     * 【位运算】：通过按位与 (and) 和取反 (inv) 一刀切除低位零头。
     * 【举例】：假设当前桶的步长为 8，要把 value = 45 对齐到 40：
     *  步长 8 的二进制：`0000 1000`
     *  减 1 得到 7：`0000 0111`（这就找出了所有的“零头位”）
     *  取反 (.inv)：`1111 1000`（造出了一把高位全留、低位抹杀的修剪刀）
     *  45 (二进制 0010 1101) and 修剪刀：结果直接变成了 40 (0010 1000)。
     */
    inline fun lowestEquivalentValue(value: Long): Long =
        value and (sizeOfEquivalentValueRange(value) - 1L).inv()

    /**
     * 获取指定数值所在大桶的“刻度上限”（即该区间的最大值）。
     *
     *  最低值 + 步长 - 1 便是最高值。
     */
    inline fun highestEquivalentValue(value: Long): Long =
        lowestEquivalentValue(value) + sizeOfEquivalentValueRange(value) - 1L

    /**
     * 获取指定数值所在大桶的“刻度中值”（即该区间的中位数）。
     *
     *  最低值 + (步长 / 2 即 步长右移 1 位) 便是中位数。
     */
    inline fun medianEquivalentValue(value: Long): Long =
        lowestEquivalentValue(value) + (sizeOfEquivalentValueRange(value) ushr 1)

    /**
     * 历遍协调遗漏矫正所产生的补点值
     *
     *  从 `value - expectedIntervalBetweenValueSamples` 开始按间隔递减，直到剩余值不足一个间隔。
     */
    inline fun forEachCorrectedValue(
        value: Long,
        expectedIntervalBetweenValueSamples: Long,
        action: (Long) -> Unit
    ) {
        if (expectedIntervalBetweenValueSamples <= 0L) return
        var missingValue = value - expectedIntervalBetweenValueSamples
        while (missingValue >= expectedIntervalBetweenValueSamples) {
            action(missingValue)
            missingValue -= expectedIntervalBetweenValueSamples
        }
    }

    /**
     * 将物理计数数组下标反解为它代表的数值区间起点
     */
    inline fun valueFromIndex(index: Int): Long {
        // 半桶块编号 = index / subBucketHalfCount。
        // 因为 subBucketHalfCount 是 2 的幂，用 ushr 快速除法。
        // 再减 1，使块 1 对应 Bucket 0，块 2 对应 Bucket 1，块 0 需要后面特殊修正。
        var bucketIndex = (index ushr subBucketHalfCountMagnitude) - 1

        // 块内偏移 = index % subBucketHalfCount。
        // and (subBucketHalfCount - 1) 等价于对 2 的幂取模。
        // 默认加 subBucketHalfCount，指向“后半子桶”。
        var subBucketIndex =
            (index and (subBucketHalfCount - 1)) + subBucketHalfCount

        // 块编号 0 时，bucketIndex 会变成 -1，说明这是 Bucket 0 的前半块。
        // 修正：子桶索引减掉 subBucketHalfCount，回到前半子桶；桶索引修正为 0。
        if (bucketIndex < 0) {
            subBucketIndex -= subBucketHalfCount
            bucketIndex = 0
        }

        // 实际值 = 子桶索引 × 2^(bucketIndex + unitMagnitude)
        // shl 是左移，等价于乘以 2 的幂。
        return subBucketIndex.toLong() shl (bucketIndex + unitMagnitude)
    }

    /**
     * 计算值在计数数组中的索引。
     */
    inline fun countsArrayIndex(value: Long): Int {
        // 确定值在哪个大桶
        val bucketIndex = bucketIndex(value)
        // 计算值在该大桶中的子桶编号
        val subBucketIndex = (value ushr (bucketIndex + unitMagnitude)).toInt()

        // 将 (bucketIndex, subBucketIndex) 二维坐标扁平化为一维数组索引
        // ((bucketIndex + 1) shl subBucketHalfCountMagnitude) 算出了当前大桶的前缀基准索引
        return ((bucketIndex + 1) shl subBucketHalfCountMagnitude) +
                (subBucketIndex - subBucketHalfCount)
    }

    /**
     * 计算所有记录值的均值（加权平均）
     */
    inline fun computeMean(
        totalCount: Long,
        countsLength: Int,
        getCount: (index: Int) -> Long
    ): Double {
        if (totalCount == 0L) return 0.0

        var total = 0.0
        for (i in 0 until countsLength) {
            val count = getCount(i)
            if (count != 0L) {
                // 必须先转 Double： Long * Long 是整数乘法，大数会溢出
                total += medianEquivalentValue(valueFromIndex(i)).toDouble() * count
            }
        }
        return total / totalCount
    }

    /**
     * 计算所有记录值的总体标准差 （除以N）
     */
    inline fun computeStdDeviation(
        totalCount: Long,
        countsLength: Int,
        getCount: (index: Int) -> Long
    ): Double {
        if (totalCount == 0L) return 0.0

        val mean = computeMean(totalCount, countsLength, getCount)

        // 计算平方偏差
        var sum = 0.0
        for (i in 0 until countsLength) {
            val count = getCount(i)
            if (count != 0L) {
                // 当前区间的代表值减去均值，得到偏差 -> 计算偏差 d = m - μ
                val deviation = medianEquivalentValue(valueFromIndex(i)) - mean
                sum += deviation * deviation * count
            }
        }

        return sqrt(sum / totalCount)
    }

    /**
     * 查询满足指定百分位数 [percentile] 的采样测量值。
     *
     * 越界百分位会 clamp 到 `[0, 100]`，与所有官方移植版一致：
     * - `percentile < 0` 返回首个记录桶的 `highestEquivalentValue`；
     * - `percentile == 0.0` 返回首个桶的 `lowestEquivalentValue`；
     * - `percentile > 100` 等价于 `percentile == 100.0`。
     *
     * NaN 会显式拒绝，因为各官方实现对 NaN 的行为不一致。
     */
    inline fun computePercentile(
        percentile: Double,
        totalCount: Long,
        countsLength: Int,
        getCount: (index: Int) -> Long
    ): Long {
        require(!percentile.isNaN()) { "percentile must not be NaN" }

        // 与官方 Java 一致：先向 -inf 走 1 ulp，避免浮点误差让 rank 越到下一个桶再 clamp 到 [0, 100]。
        val requested = minOf(maxOf(percentile.nextDown(), 0.0), 100.0)
        if (totalCount == 0L) return 0L

        // 计算达到该百分位所需的最小累加采样次数 (Rank)
        val rank = ceil(requested * totalCount / 100.0).toLong()
            .coerceAtLeast(1L)

        var seen = 0L
        for (index in 0 until countsLength) {
            seen += getCount(index)
            if (seen >= rank) {
                val value = valueFromIndex(index)
                return if (percentile == 0.0) {
                    lowestEquivalentValue(value)
                } else {
                    highestEquivalentValue(value)
                }
            }
        }
        // 官方在计数状态不一致时返回 0
        return 0L
    }

    /**
     * Copy this histogram into [target], overwriting the target's contents.
     *
     * The target keeps its own layout. If the layouts differ, data is re-recorded by value
     * (the same path as [add]); if the target cannot hold this histogram's max value, an
     * [IllegalArgumentException] is thrown. Copying a histogram into itself is rejected.
     *
     * Timestamps and tags are not copied yet because this histogram does not track them;
     *
     * 将此直方图复制到 [target]，覆盖目标原有内容。
     *
     * 目标保留自己的布局；布局不同时按值重新记录（与 [add] 同一路径）；
     * 若目标无法容纳本直方图的 maxValue，则抛出 [IllegalArgumentException]。
     * 禁止 self-copy——否则会先 reset 再 add 自己，静默清空数据。
     *
     * 直方图目前不跟踪时间戳/tag，因此暂不复制；
     */
    fun copyInto(target: HistogramCoreAlg) {
        require(target !== this) { "cannot copy a histogram into itself" }
        target.reset()
        target.add(this)
    }

    /**
     * Add the contents of [other] into this histogram while correcting the incoming data forcoordinated omission
     *
     * For each recorded (non-zero) bucket in [other], the bucket's upper bound ([HistogramIterationValue.valueIteratedTo])
     * and count are recorded into this histogram. If that value is larger than [expectedIntervalBetweenValueSamples]
     * (and the interval is positive), an additional series of decreasingly smaller values stepping down by
     * [expectedIntervalBetweenValueSamples] (down to one interval) is also recorded with the same count
     *
     * **Mutually exclusive with at-recording correction:** Do not apply this method to data
     * that was already recorded with `recordValueWithExpectedInterval`, as doing so will
     * double-count the synthetic correction samples.
     *
     * [other] must be quiescent for the duration of the call; if its `totalCount` changes
     * during iteration, [IllegalStateException] is thrown.
     *
     * 将 [other] 的内容合并到当前直方图中，同时对传入数据执行协调遗漏事后校正
     *
     * 遍历 [other] 的每个非零桶，以其区间上界（[HistogramIterationValue.valueIteratedTo]）
     * 和该桶计数写入当前直方图；若 [expectedIntervalBetweenValueSamples] > 0 且该值大于间隔，
     * 则以相同计数按间隔递减补记缺失样本（最小补到一个间隔为止）
     *
     * **与录制时校正互斥：** 切勿对已经使用 `recordValueWithExpectedInterval` 录制过的数据
     * 再次调用本方法，否则会导致重复补点
     *
     * 调用期间 [other] 必须处于静止状态；若迭代期间其 `totalCount` 发生变化，将抛出
     * [IllegalStateException]
     *
     * @param other The source histogram to merge and correct. Must not be `this`
     *        要合并并校正的源直方图。不能是当前实例自身
     * @param expectedIntervalBetweenValueSamples The expected interval between samples
     *        Values <= 0 disable backfill correction (only recorded bucket upper bounds are added)
     *        两次采样之间的期望间隔。<= 0 时不补点（仅按各非零桶上界累加原计数）
     * @throws IllegalArgumentException if `other === this`, or if [other] contains values
     *         exceeding this histogram's [highestRecordableValue] (checked before mutating `this`)
     *         若 `other === this`，或 [other] 包含超出本直方图 [highestRecordableValue] 的值则抛出异常
     *         （校验发生在修改当前直方图之前，失败不会破坏现有数据）
     */
    fun addWhileCorrectingForCoordinatedOmission(
        other: HistogramCoreAlg,
        expectedIntervalBetweenValueSamples: Long
    ) {
        require(other !== this) {
            "cannot add a histogram to itself while correcting for coordinated omission"
        }
        require(highestRecordableValue >= other.maxValue) {
            "other histogram includes values that do not fit in this histogram's range"
        }

        if (other.totalCount == 0L) return

        val iterator = RecordedValuesIterator(other)
        while (iterator.hasNext()) {
            val v = iterator.next()
            val value = v.valueIteratedTo
            val count = v.countAtValueIteratedTo

            recordCountUnchecked(value, count)
            forEachCorrectedValue(value, expectedIntervalBetweenValueSamples) { missingValue ->
                recordCountUnchecked(missingValue, count)
            }
        }
    }

    /**
     * Copy this histogram into [target] while correcting for coordinated omission, overwriting
     * [target]'s previous contents
     *
     * The target keeps its own layout. Both `target !== this` and target range capacity are
     * validated before [target] is reset, so a failed call leaves [target] untouched
     *
     * 将当前直方图执行协调遗漏事后校正后复制到 [target]，覆盖 [target] 原有内容
     *
     * [target] 保留自身布局。`target !== this` 以及目标范围容量校验均在 `target.reset()`
     * 之前执行，因此校验失败不会清空 [target] 的原有数据
     *
     * @param target The destination histogram to overwrite. Must not be `this`.
     *        要覆盖写入的目标直方图。不能是当前实例自身
     * @param expectedIntervalBetweenValueSamples The expected interval between samples.
     *        Values <= 0 disable backfill correction.
     *        两次采样之间的期望间隔。<= 0 时不补点
     * @throws IllegalArgumentException if `target === this`, or if this histogram's [maxValue]
     *         exceeds [target]'s [highestRecordableValue].
     *         若 `target === this`，或当前直方图的 [maxValue] 超出 [target] 的
     *         [highestRecordableValue] 则抛出异常
     */
    fun copyIntoCorrectedForCoordinatedOmission(
        target: HistogramCoreAlg,
        expectedIntervalBetweenValueSamples: Long,
    ) {
        require(target !== this) { "cannot copy a histogram into itself" }
        require(target.highestRecordableValue >= maxValue) {
            "source histogram includes values that do not fit in target histogram's range"
        }
        target.reset()
        target.addWhileCorrectingForCoordinatedOmission(this, expectedIntervalBetweenValueSamples)
    }

    /**
     * Check whether two histograms share exactly the same physical layout.
     *
     * Only histograms with the same layout can be merged by summing count slots directly; any
     * other combination must be re-recorded by value.
     *
     * 判断两个直方图的物理布局是否完全一致。
     *
     * 只有布局完全一致时才能按下标直接累加计数；否则必须按值重新记录。
     *
     * @param other The histogram to compare against.
     *              要比较的直方图。
     * @return `true` if every layout-defining field matches.
     *         当所有布局字段均相同时返回 `true`。
     */
    inline fun hasSameLayoutAs(other: HistogramCoreAlg): Boolean {
        return bucketCount == other.bucketCount &&
                subBucketCount == other.subBucketCount &&
                unitMagnitude == other.unitMagnitude &&
                countsArrayLength == other.countsArrayLength
    }

    /**
     * The next value that is not equivalent to [value] within the histogram's resolution.
     * Mirrors the official `nextNonEquivalentValue` (lowest + range).
     *
     * 在直方图分辨率下，第一个与 [value] 不等价的值。与官方 `nextNonEquivalentValue` 一致。
     *
     * inline：这是 B1 迭代器 / `.hgrm` / 自定义分桶会反复调用的小型纯位运算。
     */
    inline fun nextNonEquivalentValue(value: Long): Long {
        return lowestEquivalentValue(value) + sizeOfEquivalentValueRange(value)
    }

    /**
     * Whether two values fall into the same equivalence range.
     * Mirrors the official `valuesAreEquivalent` (lowest-equivalent equality, not xor).
     *
     * 两个值是否落在同一个等价区间。与官方 `valuesAreEquivalent` 一致（比较 lowest equivalent，不是 xor 位技巧）。
     * 值应为非负；负值不在记录域内。
     *
     * inline：小型纯位运算，避免 Native/JS 的调用开销。
     */
    inline fun valuesAreEquivalent(value1: Long, value2: Long): Boolean {
        return lowestEquivalentValue(value1) == lowestEquivalentValue(value2)
    }

    /**
     * Provide an [Iterable] over all recorded (non-zero) value buckets in this histogram
     *
     * Each yielded [HistogramIterationValue] is reused in place across steps; extract fields
     * inside the loop or call [HistogramIterationValue.copy] if you need to retain values
     *
     * 返回遍历本直方图所有非零记录桶的 [Iterable]
     *
     * 每次迭代都会原地复用同一个 [HistogramIterationValue] 实例；请在循环内提取字段，
     * 或调用 [HistogramIterationValue.copy] 保存独立副本
     *
     * @return An [Iterable] backed by [RecordedValuesIterator]
     *         由 [RecordedValuesIterator] 驱动的 [Iterable]
     * @see RecordedValuesIterator
     */
    fun recordedValues(): Iterable<HistogramIterationValue> {
        return Iterable { RecordedValuesIterator(this) }
    }

    /**
     * Provide an [Iterable] over every bucket in the counts array (including zero-count buckets),
     * from index `0` to `countsArrayLength - 1`
     *
     * 返回遍历计数数组全部桶（含零计数桶，从 `0` 到 `countsArrayLength - 1`）的 [Iterable]
     *
     * @return An [Iterable] backed by [AllValuesIterator]
     *         由 [AllValuesIterator] 驱动的 [Iterable]
     * @see AllValuesIterator
     */
    fun allValues(): Iterable<HistogramIterationValue> {
        return Iterable { AllValuesIterator(this) }
    }

    /**
     * Provide an [Iterable] stepping through percentile levels with exponentially increasing
     * resolution toward `100%`.
     *
     * 返回按指数加密百分位刻度（趋近 `100%` 时步长不断减半）遍历的 [Iterable]
     *
     * @param percentileTicksPerHalfDistance Number of equal-sized ticks per remaining half-distance
     *        to `100%`. Must be >= 1. Defaults to 5.
     *        每个剩余半程的等距刻度数，必须 >= 1，默认为 5
     * @return An [Iterable] backed by [PercentileIterator].
     *         由 [PercentileIterator] 驱动的 [Iterable]
     * @throws IllegalArgumentException if [percentileTicksPerHalfDistance] < 1.
     *         如果 [percentileTicksPerHalfDistance] < 1 则抛出异常
     * @see PercentileIterator
     */
    fun percentiles(percentileTicksPerHalfDistance: Int = 5): Iterable<HistogramIterationValue> {
        require(percentileTicksPerHalfDistance >= 1) {
            "percentileTicksPerHalfDistance must be >= 1, was $percentileTicksPerHalfDistance"
        }
        return Iterable { PercentileIterator(this, percentileTicksPerHalfDistance) }
    }

    /**
     * Provide an [Iterable] aggregating histogram counts into fixed-width linear buckets of size
     * [valueUnitsPerBucket].
     *
     * 返回按固定线性步长 [valueUnitsPerBucket] 分箱聚合遍历的 [Iterable]
     *
     * @param valueUnitsPerBucket The fixed width (in value units) of each linear bucket. Must be > 0.
     *        每个线性分箱的固定宽度（数值单位），必须 > 0。
     * @return An [Iterable] backed by [LinearIterator].
     *         由 [LinearIterator] 驱动的 [Iterable]
     * @throws IllegalArgumentException if [valueUnitsPerBucket] <= 0.
     *         如果 [valueUnitsPerBucket] <= 0 则抛出异常
     * @see LinearIterator
     */
    fun linearBucketValues(valueUnitsPerBucket: Long): Iterable<HistogramIterationValue> {
        require(valueUnitsPerBucket > 0L) {
            "valueUnitsPerBucket must be > 0, was $valueUnitsPerBucket"
        }
        return Iterable { LinearIterator(this, valueUnitsPerBucket) }
    }

    /**
     * Provide an [Iterable] aggregating histogram counts into logarithmically growing buckets
     * starting at [valueUnitsInFirstBucket] and multiplying by [logBase] each step
     *
     * 返回从 [valueUnitsInFirstBucket] 起、每步按倍率 [logBase] 指数增长分箱遍历的 [Iterable]
     *
     * @param valueUnitsInFirstBucket The width (in value units) of the first bucket. Must be > 0.
     *        第一个分箱的宽度（数值单位），必须 > 0
     * @param logBase The multiplier applied to the bucket boundary on each step. Must be finite
     *        and > 1.0
     *        每步边界的放大倍率，必须为有限值且 > 1.0
     * @return An [Iterable] backed by [LogarithmicIterator].
     *         由 [LogarithmicIterator] 驱动的 [Iterable]
     * @throws IllegalArgumentException if [valueUnitsInFirstBucket] <= 0 or [logBase] is not finite
     *         and > 1.0
     *         如果 [valueUnitsInFirstBucket] <= 0 或 [logBase] 非有限值或 <= 1.0 则抛出异常
     * @see LogarithmicIterator
     */
    fun logarithmicBucketValues(
        valueUnitsInFirstBucket: Long,
        logBase: Double,
    ): Iterable<HistogramIterationValue> {
        require(valueUnitsInFirstBucket > 0L) {
            "valueUnitsInFirstBucket must be > 0, was $valueUnitsInFirstBucket"
        }
        require(logBase > 1.0 && !logBase.isNaN() && !logBase.isInfinite()) {
            "logBase must be finite and > 1.0, was $logBase"
        }
        return Iterable { LogarithmicIterator(this, valueUnitsInFirstBucket, logBase) }
    }

    /**
     * Output a textual representation of the histogram's percentile distribution to [appendable],
     * matching the official `.hgrm` plain-text or CSV format (compatible with the official
     * HdrHistogram Plotter).
     *
     * Value columns are divided by [outputValueUnitScalingRatio] (for example, pass `1_000_000.0`
     * to print nanosecond samples in milliseconds). Plain-text output includes a 3-line summary
     * footer (`Mean`, `StdDeviation`, `Max`, `Total count`, `Buckets`, `SubBuckets`); CSV output
     * omits the footer and writes `Infinity` in the fourth column of the final `100%` row
     *
     * **Usage example / 使用示例:**
     * ```kotlin
     * val report = histogram.outputPercentileDistribution(
     *     percentileTicksPerHalfDistance = 5,
     *     outputValueUnitScalingRatio = 1_000.0, // e.g. ns -> µs
     * )
     * println(report)
     * ```
     *
     * 将本直方图的百分位分布按官方 `.hgrm` 文本或 CSV 格式输出到 [appendable]
     * （可直接导入官方 HdrHistogram Plotter 绘图）
     *
     * 所有数值列都会除以 [outputValueUnitScalingRatio]（例如样本单位为纳秒时，传入 `1_000_000.0`
     * 即可按毫秒输出）。文本格式包含 3 行统计页脚；CSV 格式不含页脚，并在末行 `100%` 的第 4 列输出 `Infinity`
     *
     * @param appendable Target buffer or stream to append the formatted output to
     *        接收格式化输出的目标缓冲区或输出流（如 `StringBuilder`、`Writer`、`PrintStream`）
     * @param percentileTicksPerHalfDistance Number of reporting ticks per remaining half-distance
     *        to `100%`. Must be >= 1. Defaults to 5
     *        每个剩余半程的汇报刻度数，必须 >= 1，默认为 5
     * @param outputValueUnitScalingRatio Scaling factor by which value columns are divided.
     *        Must be finite and > 0. Defaults to `1.0`
     *        数值缩放除数，必须为有限正数，默认为 `1.0`
     * @param useCsvFormat If `true`, emit CSV format instead of aligned plain text. Defaults to `false`
     *        为 `true` 时输出 CSV 格式，否则输出对齐文本格式，默认为 `false`
     * @throws IllegalArgumentException if [percentileTicksPerHalfDistance] < 1 or
     *         [outputValueUnitScalingRatio] is not finite and > 0
     *         如果参数非法则抛出异常
     */
    fun outputPercentileDistribution(
        appendable: Appendable,
        percentileTicksPerHalfDistance: Int = 5,
        outputValueUnitScalingRatio: Double = 1.0,
        useCsvFormat: Boolean = false,
    ) {
        appendPercentileDistribution(
            histogram = this,
            appendable = appendable,
            percentileTicksPerHalfDistance = percentileTicksPerHalfDistance,
            outputValueUnitScalingRatio = outputValueUnitScalingRatio,
            useCsvFormat = useCsvFormat,
        )
    }

    /**
     * Format this histogram's percentile distribution as a [String] in the official `.hgrm`
     * plain-text or CSV format
     *
     * Convenience overload of [outputPercentileDistribution] that writes into a [StringBuilder]
     * and returns the resulting string
     *
     * 将本直方图的百分位分布格式化为官方 `.hgrm` 文本或 CSV [String] 返回
     *
     * [outputPercentileDistribution] 的便捷重载，内部写入 [StringBuilder] 并返回结果字符串
     *
     * @param percentileTicksPerHalfDistance Number of reporting ticks per remaining half-distance
     *        to `100%`. Must be >= 1. Defaults to 5
     *        每个剩余半程的汇报刻度数，必须 >= 1，默认为 5
     * @param outputValueUnitScalingRatio Scaling factor by which value columns are divided
     *        Must be finite and > 0. Defaults to `1.0`
     *        数值缩放除数，必须为有限正数，默认为 `1.0`
     * @param useCsvFormat If `true`, emit CSV format instead of aligned plain text. Defaults to `false`
     *        为 `true` 时输出 CSV 格式，否则输出对齐文本格式，默认为 `false`
     * @return The formatted `.hgrm` report string
     *         格式化后的 `.hgrm` 报告字符串
     * @throws IllegalArgumentException if [percentileTicksPerHalfDistance] < 1 or
     *         [outputValueUnitScalingRatio] is not finite and > 0
     *         如果参数非法则抛出异常
     */
    fun outputPercentileDistribution(
        percentileTicksPerHalfDistance: Int = 5,
        outputValueUnitScalingRatio: Double = 1.0,
        useCsvFormat: Boolean = false,
    ): String = buildString {
        outputPercentileDistribution(
            appendable = this,
            percentileTicksPerHalfDistance = percentileTicksPerHalfDistance,
            outputValueUnitScalingRatio = outputValueUnitScalingRatio,
            useCsvFormat = useCsvFormat,
        )
    }

    /**
     * The worst-case buffer capacity (in bytes) guaranteed to hold the uncompressed V2 encoding
     * of this histogram (`countsArrayLength * 9 + 40`)
     * Actual encoded output is typically much smaller due to zero-run (TLZE) and ZigZag-LEB128
     * variable-length encoding
     *
     * 保证能够容纳本直方图 V2 无压缩编码结果的最坏缓冲字节数（`countsArrayLength * 9 + 40`）
     * 受零行程（TLZE）与 ZigZag-LEB128 变长编码压缩，实际编码后的字节数通常远小于此上限
     */
    val neededByteArrayCapacity: Int get() = neededV2Capacity(countsArrayLength)

    /**
     * Encode this histogram into [target] starting at [offset] using the official uncompressed
     * HdrHistogram V2 binary format (40-byte big-endian header + TLZE / ZigZag-LEB128-64b9B payload)
     *
     * The histogram must be quiescent for the duration of the call.
     *
     * 使用官方 HdrHistogram V2 无压缩二进制格式（40 字节大端头 + TLZE / ZigZag-LEB128-64b9B 载荷）
     * 将本直方图编码写入 [target] 从 [offset] 开始的位置，返回实际写入的总字节数
     *
     * 调用期间直方图必须处于静止状态
     *
     * @param target Destination byte array to write into.
     *        接收编码数据的目标字节数组
     * @param offset Starting index in [target]. Defaults to `0`
     *        写入 [target] 的起始偏移，默认为 `0`
     * @return The exact number of bytes written (header + payload)
     *         实际写入的总字节数（含 40 字节头与载荷）
     * @throws IllegalArgumentException if [offset] is out of bounds or [target] does not have
     *         enough remaining capacity for the encoded bytes
     *         如果 [offset] 越界，或 [target] 剩余空间不足则抛出异常
     */
    fun encodeIntoByteArray(target: ByteArray, offset: Int = 0): Int =
        encodeV2IntoByteArray(this, target, offset)

    /**
     * Encode this histogram into a newly allocated, exact-sized [ByteArray] using the official
     * uncompressed HdrHistogram V2 binary format
     * The histogram must be quiescent for the duration of the call
     *
     * 使用官方 HdrHistogram V2 无压缩二进制格式将本直方图编码为一个精确大小的新 [ByteArray]
     * 调用期间直方图必须处于静止状态
     *
     * @return The V2 uncompressed binary representation of this histogram
     *         本直方图的 V2 无压缩二进制字节数组
     */
    fun encodeToByteArray(): ByteArray = encodeV2ToByteArray(this)

    /**
     * Encode this histogram into [target] starting at [offset] using the official zlib-compressed
     * HdrHistogram V2 binary format (8-byte big-endian compressed header + RFC 1950 zlib stream)
     *
     * The histogram must be quiescent for the duration of the call
     *
     * 使用官方 zlib 压缩 HdrHistogram V2 二进制格式（8 字节大端头 + RFC 1950 zlib 流）
     * 将本直方图编码写入 [target] 从 [offset] 开始的位置，返回实际写入的总字节数
     *
     * 调用期间直方图必须处于静止状态
     *
     * @param target Destination byte array to write into.
     *        接收压缩编码数据的目标字节数组
     * @param offset Starting index in [target]. Defaults to `0`
     *        写入 [target] 的起始偏移，默认为 `0`
     * @param compressionLevel zlib compression level (`-1` for default, or `0..9`). Defaults to `-1`
     *        zlib 压缩级别（`-1` 为默认，或 `0..9`），默认为 `-1`
     * @return The exact number of bytes written (8-byte header + compressed payload)
     *         实际写入的总字节数（含 8 字节头与压缩载荷）
     * @throws IllegalArgumentException if [offset], [compressionLevel], or remaining [target]
     *         capacity is invalid
     *         如果 [offset]、[compressionLevel] 非法或 [target] 剩余空间不足则抛出异常
     */
    fun encodeIntoCompressedByteArray(
        target: ByteArray,
        offset: Int = 0,
        compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
    ): Int = encodeV2CompressedIntoByteArray(this, target, offset, compressionLevel)

    /**
     * Encode this histogram into a newly allocated [ByteArray] using the official zlib-compressed
     * HdrHistogram V2 binary format
     *
     * The histogram must be quiescent for the duration of the call
     *
     * 使用官方 zlib 压缩 HdrHistogram V2 二进制格式将本直方图编码为一个新的 [ByteArray]
     *
     * 调用期间直方图必须处于静止状态
     *
     * @param compressionLevel zlib compression level (`-1` for default, or `0..9`). Defaults to `-1`
     *        zlib 压缩级别（`-1` 为默认，或 `0..9`），默认为 `-1`
     * @return The V2 compressed binary representation of this histogram
     *         本直方图的 V2 压缩二进制字节数组
     * @throws IllegalArgumentException if [compressionLevel] is not `-1` or in `0..9`
     *         如果 [compressionLevel] 不为 `-1` 且不在 `0..9` 范围内则抛出异常
     */
    fun encodeToCompressedByteArray(compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL): ByteArray =
        encodeV2CompressedToByteArray(this, compressionLevel)

    /**
     * Encode this histogram using the official zlib-compressed HdrHistogram V2 binary format
     * and return it as a Base64-encoded [String] (interoperable with Java `fromString` / `toString` tools)
     *
     * The histogram must be quiescent for the duration of the call
     *
     * 将本直方图编码为官方 zlib 压缩 HdrHistogram V2 格式并转换为标准 Base64 字符串
     *
     * 调用期间直方图必须处于静止状态
     *
     * @param compressionLevel zlib compression level (`-1` for default, or `0..9`). Defaults to `-1`
     *        zlib 压缩级别（`-1` 为默认，或 `0..9`），默认为 `-1`
     * @return Base64 string of the V2 compressed binary histogram
     *         V2 压缩二进制直方图的 Base64 字符串
     * @throws IllegalArgumentException if [compressionLevel] is not `-1` or in `0..9`
     *         如果 [compressionLevel] 不为 `-1` 且不在 `0..9` 范围内则抛出异常
     */
    fun encodeToCompressedBase64(compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL): String =
        encodeV2CompressedToBase64(this, compressionLevel)

    /**
     * A human-readable summary: layout, total count, min/max, mean and p50/p99/p99.9.
     *
     * This is not the official Java `toString()` format. It is intended
     * for logs/debugging only, must not be parsed as a stable format, and scans the counts array
     * (O(countsArrayLength)), so it must not be called on a hot path.
     *
     * 可读摘要：布局、total、min/max、mean 与 p50/p99/p99.9。
     *
     * 这不是官方 Java `toString()` 的逐字节格式；仅用于日志/调试，
     * 不要当作稳定格式解析；会扫描计数数组（O(countsArrayLength)），禁止在热路径调用。
     */
    override fun toString(): String {
        val typeName = this::class.simpleName ?: "Histogram"
        val min = when {
            totalCount == 0L -> 0L
            countAtIndex(0) > 0L -> 0L
            else -> minNonZeroValue
        }
        val meanValue = computeMean(totalCount, countsArrayLength) { countAtIndex(it) }
        val p50 = computePercentile(50.0, totalCount, countsArrayLength) { countAtIndex(it) }
        val p99 = computePercentile(99.0, totalCount, countsArrayLength) { countAtIndex(it) }
        val p999 = computePercentile(99.9, totalCount, countsArrayLength) { countAtIndex(it) }

        return buildString {
            append(typeName)
            append("(lowest=").append(lowestDiscernibleValue)
            append(", highest=").append(highestTrackableValue)
            append(", digits=").append(numberOfSignificantValueDigits)
            append(", buckets=").append(bucketCount)
            append(", subBuckets=").append(subBucketCount)
            append(", counts=").append(countsArrayLength)
            append(", total=").append(totalCount)
            append(", min=").append(min)
            append(", max=").append(maxValue)
            append(", mean=").append(meanValue)
            append(", p50=").append(p50)
            append(", p99=").append(p99)
            append(", p999=").append(p999)
            append(')')
        }
    }

    /**
     * Structural equality, mirroring `AbstractHistogram.equals` in the official Java implementation.
     *
     * Two histograms are equal when their configuration ([lowestDiscernibleValue],
     * [numberOfSignificantValueDigits]) and their recorded data ([totalCount], [maxValue],
     * [minNonZeroValue], and every count slot) all match.
     *
     * 结构相等，对齐官方 Java 实现的 `AbstractHistogram.equals`。
     *
     * 当配置（[lowestDiscernibleValue]、[numberOfSignificantValueDigits]）与数据
     * （[totalCount]、[maxValue]、[minNonZeroValue] 及每个槽的计数）全部一致时相等。
     *
     * @param other The object to compare against.
     *              要比较的对象。
     * @return `true` if [other] is a histogram with identical configuration and data.
     *         当 [other] 是配置与数据均相同的直方图时返回 `true`。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HistogramCoreAlg) return false
        if (lowestDiscernibleValue != other.lowestDiscernibleValue) return false
        if (numberOfSignificantValueDigits != other.numberOfSignificantValueDigits) return false
        if (totalCount != other.totalCount) return false
        if (maxValue != other.maxValue) return false
        if (minNonZeroValue != other.minNonZeroValue) return false
        if (countsArrayLength == other.countsArrayLength) {
            for (i in 0 until countsArrayLength) {
                if (countAtIndex(i) != other.countAtIndex(i)) return false
            }
            return true
        }
        // 数组长度不同（布局不同）：按值比对。totalCount 已相等，单向遍历足够（与官方一致）
        for (i in 0 until countsArrayLength) {
            val count = countAtIndex(i)
            if (count != 0L && other.countAtValueOrZero(valueFromIndex(i)) != count) return false
        }
        return true
    }

    /**
     * Hash code consistent with [equals].
     *
     * The algorithm is copied verbatim from `AbstractHistogram.hashCode` (one-at-a-time hash over
     * `unitMagnitude`, the precision, [totalCount], [maxValue] and [minNonZeroValue]), so the value
     * can be compared directly against the official implementation.
     *
     * 与 [equals] 一致的哈希值。
     *
     * 算法完全照抄官方 `AbstractHistogram.hashCode`（对 `unitMagnitude`、精度、[totalCount]、
     * [maxValue]、[minNonZeroValue] 做 one-at-a-time 哈希），因此可直接与官方实现对比数值。
     */
    override fun hashCode(): Int {
        var hash = 0
        hash = oneAtATimeHashStep(hash, unitMagnitude)
        hash = oneAtATimeHashStep(hash, numberOfSignificantValueDigits)
        hash = oneAtATimeHashStep(hash, totalCount.toInt())
        hash = oneAtATimeHashStep(hash, maxValue.toInt())
        hash = oneAtATimeHashStep(hash, minNonZeroValue.toInt())
        hash += (hash shl 3)
        hash = hash xor (hash shr 11)
        hash += (hash shl 15)
        return hash
    }

    abstract fun add(other: HistogramCoreAlg)
    abstract fun reset()
    abstract fun copy(): HistogramCoreAlg

    /**
     * Create a distinct copy of this histogram, corrected for coordinated omission
     *
     * This is a post-recording correction method, mutually exclusive with at-recording
     * correction (`recordValueWithExpectedInterval`). The original histogram is not modified
     *
     * 创建当前直方图的一份独立副本，并对其执行协调遗漏事后校正。
     *
     * 本方法为事后校正入口，与录制时校正（`recordValueWithExpectedInterval`）互斥；
     * 不会修改原直方图。
     *
     * @param expectedIntervalBetweenValueSamples The expected interval between samples
     *        Values <= 0 disable backfill correction
     *        两次采样之间的期望间隔。<= 0 时不补点
     * @return A newly allocated histogram containing the corrected distribution
     *         包含校正后分布的新直方图副本
     */
    abstract fun copyCorrectedForCoordinatedOmission(
        expectedIntervalBetweenValueSamples: Long,
    ): HistogramCoreAlg

    /**
     * 内部免上界校验批量写入入口：由子类按自身并发模型 非原子 / 原子实现
     * 调用方必须先保证 `0 <= value <= highestRecordableValue` 且 `count > 0`
     */
    internal abstract fun recordCountUnchecked(value: Long, count: Long)

    internal abstract fun setCountAtIndexUnchecked(index: Int, count: Long)

    internal abstract fun finishDecode(totalCount: Long, maxValue: Long, minNonZeroValue: Long)
    private fun oneAtATimeHashStep(hash0: Int, value: Int): Int {
        var h = hash0 + value
        h += (h shl 10)
        h = h xor (h shr 6)
        return h
    }

    private inline fun countAtValueOrZero(value: Long): Long {
        return if (value > highestRecordableValue) 0L else countAtIndex(countsArrayIndex(value))
    }
}