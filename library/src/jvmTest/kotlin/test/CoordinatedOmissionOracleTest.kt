package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import io.github.dsqrwym.hdrhistogram.HistogramSnapshot
import io.github.dsqrwym.hdrhistogram.Recorder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 与官方 Java 实现的协调遗漏补点逐位对拍（容差 0）。
 *
 * 只要补点的终止条件（>= interval 还是 > interval）、递减步长或写入顺序与官方有任何差异，
 * totalCount、min/max、mean、stdDeviation 或某个计数槽就会立刻不相等。
 */
class CoordinatedOmissionOracleTest {

    private val lowest = 1L
    private val highest = 10_000_000L
    private val digits = 3

    @Test
    fun testRandomValuesBackfillIdentically() {
        val kt = Histogram(lowest, highest, digits)
        val official = org.HdrHistogram.Histogram(lowest, highest, digits)
        val random = Random(20261025)

        repeat(200) {
            val value = random.nextLong(1L, highest)
            val interval = random.nextLong(1L, 100_000L)
            kt.recordValueWithExpectedInterval(value, interval)
            official.recordValueWithExpectedInterval(value, interval)
        }

        assertEquals(official.getTotalCount(), kt.totalCount)
        assertEquals(official.getMinValue(), kt.minValue)
        assertEquals(official.getMaxValue(), kt.maxValue)
        assertEquals(official.getMean(), kt.mean)
        assertEquals(official.getStdDeviation(), kt.stdDeviation)
    }

    /**
     * 逐槽对拍。
     *
     * 官方的 getCountAtIndex 是包私有，只能用公开的 getCountAtValue(value)；
     * 这里借本库的 valueFromIndex 解出每个槽的区间下界（两边布局已由标准差对拍验证一致）。
     */
    @Test
    fun testCountsMatchOfficialSlotBySlot() {
        val kt = Histogram(lowest, highest, digits)
        val official = org.HdrHistogram.Histogram(lowest, highest, digits)

        val samples = longArrayOf(100L, 999_999L, 1_000_000L)
        val intervals = longArrayOf(30L, 1L, 7L)

        for (i in samples.indices) {
            kt.recordValueWithExpectedInterval(samples[i], intervals[i])
            official.recordValueWithExpectedInterval(samples[i], intervals[i])
        }

        for (index in 0 until kt.countsArrayLength) {
            val value = kt.valueFromIndex(index)
            assertEquals(
                official.getCountAtValue(value),
                kt.countAtIndex(index),
                "counts[$index] (value=$value)"
            )
        }
    }

    /**
     * 官方 HistogramDataAccessTest.testGetStdDeviation 的第二个数据集，精确对拍
     */
    @Test
    fun testOfficialCorrectedDataset() {
        val kt = Histogram(1L, 3_600_000_000L, digits)
        val official = org.HdrHistogram.Histogram(1L, 3_600_000_000L, digits)

        repeat(10_000) {
            kt.recordValueWithExpectedInterval(1_000L, 10_000L)
            official.recordValueWithExpectedInterval(1_000L, 10_000L)
        }
        kt.recordValueWithExpectedInterval(100_000_000L, 10_000L)
        official.recordValueWithExpectedInterval(100_000_000L, 10_000L)

        assertEquals(20_000L, kt.totalCount)
        assertEquals(official.getTotalCount(), kt.totalCount)
        assertEquals(official.getMinValue(), kt.minValue)
        assertEquals(official.getMaxValue(), kt.maxValue)
        assertEquals(official.getMean(), kt.mean)
        assertEquals(official.getStdDeviation(), kt.stdDeviation)
    }

    @Test
    fun testAtomicHistogramMatchesOfficial() {
        val kt = AtomicHistogram(lowest, highest, digits)
        val official = org.HdrHistogram.AtomicHistogram(lowest, highest, digits)

        repeat(100) {
            kt.recordValueWithExpectedInterval(1_000_000L, 1_000L)
            official.recordValueWithExpectedInterval(1_000_000L, 1_000L)
        }

        assertEquals(official.getTotalCount(), kt.totalCount)
        assertEquals(official.getMinValue(), kt.minValue)
        assertEquals(official.getMaxValue(), kt.maxValue)
        assertEquals(official.getMean(), kt.mean)
        assertEquals(official.getStdDeviation(), kt.stdDeviation)
    }

    @Test
    fun testRecorderMatchesOfficial() {
        val kt = Recorder(lowest, highest, digits)
        val official = org.HdrHistogram.Recorder(lowest, highest, digits)

        repeat(100) {
            kt.recordValueWithExpectedInterval(1_000_000L, 1_000L)
            official.recordValueWithExpectedInterval(1_000_000L, 1_000L)
        }

        val ktInterval = kt.getIntervalHistogram()
        val officialInterval = official.getIntervalHistogram()

        assertEquals(officialInterval.getTotalCount(), ktInterval.totalCount)
        assertEquals(officialInterval.getMinValue(), ktInterval.minValue)
        assertEquals(officialInterval.getMaxValue(), ktInterval.maxValue)
        assertEquals(officialInterval.getMean(), ktInterval.mean)
        assertEquals(officialInterval.getStdDeviation(), ktInterval.stdDeviation)
    }

    private val threadMXBean = java.lang.management.ManagementFactory.getThreadMXBean()
            as com.sun.management.ThreadMXBean

    private inline fun measureAllocatedBytes(block: () -> Unit): Long {
        val threadId = Thread.currentThread().id
        val before = threadMXBean.getThreadAllocatedBytes(threadId)
        block()
        return threadMXBean.getThreadAllocatedBytes(threadId) - before
    }

    /**
     * 补点循环必须零分配：inline 回调不能退化成 Function 对象。
     * 每次调用写 10 个值（value / interval = 10），两个测量窗口只断言第二个。
     */
    @Test
    fun testZeroAllocation() {
        val histogram = Histogram(lowest, highest, digits)
        repeat(20_000) { histogram.recordValueWithExpectedInterval(10_000L, 1_000L) }

        val iterations = 10_000
        val firstWindow = measureAllocatedBytes {
            repeat(iterations) { histogram.recordValueWithExpectedInterval(10_000L, 1_000L) }
        }
        val secondWindow = measureAllocatedBytes {
            repeat(iterations) { histogram.recordValueWithExpectedInterval(10_000L, 1_000L) }
        }

        println("recordValueWithExpectedInterval allocation -- window 1: $firstWindow B, window 2: $secondWindow B")
        assertEquals(0L, secondWindow, "correction path must be allocation free (window 2: $secondWindow B)")
    }

    private fun <T> assertMatchesOfficial(
        official: org.HdrHistogram.AbstractHistogram,
        kt: T,
        label: String,
    ) where T : HistogramCoreAlg, T : HistogramSnapshot {
        assertEquals(official.getTotalCount(), kt.totalCount, "$label: totalCount")
        assertEquals(official.getMinValue(), kt.minValue, "$label: minValue")
        assertEquals(official.getMinNonZeroValue(), kt.minNonZeroValue, "$label: minNonZeroValue")
        assertEquals(official.getMaxValue(), kt.maxValue, "$label: maxValue")
        assertEquals(official.getMean(), kt.mean, "$label: mean")
        assertEquals(official.getStdDeviation(), kt.stdDeviation, "$label: stdDeviation")

        for (index in 0 until kt.countsArrayLength) {
            val value = kt.valueFromIndex(index)
            assertEquals(
                official.getCountAtValue(value),
                kt.countAtIndex(index),
                "$label: counts[$index] (value=$value)",
            )
        }
    }

    @Test
    fun testCopyCorrectedMatchesOfficialSlotBySlot() {
        val kt = Histogram(lowest, highest, digits)
        val official = org.HdrHistogram.Histogram(lowest, highest, digits)
        val random = Random(20261201)

        repeat(500) {
            val value = random.nextLong(1L, highest)
            val count = random.nextLong(1L, 21L)
            kt.recordValue(value, count)
            official.recordValueWithCount(value, count)
        }

        for (interval in listOf(10_000L, 50_000L, 1_000_000L, 0L, -100L)) {
            val ktCopy = kt.copyCorrectedForCoordinatedOmission(interval)
            val officialCopy = official.copyCorrectedForCoordinatedOmission(interval)
            assertMatchesOfficial(officialCopy, ktCopy, "copyCorrected interval=$interval")
        }
    }

    @Test
    fun testCopyCorrectedOfficialDatasetMatchesOfficial() {
        val kt = Histogram(1L, 3_600_000_000L, digits)
        val official = org.HdrHistogram.Histogram(1L, 3_600_000_000L, digits)

        kt.recordValue(1_000L, 10_000L)
        kt.recordValue(100_000_000L, 1L)
        official.recordValueWithCount(1_000L, 10_000L)
        official.recordValueWithCount(100_000_000L, 1L)

        val ktCorrected = kt.copyCorrectedForCoordinatedOmission(10_000L)
        val officialCorrected = official.copyCorrectedForCoordinatedOmission(10_000L)
        assertMatchesOfficial(officialCorrected, ktCorrected, "official dataset copyCorrected")
    }

    @Test
    fun testCopyIntoAndAddWhileCorrectingSameAndCrossLayoutMatchOfficial() {
        val layouts = listOf(3 to 3, 1 to 3, 3 to 2)
        val bound = 1_000_000L

        for ((srcDigits, dstDigits) in layouts) {
            val srcKt = Histogram(1L, bound, srcDigits)
            val srcOfficial = org.HdrHistogram.Histogram(1L, bound, srcDigits)
            val rng = Random(srcDigits * 31 + dstDigits)

            repeat(200) {
                val value = rng.nextLong(1L, 500_000L)
                val count = rng.nextLong(1L, 10L)
                srcKt.recordValue(value, count)
                srcOfficial.recordValueWithCount(value, count)
            }

            for (interval in listOf(5_000L, 0L)) {
                val intoKt = Histogram(1L, bound, dstDigits).apply { recordValue(12_345L, 4L) }
                val intoOfficial = org.HdrHistogram.Histogram(1L, bound, dstDigits).apply {
                    recordValueWithCount(12_345L, 4L)
                }
                srcKt.copyIntoCorrectedForCoordinatedOmission(intoKt, interval)
                srcOfficial.copyIntoCorrectedForCoordinatedOmission(intoOfficial, interval)
                assertMatchesOfficial(
                    intoOfficial,
                    intoKt,
                    "copyInto src=$srcDigits dst=$dstDigits interval=$interval",
                )

                val addKt = Histogram(1L, bound, dstDigits).apply { recordValue(12_345L, 4L) }
                val addOfficial = org.HdrHistogram.Histogram(1L, bound, dstDigits).apply {
                    recordValueWithCount(12_345L, 4L)
                }
                addKt.addWhileCorrectingForCoordinatedOmission(srcKt, interval)
                addOfficial.addWhileCorrectingForCoordinatedOmission(srcOfficial, interval)
                assertMatchesOfficial(
                    addOfficial,
                    addKt,
                    "addWhileCorrecting src=$srcDigits dst=$dstDigits interval=$interval",
                )
            }
        }
    }

    @Test
    fun testAtomicHistogramPostHocMatchesOfficial() {
        val kt = AtomicHistogram(lowest, highest, digits)
        val official = org.HdrHistogram.AtomicHistogram(lowest, highest, digits)
        val rng = Random(777)

        repeat(200) {
            val value = rng.nextLong(1L, highest)
            val count = rng.nextLong(1L, 8L)
            kt.recordValue(value, count)
            official.recordValueWithCount(value, count)
        }

        val interval = 50_000L
        assertMatchesOfficial(
            official.copyCorrectedForCoordinatedOmission(interval),
            kt.copyCorrectedForCoordinatedOmission(interval),
            "atomic copyCorrected",
        )

        val intoKt = AtomicHistogram(lowest, highest, digits)
        val intoOfficial = org.HdrHistogram.AtomicHistogram(lowest, highest, digits)
        kt.copyIntoCorrectedForCoordinatedOmission(intoKt, interval)
        official.copyIntoCorrectedForCoordinatedOmission(intoOfficial, interval)
        assertMatchesOfficial(intoOfficial, intoKt, "atomic copyIntoCorrected")

        val addKt = AtomicHistogram(lowest, highest, digits).apply { recordValue(1_234L, 3L) }
        val addOfficial = org.HdrHistogram.AtomicHistogram(lowest, highest, digits).apply {
            recordValueWithCount(1_234L, 3L)
        }
        addKt.addWhileCorrectingForCoordinatedOmission(kt, interval)
        addOfficial.addWhileCorrectingForCoordinatedOmission(official, interval)
        assertMatchesOfficial(addOfficial, addKt, "atomic addWhileCorrecting")
    }

    @Test
    fun testCoarseLowestDiscernibleValuePostHocMatchesOfficialCounts() {
        val coarseLowest = 1_000L
        val kt = Histogram(coarseLowest, highest, digits)
        val official = org.HdrHistogram.Histogram(coarseLowest, highest, digits)
        val rng = Random(888)

        repeat(300) {
            val value = rng.nextLong(coarseLowest, highest)
            val count = rng.nextLong(1L, 5L)
            kt.recordValue(value, count)
            official.recordValueWithCount(value, count)
        }

        val ktCorrected = kt.copyCorrectedForCoordinatedOmission(50_000L)
        val officialCorrected = official.copyCorrectedForCoordinatedOmission(50_000L)
        assertMatchesOfficial(officialCorrected, ktCorrected, "coarse lowest postHoc")
    }
}
