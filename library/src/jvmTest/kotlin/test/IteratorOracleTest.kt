package test

import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.iterators.HistogramIterationValue
import io.github.dsqrwym.hdrhistogram.iterators.PercentileIterator
import io.github.dsqrwym.hdrhistogram.iterators.RecordedValuesIterator
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IteratorOracleTest {

    private fun nextValue(seed: Long): Long =
        (seed * 6364136223846793005L + 1442695040888963407L) ushr 33

    private fun buildPair(
        lowest: Long = 1L,
        highest: Long = 1_000_000L,
        digits: Int = 3,
        sampleCount: Int = 5_000,
    ): Pair<Histogram, org.HdrHistogram.Histogram> {
        val kt = Histogram(lowest, highest, digits)
        val java = org.HdrHistogram.Histogram(lowest, highest, digits)

        var seed = 42L
        repeat(sampleCount) {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val value = nextValue(seed) % highest
            kt.recordValue(value)
            java.recordValue(value)
        }
        return kt to java
    }

    private fun assertSameSteps(
        ktIter: Iterator<HistogramIterationValue>,
        javaIter: Iterator<org.HdrHistogram.HistogramIterationValue>,
        label: String,
    ) {
        var step = 0
        while (javaIter.hasNext()) {
            assertTrue(ktIter.hasNext(), "$label: kotlin iterator ended early at step $step")
            val j = javaIter.next()
            val k = ktIter.next()

            assertEquals(j.valueIteratedTo, k.valueIteratedTo, "$label step $step valueIteratedTo")
            assertEquals(j.valueIteratedFrom, k.valueIteratedFrom, "$label step $step valueIteratedFrom")
            assertEquals(j.countAtValueIteratedTo, k.countAtValueIteratedTo, "$label step $step countAtValueIteratedTo")
            assertEquals(
                j.countAddedInThisIterationStep,
                k.countAddedInThisIterationStep,
                "$label step $step countAddedInThisIterationStep",
            )
            assertEquals(j.totalCountToThisValue, k.totalCountToThisValue, "$label step $step totalCountToThisValue")
            assertEquals(j.totalValueToThisValue, k.totalValueToThisValue, "$label step $step totalValueToThisValue")
            assertEquals(j.percentile.toBits(), k.percentile.toBits(), "$label step $step percentile")
            assertEquals(
                j.percentileLevelIteratedTo.toBits(),
                k.percentileLevelIteratedTo.toBits(),
                "$label step $step percentileLevelIteratedTo",
            )
            step++
        }
        assertFalse(ktIter.hasNext(), "$label: kotlin iterator produced extra steps after $step")
    }

    @Test
    fun recordedValuesMatchesOfficial() {
        val (kt, java) = buildPair()
        assertSameSteps(kt.recordedValues().iterator(), java.recordedValues().iterator(), "recordedValues")

        val (ktCoarse, javaCoarse) = buildPair(lowest = 1_000L, highest = 10_000_000L, digits = 3)
        assertSameSteps(
            ktCoarse.recordedValues().iterator(),
            javaCoarse.recordedValues().iterator(),
            "recordedValues(lowest=1000)",
        )

        val ktEmpty = Histogram(1L, 1_000L, 3)
        val javaEmpty = org.HdrHistogram.Histogram(1L, 1_000L, 3)
        assertSameSteps(ktEmpty.recordedValues().iterator(), javaEmpty.recordedValues().iterator(), "recordedValues(empty)")
    }

    @Test
    fun allValuesMatchesOfficial() {
        val (kt, java) = buildPair(lowest = 1L, highest = 100_000L, digits = 2, sampleCount = 1_000)
        assertSameSteps(kt.allValues().iterator(), java.allValues().iterator(), "allValues")

        val (ktZeroDigits, javaZeroDigits) = buildPair(lowest = 1L, highest = 1_000L, digits = 0, sampleCount = 100)
        assertSameSteps(ktZeroDigits.allValues().iterator(), javaZeroDigits.allValues().iterator(), "allValues(digits=0)")
        assertSameSteps(ktZeroDigits.recordedValues().iterator(), javaZeroDigits.recordedValues().iterator(), "recordedValues(digits=0)")

        val ktEmpty = Histogram(1L, 1_000L, 2)
        val javaEmpty = org.HdrHistogram.Histogram(1L, 1_000L, 2)
        assertSameSteps(ktEmpty.allValues().iterator(), javaEmpty.allValues().iterator(), "allValues(empty)")
    }

    @Test
    fun percentilesMatchesOfficial() {
        val (kt, java) = buildPair()
        for (ticks in listOf(1, 3, 5, 10)) {
            assertSameSteps(
                kt.percentiles(ticks).iterator(),
                java.percentiles(ticks).iterator(),
                "percentiles($ticks)",
            )
        }

        val ktSingle = Histogram(1L, 1_000L, 3).apply { recordValue(42L) }
        val javaSingle = org.HdrHistogram.Histogram(1L, 1_000L, 3).apply { recordValue(42L) }
        assertSameSteps(ktSingle.percentiles(5).iterator(), javaSingle.percentiles(5).iterator(), "percentiles(single)")

        val ktDense = Histogram(1L, 10_000L, 3).apply {
            recordValue(500L, 1_000L)
            recordValue(5_000L, 10L)
        }
        val javaDense = org.HdrHistogram.Histogram(1L, 10_000L, 3).apply {
            recordValueWithCount(500L, 1_000L)
            recordValueWithCount(5_000L, 10L)
        }
        assertSameSteps(ktDense.percentiles(5).iterator(), javaDense.percentiles(5).iterator(), "percentiles(dense)")

        val ktEmpty = Histogram(1L, 1_000L, 3)
        val javaEmpty = org.HdrHistogram.Histogram(1L, 1_000L, 3)
        assertSameSteps(ktEmpty.percentiles(5).iterator(), javaEmpty.percentiles(5).iterator(), "percentiles(empty)")
    }

    @Test
    fun linearBucketValuesMatchesOfficial() {
        val (kt, java) = buildPair()
        for (step in listOf(100L, 1_000L, 50_000L, 2_000_000L)) {
            assertSameSteps(
                kt.linearBucketValues(step).iterator(),
                java.linearBucketValues(step).iterator(),
                "linear($step)",
            )
        }

        val ktCoarse = Histogram(1L, 10_000L, 3).apply { recordValue(5_000L) }
        val javaCoarse = org.HdrHistogram.Histogram(1L, 10_000L, 3).apply { recordValue(5_000L) }
        assertSameSteps(
            ktCoarse.linearBucketValues(1L).iterator(),
            javaCoarse.linearBucketValues(1L).iterator(),
            "linear(1, coarse bucket)",
        )
    }

    @Test
    fun logarithmicBucketValuesMatchesOfficial() {
        val (kt, java) = buildPair()
        for ((first, base) in listOf(10L to 2.0, 100L to 1.5, 1_000L to 10.0)) {
            assertSameSteps(
                kt.logarithmicBucketValues(first, base).iterator(),
                java.logarithmicBucketValues(first, base).iterator(),
                "log($first, $base)",
            )
        }

        val (ktCoarse, javaCoarse) = buildPair(lowest = 1_000L, highest = 1_000_000L, digits = 3, sampleCount = 1_000)
        assertSameSteps(
            ktCoarse.logarithmicBucketValues(500L, 2.0).iterator(),
            javaCoarse.logarithmicBucketValues(500L, 2.0).iterator(),
            "log(500, 2.0, lowest=1000)",
        )
    }

    private inline fun measureRuns(
        bean: com.sun.management.ThreadMXBean,
        threadId: Long,
        runs: Int,
        block: () -> Long,
    ): Long {
        val before = bean.getThreadAllocatedBytes(threadId)
        var sink = 0L
        repeat(runs) {
            sink += block()
        }
        val after = bean.getThreadAllocatedBytes(threadId)
        assertTrue(sink >= 0L)
        return after - before
    }

    @Test
    fun reusedIteratorsAreAllocationFree() {
        val (kt, _) = buildPair(sampleCount = 2_000)
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id

        val pIter = PercentileIterator(kt, 5)
        measureRuns(bean, id, 2_000) {
            pIter.reset()
            var acc = 0L
            while (pIter.hasNext()) {
                acc += pIter.next().valueIteratedTo
            }
            acc
        }
        val pSmall = measureRuns(bean, id, 1_000) {
            pIter.reset()
            var acc = 0L
            while (pIter.hasNext()) {
                acc += pIter.next().valueIteratedTo
            }
            acc
        }
        val pLarge = measureRuns(bean, id, 10_000) {
            pIter.reset()
            var acc = 0L
            while (pIter.hasNext()) {
                acc += pIter.next().valueIteratedTo
            }
            acc
        }
        val pPerRun = (pLarge - pSmall).toDouble() / 9_000.0
        println("Reused PercentileIterator steady-state allocation: $pPerRun B/run")
        assertTrue(pPerRun < 0.1, "reused PercentileIterator must not allocate (actual: $pPerRun B/run)")

        val rIter = RecordedValuesIterator(kt)
        measureRuns(bean, id, 2_000) {
            rIter.reset()
            var acc = 0L
            while (rIter.hasNext()) {
                acc += rIter.next().valueIteratedTo
            }
            acc
        }
        val rSmall = measureRuns(bean, id, 1_000) {
            rIter.reset()
            var acc = 0L
            while (rIter.hasNext()) {
                acc += rIter.next().valueIteratedTo
            }
            acc
        }
        val rLarge = measureRuns(bean, id, 10_000) {
            rIter.reset()
            var acc = 0L
            while (rIter.hasNext()) {
                acc += rIter.next().valueIteratedTo
            }
            acc
        }
        val rPerRun = (rLarge - rSmall).toDouble() / 9_000.0
        println("Reused RecordedValuesIterator steady-state allocation: $rPerRun B/run")
        assertTrue(rPerRun < 0.1, "reused RecordedValuesIterator must not allocate (actual: $rPerRun B/run)")
    }
}
