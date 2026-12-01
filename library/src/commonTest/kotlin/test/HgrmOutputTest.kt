package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalAtomicApi::class)
class HgrmOutputTest {

    @Test
    fun plainTextOutputContainsHeaderBodyAndFooter() {
        val histogram = Histogram(1L, 1_000_000L, 3)
        histogram.recordValue(10L, 5L)
        histogram.recordValue(100L, 10L)
        histogram.recordValue(1_000L, 5L)

        val output = histogram.outputPercentileDistribution(
            percentileTicksPerHalfDistance = 5,
            outputValueUnitScalingRatio = 1.0,
            useCsvFormat = false,
        )

        val lines = output.lines()
        assertEquals(
            "       Value     Percentile TotalCount 1/(1-Percentile)",
            lines[0],
        )
        assertEquals("", lines[1])

        val hundredPercentLine = lines.first { line ->
            line.trimStart().split(Regex("\\s+")).getOrNull(1) == "1.000000000000"
        }
        val tokens = hundredPercentLine.trim().split(Regex("\\s+"))
        assertEquals(3, tokens.size)
        assertFalse(hundredPercentLine.endsWith(" "))

        assertTrue(lines.any { it.startsWith("#[Mean    = ") })
        assertTrue(lines.any { it.startsWith("#[Max     = ") })
        assertTrue(lines.any { it.startsWith("#[Buckets = ") })
    }

    @Test
    fun csvOutputHasNoFooterAndEndsWithInfinity() {
        val histogram = Histogram(1L, 1_000_000L, 3)
        histogram.recordValue(10L, 5L)
        histogram.recordValue(100L, 10L)
        histogram.recordValue(1_000L, 5L)

        val output = histogram.outputPercentileDistribution(
            percentileTicksPerHalfDistance = 5,
            outputValueUnitScalingRatio = 1.0,
            useCsvFormat = true,
        )

        val nonEmptyLines = output.lines().filter { it.isNotEmpty() }
        assertEquals(
            "\"Value\",\"Percentile\",\"TotalCount\",\"1/(1-Percentile)\"",
            nonEmptyLines.first(),
        )
        assertTrue(nonEmptyLines.last().endsWith(",Infinity"))
        assertFalse(output.contains("#[Mean"))
    }

    @Test
    fun emptyHistogramOutputsHeaderAndFooter() {
        val histogram = Histogram(1L, 1_000L, 2)

        val plainLines = histogram.outputPercentileDistribution(useCsvFormat = false)
            .lines()
            .filter { it.isNotEmpty() }
        assertEquals(4, plainLines.size)
        assertEquals("       Value     Percentile TotalCount 1/(1-Percentile)", plainLines[0])
        assertTrue(plainLines[1].startsWith("#[Mean    = "))
        assertTrue(plainLines[2].startsWith("#[Max     = "))
        assertTrue(plainLines[3].startsWith("#[Buckets = "))

        val csv = histogram.outputPercentileDistribution(useCsvFormat = true)
        assertEquals("\"Value\",\"Percentile\",\"TotalCount\",\"1/(1-Percentile)\"\n", csv)
    }

    @Test
    fun scalingAndHalfUpRoundingBehaveConsistentlyAcrossTargets() {
        fun firstDataValueColumn(value: Long, digits: Int, scale: Double): String {
            val h = Histogram(1L, 1_000_000L, digits)
            h.recordValue(value)
            val csv = h.outputPercentileDistribution(
                percentileTicksPerHalfDistance = 1,
                outputValueUnitScalingRatio = scale,
                useCsvFormat = true,
            )
            val firstDataLine = csv.lines()[1]
            return firstDataLine.substringBefore(',')
        }

        assertEquals("0.11", firstDataValueColumn(105L, digits = 2, scale = 1000.0))
        assertEquals("0.01", firstDataValueColumn(99L, digits = 2, scale = 10000.0))
        assertEquals("0.01", firstDataValueColumn(5L, digits = 2, scale = 1000.0))
        assertEquals("0.00", firstDataValueColumn(4L, digits = 2, scale = 1000.0))

        assertEquals("0.100", firstDataValueColumn(995L, digits = 3, scale = 10000.0))
        assertEquals("0.099", firstDataValueColumn(994L, digits = 3, scale = 10000.0))
        assertEquals("0.101", firstDataValueColumn(1005L, digits = 3, scale = 10000.0))

        val zeroDigitsOne = firstDataValueColumn(1L, digits = 0, scale = 0.4)
        assertEquals("3", zeroDigitsOne)
        assertFalse(zeroDigitsOne.contains('.'))

        val zeroDigitsSeven = firstDataValueColumn(7L, digits = 0, scale = 2.0)
        assertEquals("4", zeroDigitsSeven)
        assertFalse(zeroDigitsSeven.contains('.'))

        val large = Histogram(1L, 3_600_000_000_000L, 5)
        large.recordValue(1_000L)
        large.recordValue(3_600_000_000_000L)
        val largePlain = large.outputPercentileDistribution(useCsvFormat = false)
        assertFalse(largePlain.contains("NaN"))
        assertFalse(largePlain.contains("Infinity"))
    }

    @Test
    fun appendableOverloadAndAtomicHistogramMatchStringOverload() {
        val single = Histogram(1L, 100_000L, 3)
        val atomic = AtomicHistogram(1L, 100_000L, 3)
        val samples = listOf(15L, 250L, 250L, 4_200L, 99_000L)
        for (sample in samples) {
            single.recordValue(sample)
            atomic.recordValue(sample)
        }

        val sbPlain = StringBuilder()
        single.outputPercentileDistribution(sbPlain, 3, 10.0, false)
        assertEquals(single.outputPercentileDistribution(3, 10.0, false), sbPlain.toString())
        assertEquals(
            single.outputPercentileDistribution(3, 10.0, false),
            atomic.outputPercentileDistribution(3, 10.0, false),
        )

        val sbCsv = StringBuilder()
        atomic.outputPercentileDistribution(sbCsv, 3, 10.0, true)
        assertEquals(single.outputPercentileDistribution(3, 10.0, true), sbCsv.toString())
    }

    @Test
    fun invalidParametersAreRejected() {
        val histogram = Histogram(1L, 1_000L, 2)

        assertFailsWith<IllegalArgumentException> {
            histogram.outputPercentileDistribution(percentileTicksPerHalfDistance = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            histogram.outputPercentileDistribution(percentileTicksPerHalfDistance = -2)
        }
        assertFailsWith<IllegalArgumentException> {
            histogram.outputPercentileDistribution(outputValueUnitScalingRatio = 0.0)
        }
        assertFailsWith<IllegalArgumentException> {
            histogram.outputPercentileDistribution(outputValueUnitScalingRatio = -1.0)
        }
        assertFailsWith<IllegalArgumentException> {
            histogram.outputPercentileDistribution(outputValueUnitScalingRatio = Double.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            histogram.outputPercentileDistribution(outputValueUnitScalingRatio = Double.POSITIVE_INFINITY)
        }
    }
}
