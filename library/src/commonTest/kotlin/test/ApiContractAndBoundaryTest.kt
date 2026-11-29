package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramSnapshot
import io.github.dsqrwym.hdrhistogram.Recorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ApiContractAndBoundaryTest {

    @Test
    fun unitEquivalentZeroValuesDoNotPolluteMinNonZeroValue() {
        // lowest = 1000 -> unitMagnitude = 9 -> unitMagnitudeMask = 511
        val histogram = Histogram(1_000L, 1_000_000L, 3)
        assertEquals(511L, histogram.unitMagnitudeMask)

        // 500 和 511 都落入 counts[0]，与 0 等价，不得更新 minNonZeroValue
        histogram.recordValue(500L)
        histogram.recordValue(511L)
        assertEquals(0L, histogram.minValue)
        assertEquals(Long.MAX_VALUE, histogram.minNonZeroValue)

        // 2000 才是第一个非零桶的值（向下对齐到 1536）
        histogram.recordValue(2_000L)
        assertEquals(0L, histogram.minValue)
        assertEquals(1_536L, histogram.minNonZeroValue)

        // 512 刚好越过 unitMagnitudeMask（进入 counts[1]），应更新 minNonZeroValue 为 512
        histogram.recordValue(512L)
        assertEquals(512L, histogram.minNonZeroValue)
    }

    @Test
    fun atomicHistogramIgnoresUnitEquivalentZeroValuesForMinNonZero() {
        val atomic = AtomicHistogram(1_000L, 1_000_000L, 3)

        atomic.recordValue(500L)
        atomic.recordValue(511L)
        assertEquals(0L, atomic.minValue)
        assertEquals(Long.MAX_VALUE, atomic.minNonZeroValue)

        atomic.recordValue(2_000L)
        assertEquals(1_536L, atomic.minNonZeroValue)

        atomic.recordValue(512L)
        assertEquals(512L, atomic.minNonZeroValue)
    }

    @Test
    fun unitEquivalentZeroSamplesProduceEqualHistogramsAndHashCodes() {
        val withZero = Histogram(1_000L, 1_000_000L, 3).apply {
            recordValue(0L)
            recordValue(2_000L)
        }
        val withSubUnit = Histogram(1_000L, 1_000_000L, 3).apply {
            recordValue(500L)
            recordValue(2_000L)
        }

        assertEquals(withZero.minNonZeroValue, withSubUnit.minNonZeroValue)
        assertEquals(withZero, withSubUnit)
        assertEquals(withZero.hashCode(), withSubUnit.hashCode())
    }

    @Test
    fun crossLayoutAddIgnoresSubUnitValuesForMinNonZero() {
        val fineSource = Histogram(1L, 1_000_000L, 3).apply {
            recordValue(500L)
            recordValue(2_000L)
        }

        val coarseHistogram = Histogram(1_000L, 1_000_000L, 3)
        coarseHistogram.add(fineSource)
        assertEquals(0L, coarseHistogram.minValue)
        assertEquals(1_536L, coarseHistogram.minNonZeroValue)

        val coarseAtomic = AtomicHistogram(1_000L, 1_000_000L, 3)
        coarseAtomic.add(fineSource)
        assertEquals(0L, coarseAtomic.minValue)
        assertEquals(1_536L, coarseAtomic.minNonZeroValue)
    }

    @Test
    fun snapshotInterfaceExposesCountAtValue() {
        val plain = Histogram(1L, 1_000L, 3).apply {
            recordValue(42L, 3L)
            recordValue(highestRecordableValue)
        }
        val atomic = AtomicHistogram(1L, 1_000L, 3).apply {
            recordValue(42L, 3L)
            recordValue(highestRecordableValue)
        }

        val snapshots: List<HistogramSnapshot> = listOf(plain, atomic)
        for (snapshot in snapshots) {
            assertEquals(3L, snapshot.countAtValue(42L))
            assertEquals(1L, snapshot.countAtValue(2_047L))
            assertEquals(0L, snapshot.countAtValue(2_048L))
            assertFailsWith<IllegalArgumentException> { snapshot.countAtValue(-1L) }
        }
    }

    @Test
    fun recorderExposesConfigurationAcrossAllTargets() {
        val recorder = Recorder(
            lowestDiscernibleValue = 100L,
            highestTrackableValue = 50_000L,
            numberOfSignificantValueDigits = 2
        )

        assertEquals(100L, recorder.lowestDiscernibleValue)
        assertEquals(50_000L, recorder.highestTrackableValue)
        assertEquals(2, recorder.numberOfSignificantValueDigits)
    }

    @Test
    fun recorderRejectsMismatchedRecycleHistogramWithoutLosingData() {
        val recorder = Recorder(1_000L, 100_000L, 3)
        recorder.recordValue(50_000L)

        // 三种不匹配：lowest 不同、highest 不同、digits 不同
        val mismatchedLowest = Histogram(512L, 100_000L, 3).apply { recordValue(10_000L) }
        val mismatchedHighest = Histogram(1_000L, 10_000L, 3).apply { recordValue(5_000L) }
        val mismatchedDigits = Histogram(1_000L, 100_000L, 2).apply { recordValue(10_000L) }

        assertFailsWith<IllegalArgumentException> { recorder.getIntervalHistogram(mismatchedLowest) }
        assertFailsWith<IllegalArgumentException> { recorder.getIntervalHistogram(mismatchedHighest) }
        assertFailsWith<IllegalArgumentException> { recorder.getIntervalHistogram(mismatchedDigits) }

        // 强异常安全：被拒的 recycle 容器未被清空
        assertEquals(1L, mismatchedLowest.totalCount)
        assertEquals(1L, mismatchedHighest.totalCount)
        assertEquals(1L, mismatchedDigits.totalCount)

        // 强异常安全：Recorder 活跃区间未被翻转、未丢失，后续正常获取可完整取回
        val validRecycle = Histogram(1_000L, 100_000L, 3)
        val interval = recorder.getIntervalHistogram(validRecycle)
        assertSame(validRecycle, interval)
        assertEquals(1L, interval.totalCount)
        assertEquals(1L, interval.countAtValue(50_000L))

        // 下一个区间必须已正确清零，无脏数据残留
        val nextInterval = recorder.getIntervalHistogram(validRecycle)
        assertEquals(0L, nextInterval.totalCount)
    }
}
