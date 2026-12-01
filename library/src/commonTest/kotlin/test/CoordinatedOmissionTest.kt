package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame

/**
 * 协调遗漏校正的语义测试（跨平台，JVM / JS / WasmJS 全跑）。
 *
 * 期望值全部由官方 Java 实现的行为推导：
 *   missingValue = value - interval
 *   while (missingValue >= interval) { record(missingValue); missingValue -= interval }
 */
class CoordinatedOmissionTest {

    private fun newHistogram() = Histogram(1L, 100_000_000L, 3)

    /**
     * value = 100, interval = 30 → 记录 100、70、40，不含 10
     */
    @Test
    fun testBackfillsDownToOneInterval() {
        val histogram = newHistogram()
        histogram.recordValueWithExpectedInterval(100L, 30L)

        assertEquals(3L, histogram.totalCount)
        assertEquals(1L, histogram.countAtValue(100L))
        assertEquals(1L, histogram.countAtValue(70L))
        assertEquals(1L, histogram.countAtValue(40L))
        assertEquals(0L, histogram.countAtValue(10L))
        assertEquals(0L, histogram.countAtValue(0L))
    }

    /**
     * 补点会参与 min/max 统计：最大值仍是原值，最小值落到最低的那个补点
     */
    @Test
    fun testBackfilledValuesAffectMinAndMax() {
        val histogram = newHistogram()
        histogram.recordValueWithExpectedInterval(100L, 30L)

        assertEquals(100L, histogram.maxValue)
        assertEquals(40L, histogram.minValue)
    }

    /**
     * 整除的情况：value = 100, interval = 25 → 100、75、50、25，共 4 条
     */
    @Test
    fun testExactMultipleOfInterval() {
        val histogram = newHistogram()
        histogram.recordValueWithExpectedInterval(100L, 25L)

        assertEquals(4L, histogram.totalCount)
        assertEquals(1L, histogram.countAtValue(25L))
        assertEquals(0L, histogram.countAtValue(0L))
        assertEquals(25L, histogram.minValue)
    }

    /**
     * 总记录数 = floor(value / interval)，但 value 小于一个间隔时仍会记录它自己
     */
    @Test
    fun testTotalCountIsValueDividedByInterval() {
        for (value in longArrayOf(100L, 101L, 999L, 1_000L)) {
            for (interval in longArrayOf(3L, 7L, 100L, 250L)) {
                val histogram = newHistogram()
                histogram.recordValueWithExpectedInterval(value, interval)
                assertEquals(
                    maxOf(1L, value / interval),
                    histogram.totalCount,
                    "value=$value interval=$interval"
                )
            }
        }
    }

    /**
     * 值不大于间隔时只记录它自己
     */
    @Test
    fun testValueNotLargerThanIntervalRecordsOnlyOnce() {
        val histogram = newHistogram()
        histogram.recordValueWithExpectedInterval(1_000L, 10_000L)

        assertEquals(1L, histogram.totalCount)
        assertEquals(1L, histogram.countAtValue(1_000L))
    }

    /**
     * 间隔非正数时完全关闭校正，只记录原值
     */
    @Test
    fun testNonPositiveIntervalDisablesCorrection() {
        val zero = newHistogram()
        zero.recordValueWithExpectedInterval(100L, 0L)
        assertEquals(1L, zero.totalCount)

        val negative = newHistogram()
        negative.recordValueWithExpectedInterval(100L, -5L)
        assertEquals(1L, negative.totalCount)
    }

    /**
     * 多次调用累加，同一个补点值会被累加到同一个槽
     */
    @Test
    fun testAccumulatesAcrossCalls() {
        val histogram = newHistogram()
        histogram.recordValueWithExpectedInterval(100L, 30L)
        histogram.recordValueWithExpectedInterval(100L, 30L)

        assertEquals(6L, histogram.totalCount)
        assertEquals(2L, histogram.countAtValue(40L))
    }

    /**
     * 补点后百分位应被拉低：单条 1000 时 p50 是 1000，
     * 校正后补出 990..10，p50 落到中段的 500。
     */
    @Test
    fun testPercentilesReflectBackfilledValues() {
        val histogram = Histogram(1L, 1_000_000L, 3)
        histogram.recordValueWithExpectedInterval(1_000L, 10L)

        assertEquals(100L, histogram.totalCount)
        assertEquals(1_000L, histogram.maxValue)
        assertEquals(10L, histogram.minValue)
        assertEquals(500L, histogram.valueAtPercentile(50.0))
    }

    /**
     * 官方 HistogramDataAccessTest.testGetStdDeviation 的第二个数据集：
     * 10000 个 1000（不足一个间隔，各 1 条）+ 1 个 1e8（补 9999 条），共 20000 条。
     * 官方用 0.1% 的相对容差。
     */
    @Test
    fun testOfficialCorrectedDatasetStatistics() {
        val histogram = Histogram(1L, 3_600_000_000L, 3)
        repeat(10_000) { histogram.recordValueWithExpectedInterval(1_000L, 10_000L) }
        histogram.recordValueWithExpectedInterval(100_000_000L, 10_000L)

        assertEquals(20_000L, histogram.totalCount)

        val expectedMean = (1_000.0 + 50_000_000.0) / 2
        var squareDeviationSum = 10_000 * (1_000.0 - expectedMean) * (1_000.0 - expectedMean)
        var value = 10_000L
        while (value <= 100_000_000L) {
            squareDeviationSum += (value - expectedMean) * (value - expectedMean)
            value += 10_000L
        }
        val expectedStdDev = sqrt(squareDeviationSum / 20_000)

        assertEquals(expectedMean, histogram.mean, expectedMean * 0.001)
        assertEquals(expectedStdDev, histogram.stdDeviation, expectedStdDev * 0.001)
    }

    @Test
    fun testCopyCorrectedBasicAndOriginalUntouched() {
        val original = newHistogram()
        original.recordValue(10L, 3L)
        original.recordValue(100L, 2L)

        val corrected = original.copyCorrectedForCoordinatedOmission(30L)

        assertNotSame(original, corrected)
        assertEquals(5L, original.totalCount)
        assertEquals(0L, original.countAtValue(70L))
        assertEquals(0L, original.countAtValue(40L))

        assertEquals(9L, corrected.totalCount)
        assertEquals(2L, corrected.countAtValue(100L))
        assertEquals(2L, corrected.countAtValue(70L))
        assertEquals(2L, corrected.countAtValue(40L))
        assertEquals(3L, corrected.countAtValue(10L))
    }

    @Test
    fun testPostHocUsesBucketUpperBoundValueIteratedTo() {
        val histogram = Histogram(1L, 10_000L, 2)
        histogram.recordValue(1_024L)
        assertEquals(1_031L, histogram.highestEquivalentValue(1_024L))

        val corrected = histogram.copyCorrectedForCoordinatedOmission(515L)

        assertEquals(2L, corrected.totalCount)
        assertEquals(1L, corrected.countAtValue(1_031L))
        assertEquals(1L, corrected.countAtValue(516L))
    }

    @Test
    fun testPostHocNonPositiveIntervalDisablesBackfill() {
        val source = newHistogram()
        source.recordValue(100L, 2L)

        assertEquals(2L, source.copyCorrectedForCoordinatedOmission(0L).totalCount)
        assertEquals(2L, source.copyCorrectedForCoordinatedOmission(-10L).totalCount)

        val coarse = Histogram(1L, 10_000L, 1)
        coarse.recordValue(1_024L)
        val upperBound = coarse.highestEquivalentValue(1_024L)
        val lowerBound = coarse.lowestEquivalentValue(1_024L)
        check(upperBound > lowerBound)

        val fine = Histogram(1L, 10_000L, 3)
        fine.addWhileCorrectingForCoordinatedOmission(coarse, 0L)

        assertEquals(1L, fine.totalCount)
        assertEquals(1L, fine.countAtValue(upperBound))
        assertEquals(0L, fine.countAtValue(lowerBound))
    }

    @Test
    fun testCopyIntoCorrectedOverwritesTargetAndWorksAcrossLayouts() {
        val target = Histogram(1L, 100_000_000L, 3)
        target.recordValue(50_000L, 4L)

        val source = Histogram(1L, 100_000L, 2)
        source.recordValue(100L, 2L)

        source.copyIntoCorrectedForCoordinatedOmission(target, 30L)

        assertEquals(6L, target.totalCount)
        assertEquals(0L, target.countAtValue(50_000L))
        assertEquals(2L, target.countAtValue(100L))
        assertEquals(2L, target.countAtValue(70L))
        assertEquals(2L, target.countAtValue(40L))
    }

    @Test
    fun testAddWhileCorrectingAccumulatesIntoExistingTarget() {
        val target = newHistogram()
        target.recordValue(10L, 5L)

        val other = newHistogram()
        other.recordValue(100L, 2L)

        target.addWhileCorrectingForCoordinatedOmission(other, 30L)

        assertEquals(11L, target.totalCount)
        assertEquals(5L, target.countAtValue(10L))
        assertEquals(2L, target.countAtValue(100L))
        assertEquals(2L, target.countAtValue(70L))
        assertEquals(2L, target.countAtValue(40L))
    }

    @Test
    fun testEmptySourceCorrectionProducesEmptyCopyOrUnchangedTarget() {
        val emptySource = Histogram(1L, 1_000_000L, 3)

        val copy = emptySource.copyCorrectedForCoordinatedOmission(30L)
        assertEquals(0L, copy.totalCount)
        assertEquals(0L, copy.maxValue)

        val smallTarget = Histogram(1L, 1_000L, 3)
        smallTarget.recordValue(42L, 3L)

        smallTarget.addWhileCorrectingForCoordinatedOmission(emptySource, 30L)
        assertEquals(3L, smallTarget.totalCount)
        assertEquals(3L, smallTarget.countAtValue(42L))

        emptySource.copyIntoCorrectedForCoordinatedOmission(smallTarget, 30L)
        assertEquals(0L, smallTarget.totalCount)
        assertEquals(0L, smallTarget.countAtValue(42L))
    }

    @Test
    fun testSelfAddAndSelfCopyAreRejectedWithoutMutating() {
        val histogram = newHistogram()
        histogram.recordValue(100L, 2L)

        assertFailsWith<IllegalArgumentException> {
            histogram.addWhileCorrectingForCoordinatedOmission(histogram, 30L)
        }
        assertFailsWith<IllegalArgumentException> {
            histogram.copyIntoCorrectedForCoordinatedOmission(histogram, 30L)
        }

        assertEquals(2L, histogram.totalCount)
        assertEquals(2L, histogram.countAtValue(100L))
    }

    @Test
    fun testOutOfRangeRejectedWithStrongExceptionSafety() {
        val source = Histogram(1L, 1_000_000L, 3)
        source.recordValue(100L, 1L)
        source.recordValue(500_000L, 1L)

        val smallTarget = Histogram(1L, 1_000L, 3)
        smallTarget.recordValue(42L, 7L)

        assertFailsWith<IllegalArgumentException> {
            smallTarget.addWhileCorrectingForCoordinatedOmission(source, 30L)
        }
        assertEquals(7L, smallTarget.totalCount)
        assertEquals(7L, smallTarget.countAtValue(42L))
        assertEquals(42L, smallTarget.maxValue)

        assertFailsWith<IllegalArgumentException> {
            source.copyIntoCorrectedForCoordinatedOmission(smallTarget, 30L)
        }
        assertEquals(7L, smallTarget.totalCount)
        assertEquals(7L, smallTarget.countAtValue(42L))
        assertEquals(42L, smallTarget.maxValue)
    }

    @Test
    fun testAtomicHistogramPostHocMatchesHistogram() {
        val single = Histogram(1L, 100_000L, 3)
        val atomic = AtomicHistogram(1L, 100_000L, 3)
        single.recordValue(10L, 3L)
        single.recordValue(1_000L, 2L)
        atomic.recordValue(10L, 3L)
        atomic.recordValue(1_000L, 2L)

        val singleCopy = single.copyCorrectedForCoordinatedOmission(250L)
        val atomicCopy: AtomicHistogram = atomic.copyCorrectedForCoordinatedOmission(250L)
        assertNotSame(atomic, atomicCopy)
        assertEquals<HistogramCoreAlg>(singleCopy, atomicCopy)

        val intoSingle = Histogram(1L, 100_000L, 3)
        val intoAtomic = AtomicHistogram(1L, 100_000L, 3)
        atomic.copyIntoCorrectedForCoordinatedOmission(intoSingle, 250L)
        single.copyIntoCorrectedForCoordinatedOmission(intoAtomic, 250L)
        assertEquals(singleCopy, intoSingle)
        assertEquals<HistogramCoreAlg>(singleCopy, intoAtomic)

        val accumSingle = Histogram(1L, 100_000L, 3)
        val accumAtomic = AtomicHistogram(1L, 100_000L, 3)
        accumSingle.addWhileCorrectingForCoordinatedOmission(atomic, 250L)
        accumAtomic.addWhileCorrectingForCoordinatedOmission(single, 250L)
        assertEquals(singleCopy, accumSingle)
        assertEquals<HistogramCoreAlg>(singleCopy, accumAtomic)
    }

    @Test
    fun testSubUnitZeroBucketDoesNotPolluteMinNonZeroOnPostHocCorrection() {
        val histogram = Histogram(1_000L, 1_000_000L, 3)
        assertEquals(511L, histogram.unitMagnitudeMask)
        histogram.recordValue(0L)

        val corrected = histogram.copyCorrectedForCoordinatedOmission(100L)

        assertEquals(5L, corrected.totalCount)
        assertEquals(0L, corrected.minValue)
        assertEquals(Long.MAX_VALUE, corrected.minNonZeroValue)
        assertEquals(511L, corrected.maxValue)
    }
}
