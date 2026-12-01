package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.iterators.AbstractHistogramIterator
import io.github.dsqrwym.hdrhistogram.iterators.AllValuesIterator
import io.github.dsqrwym.hdrhistogram.iterators.HistogramIterationValue
import io.github.dsqrwym.hdrhistogram.iterators.LinearIterator
import io.github.dsqrwym.hdrhistogram.iterators.LogarithmicIterator
import io.github.dsqrwym.hdrhistogram.iterators.PercentileIterator
import io.github.dsqrwym.hdrhistogram.iterators.RecordedValuesIterator
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalAtomicApi::class)
class IteratorTest {

    private fun sampleHistogram(): Histogram = Histogram(1L, 1_000_000L, 3).apply {
        recordValue(10L, 5L)
        recordValue(100L, 10L)
        recordValue(1_000L, 3L)
        recordValue(50_000L, 2L)
    }

    @Test
    fun recordedValuesVisitsOnlyNonZeroBucketsInOrder() {
        val h = sampleHistogram()
        val items = mutableListOf<HistogramIterationValue>()
        for (v in h.recordedValues()) {
            items.add(v.copy())
        }

        assertEquals(4, items.size)
        assertEquals(listOf(5L, 10L, 3L, 2L), items.map { it.countAtValueIteratedTo })
        assertEquals(listOf(5L, 10L, 3L, 2L), items.map { it.countAddedInThisIterationStep })
        assertEquals(listOf(5L, 15L, 18L, 20L), items.map { it.totalCountToThisValue })
        assertEquals(0L, items.first().valueIteratedFrom)
        for (i in 1 until items.size) {
            assertEquals(items[i - 1].valueIteratedTo, items[i].valueIteratedFrom)
        }
        assertEquals(100.0, items.last().percentile)
        assertEquals(h.maxValue, items.last().valueIteratedTo)
    }

    @Test
    fun recordedValuesOnEmptyHistogramIsEmpty() {
        val h = Histogram(1L, 1_000L, 3)
        val iterator = h.recordedValues().iterator()
        assertFalse(iterator.hasNext())
        assertFailsWith<NoSuchElementException> { iterator.next() }
    }

    @Test
    fun allValuesVisitsEverySlotIncludingEmptyHistogram() {
        val h = Histogram(1L, 1_000L, 2)
        h.recordValue(10L, 2L)
        h.recordValue(500L, 3L)

        var steps = 0
        var nonZeroSteps = 0
        var lastTotal = 0L
        for (v in h.allValues()) {
            steps++
            if (v.countAtValueIteratedTo > 0L) nonZeroSteps++
            lastTotal = v.totalCountToThisValue
        }

        assertEquals(h.countsArrayLength, steps)
        assertEquals(2, nonZeroSteps)
        assertEquals(h.totalCount, lastTotal)

        val empty = Histogram(1L, 1_000L, 2)
        var emptySteps = 0
        for (v in empty.allValues()) {
            emptySteps++
            assertEquals(0L, v.countAtValueIteratedTo)
            assertTrue(v.percentile.isNaN())
            assertEquals(v.copy(), v)
        }
        assertEquals(empty.countsArrayLength, emptySteps)
    }

    @Test
    fun percentileIteratorStartsAtZeroAndEndsAtHundred() {
        val h = sampleHistogram()
        val steps = mutableListOf<HistogramIterationValue>()
        for (v in h.percentiles(5)) {
            steps.add(v.copy())
        }

        assertTrue(steps.size >= 2)
        assertEquals(0.0, steps.first().percentileLevelIteratedTo)
        assertEquals(100.0, steps.last().percentileLevelIteratedTo)
        assertEquals(h.totalCount, steps.last().totalCountToThisValue)
        assertEquals(h.maxValue, steps.last().valueIteratedTo)
        assertEquals(h.totalCount, steps.sumOf { it.countAddedInThisIterationStep })
        for (step in steps) {
            assertTrue(step.percentileLevelIteratedTo <= step.percentile)
        }
    }

    @Test
    fun percentileIteratorOnSingleSampleEmitsZeroAndHundred() {
        val h = Histogram(1L, 1_000L, 3).apply { recordValue(42L) }
        val steps = h.percentiles(5).map { it.copy() }

        assertEquals(2, steps.size)
        assertEquals(0.0, steps[0].percentileLevelIteratedTo)
        assertEquals(1L, steps[0].countAddedInThisIterationStep)
        assertEquals(100.0, steps[1].percentileLevelIteratedTo)
        assertEquals(0L, steps[1].countAddedInThisIterationStep)
    }

    @Test
    fun percentileIteratorOnEmptyHistogramIsEmpty() {
        val h = Histogram(1L, 1_000L, 3)
        assertFalse(h.percentiles(5).iterator().hasNext())
    }

    @Test
    fun linearBucketValuesAggregatesByFixedWidth() {
        val h = Histogram(1L, 1_000L, 3).apply {
            recordValue(5L, 2L)
            recordValue(15L, 3L)
            recordValue(25L, 5L)
        }
        val steps = h.linearBucketValues(10L).map { it.copy() }

        assertEquals(listOf(9L, 19L, 29L), steps.map { it.valueIteratedTo })
        assertEquals(listOf(2L, 3L, 5L), steps.map { it.countAddedInThisIterationStep })
        assertEquals(listOf(2L, 5L, 10L), steps.map { it.totalCountToThisValue })

        val small = Histogram(1L, 1_000L, 3).apply { recordValue(50L, 4L) }
        val hugeStep = small.linearBucketValues(100_000L).map { it.copy() }
        assertEquals(1, hugeStep.size)
        assertEquals(99_999L, hugeStep[0].valueIteratedTo)
        assertEquals(4L, hugeStep[0].totalCountToThisValue)
    }

    @Test
    fun logarithmicBucketValuesGrowsExponentially() {
        val h = Histogram(1L, 10_000L, 3).apply {
            recordValue(5L, 1L)
            recordValue(50L, 2L)
            recordValue(500L, 3L)
        }
        val steps = h.logarithmicBucketValues(10L, 10.0).map { it.copy() }

        assertEquals(listOf(9L, 99L, 999L), steps.map { it.valueIteratedTo })
        assertEquals(listOf(1L, 2L, 3L), steps.map { it.countAddedInThisIterationStep })
        assertEquals(6L, steps.last().totalCountToThisValue)

        val fractional = h.logarithmicBucketValues(10L, 1.5).map { it.copy() }
        assertEquals(h.totalCount, fractional.sumOf { it.countAddedInThisIterationStep })
    }

    @Test
    fun iteratorsReuseSameInstanceAndSupportPolymorphicAndParameterizedReset() {
        val h1 = sampleHistogram()
        val iter = RecordedValuesIterator(h1)

        val firstRef = iter.next()
        val secondRef = iter.next()
        assertSame(firstRef, secondRef)

        iter.reset()
        var sum = 0L
        while (iter.hasNext()) {
            sum += iter.next().countAddedInThisIterationStep
        }
        assertEquals(h1.totalCount, sum)

        val h2 = Histogram(1_000L, 100_000L, 3).apply {
            recordValue(2_000L, 3L)
        }
        val base: AbstractHistogramIterator = LinearIterator(h1, 10L)
        base.reset(h2)
        var polySum = 0L
        while (base.hasNext()) {
            polySum += base.next().countAddedInThisIterationStep
        }
        assertEquals(3L, polySum)

        val pIter = PercentileIterator(h1, 5)
        pIter.reset(10)
        assertTrue(pIter.asSequence().count() >= 2)
        pIter.reset(h2, 2)
        var pSum = 0L
        while (pIter.hasNext()) {
            pSum += pIter.next().countAddedInThisIterationStep
        }
        assertEquals(3L, pSum)

        val lIter = LinearIterator(h1, 10L)
        lIter.reset(50L)
        var lSum = 0L
        while (lIter.hasNext()) {
            lSum += lIter.next().countAddedInThisIterationStep
        }
        assertEquals(h1.totalCount, lSum)
        lIter.reset(h2, 500L)
        lSum = 0L
        while (lIter.hasNext()) {
            lSum += lIter.next().countAddedInThisIterationStep
        }
        assertEquals(3L, lSum)

        val logIter = LogarithmicIterator(h1, 10L, 10.0)
        logIter.reset(20L, 2.0)
        var logSum = 0L
        while (logIter.hasNext()) {
            logSum += logIter.next().countAddedInThisIterationStep
        }
        assertEquals(h1.totalCount, logSum)
        logIter.reset(h2, 500L, 2.0)
        logSum = 0L
        while (logIter.hasNext()) {
            logSum += logIter.next().countAddedInThisIterationStep
        }
        assertEquals(3L, logSum)

        val allIter = AllValuesIterator(h1)
        allIter.reset()
        assertEquals(h1.countsArrayLength, allIter.asSequence().count())
        allIter.reset(h2)
        assertEquals(h2.countsArrayLength, allIter.asSequence().count())
    }

    @Test
    fun iteratorsWorkOnAtomicHistogram() {
        val atomic = AtomicHistogram(1L, 10_000L, 3).apply {
            recordValue(10L, 3L)
            recordValue(500L, 7L)
        }

        val recorded = atomic.recordedValues().map { it.copy() }
        assertEquals(2, recorded.size)
        assertEquals(10L, recorded.last().totalCountToThisValue)

        val percentiles = atomic.percentiles(5).map { it.copy() }
        assertEquals(10L, percentiles.sumOf { it.countAddedInThisIterationStep })

        val linear = atomic.linearBucketValues(100L).map { it.copy() }
        assertEquals(10L, linear.sumOf { it.countAddedInThisIterationStep })

        val log = atomic.logarithmicBucketValues(10L, 2.0).map { it.copy() }
        assertEquals(10L, log.sumOf { it.countAddedInThisIterationStep })
    }

    @Test
    fun modifyingHistogramDuringIterationThrows() {
        val h = sampleHistogram()
        val iter = h.recordedValues().iterator()
        iter.next()
        h.recordValue(200L)

        assertFailsWith<IllegalStateException> { iter.hasNext() }
        assertFailsWith<IllegalStateException> { iter.next() }

        val hAll = sampleHistogram()
        val allIter = hAll.allValues().iterator()
        allIter.next()
        hAll.recordValue(300L)
        assertFailsWith<IllegalStateException> { allIter.hasNext() }
    }

    @Test
    fun invalidIteratorParametersAreRejected() {
        val h = sampleHistogram()

        assertFailsWith<IllegalArgumentException> { h.percentiles(0) }
        assertFailsWith<IllegalArgumentException> { h.percentiles(-1) }
        assertFailsWith<IllegalArgumentException> { h.linearBucketValues(0L) }
        assertFailsWith<IllegalArgumentException> { h.linearBucketValues(-10L) }
        assertFailsWith<IllegalArgumentException> { h.logarithmicBucketValues(0L, 2.0) }
        assertFailsWith<IllegalArgumentException> { h.logarithmicBucketValues(10L, 1.0) }
        assertFailsWith<IllegalArgumentException> { h.logarithmicBucketValues(10L, 0.5) }
        assertFailsWith<IllegalArgumentException> { h.logarithmicBucketValues(10L, Double.NaN) }
        assertFailsWith<IllegalArgumentException> { h.logarithmicBucketValues(10L, Double.POSITIVE_INFINITY) }

        assertFailsWith<IllegalArgumentException> { PercentileIterator(h, 0) }
        assertFailsWith<IllegalArgumentException> { LinearIterator(h, 0L) }
        assertFailsWith<IllegalArgumentException> { LogarithmicIterator(h, 0L, 2.0) }
        assertFailsWith<IllegalArgumentException> { LogarithmicIterator(h, 10L, Double.POSITIVE_INFINITY) }

        val pIter = PercentileIterator(h, 5)
        assertFailsWith<IllegalArgumentException> { pIter.reset(0) }
        assertFailsWith<IllegalArgumentException> { pIter.reset(h, -1) }

        val lIter = LinearIterator(h, 10L)
        assertFailsWith<IllegalArgumentException> { lIter.reset(0L) }
        assertFailsWith<IllegalArgumentException> { lIter.reset(h, -5L) }

        val logIter = LogarithmicIterator(h, 10L, 2.0)
        assertFailsWith<IllegalArgumentException> { logIter.reset(0L, 2.0) }
        assertFailsWith<IllegalArgumentException> { logIter.reset(h, 10L, 1.0) }
    }

    @Test
    fun iterationValueCopyEqualsHashCodeAndToString() {
        val h = sampleHistogram()
        val iter = h.recordedValues().iterator()
        val live = iter.next()
        val snapshot = live.copy()

        assertEquals(snapshot, live)
        assertEquals(snapshot.hashCode(), live.hashCode())
        val text = snapshot.toString()
        assertTrue(text.startsWith("HistogramIterationValue("))
        assertTrue(text.contains("valueIteratedTo="))
        assertTrue(text.contains("totalCountToThisValue="))
        assertTrue(text.contains("percentileLevelIteratedTo="))

        val originalTo = snapshot.valueIteratedTo
        val nextLive = iter.next()
        assertSame(live, nextLive)
        assertEquals(originalTo, snapshot.valueIteratedTo)
        assertTrue(snapshot != nextLive)
    }
}
