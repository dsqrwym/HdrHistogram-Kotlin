package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import io.github.dsqrwym.hdrhistogram.HistogramSnapshot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class V2EncodingOracleTest {

    private fun encodeOfficialV2(official: org.HdrHistogram.AbstractHistogram): ByteArray {
        val buf = ByteBuffer
            .allocate(official.getNeededByteBufferCapacity())
            .order(ByteOrder.BIG_ENDIAN)
        val written = official.encodeIntoByteBuffer(buf)
        buf.flip()
        val out = ByteArray(written)
        buf.get(out)
        return out
    }

    private fun <T> assertMatchesOfficial(
        official: org.HdrHistogram.AbstractHistogram,
        kt: T,
        label: String,
    ) where T : HistogramCoreAlg, T : HistogramSnapshot {
        assertEquals(official.getLowestDiscernibleValue(), kt.lowestDiscernibleValue, "$label: lowest")
        assertEquals(official.getHighestTrackableValue(), kt.highestTrackableValue, "$label: highest")
        assertEquals(official.getNumberOfSignificantValueDigits(), kt.numberOfSignificantValueDigits, "$label: digits")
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
    fun testEncodedBytesMatchOfficialByteForByte() {
        // 1. Empty histogram
        run {
            val kt = Histogram(1L, 1_000_000L, 3)
            val official = org.HdrHistogram.Histogram(1L, 1_000_000L, 3)
            assertContentEquals(encodeOfficialV2(official), kt.encodeToByteArray())
        }

        // 2. Single zero sample (lowest=1 and lowest=1_000)
        for (lowest in longArrayOf(1L, 1_000L)) {
            val kt = Histogram(lowest, 1_000_000L, 3).apply { recordValue(0L, 5L) }
            val official = org.HdrHistogram.Histogram(lowest, 1_000_000L, 3).apply {
                recordValueWithCount(0L, 5L)
            }
            assertContentEquals(encodeOfficialV2(official), kt.encodeToByteArray())
        }

        // 3. Significant digits 0..5 with random values & counts
        for (digits in 0..5) {
            val kt = Histogram(1L, 1_000_000L, digits)
            val official = org.HdrHistogram.Histogram(1L, 1_000_000L, digits)
            val rng = Random(20261202 + digits)
            repeat(200) {
                val value = rng.nextLong(1L, 1_000_000L)
                val count = rng.nextLong(1L, 101L)
                kt.recordValue(value, count)
                official.recordValueWithCount(value, count)
            }
            assertContentEquals(encodeOfficialV2(official), kt.encodeToByteArray())
        }

        // 4. Coarse lowestDiscernibleValue
        run {
            val kt = Histogram(1_000L, 10_000_000L, 3)
            val official = org.HdrHistogram.Histogram(1_000L, 10_000_000L, 3)
            val rng = Random(991)
            repeat(300) {
                val value = rng.nextLong(1_000L, 10_000_000L)
                val count = rng.nextLong(1L, 50L)
                kt.recordValue(value, count)
                official.recordValueWithCount(value, count)
            }
            assertContentEquals(encodeOfficialV2(official), kt.encodeToByteArray())
        }

        // 5. Large nanosecond range + huge counts (6-byte and 9-byte ZigZag encodings)
        run {
            val bound = 3_600_000_000_000L
            val kt = Histogram(1L, bound, 5)
            val official = org.HdrHistogram.Histogram(1L, bound, 5)
            kt.recordValue(1_000L, 1_000_000_000_000L)
            kt.recordValue(bound, Long.MAX_VALUE / 4L)
            official.recordValueWithCount(1_000L, 1_000_000_000_000L)
            official.recordValueWithCount(bound, Long.MAX_VALUE / 4L)

            assertContentEquals(encodeOfficialV2(official), kt.encodeToByteArray())
        }
    }

    @Test
    fun testBidirectionalCrossDecodeKotlinToJavaAndJavaToKotlin() {
        val lowest = 1L
        val highest = 10_000_000L
        val digits = 3

        val ktSingle = Histogram(lowest, highest, digits)
        val ktAtomic = AtomicHistogram(lowest, highest, digits)
        val javaSingle = org.HdrHistogram.Histogram(lowest, highest, digits)
        val javaAtomic = org.HdrHistogram.AtomicHistogram(lowest, highest, digits)

        val rng = Random(4242)
        repeat(500) {
            val value = rng.nextLong(1L, highest)
            val count = rng.nextLong(1L, 25L)
            ktSingle.recordValue(value, count)
            ktAtomic.recordValue(value, count)
            javaSingle.recordValueWithCount(value, count)
            javaAtomic.recordValueWithCount(value, count)
        }

        // Kotlin -> Java
        val ktSingleBytes = ktSingle.encodeToByteArray()
        val ktAtomicBytes = ktAtomic.encodeToByteArray()
        assertContentEquals(encodeOfficialV2(javaSingle), ktSingleBytes)
        assertContentEquals(ktSingleBytes, ktAtomicBytes)

        val javaDecodedFromSingle = org.HdrHistogram.Histogram.decodeFromByteBuffer(
            ByteBuffer.wrap(ktSingleBytes).order(ByteOrder.BIG_ENDIAN),
            0L,
        )
        val javaDecodedFromAtomic = org.HdrHistogram.AtomicHistogram.decodeFromByteBuffer(
            ByteBuffer.wrap(ktAtomicBytes).order(ByteOrder.BIG_ENDIAN),
            0L,
        )
        assertMatchesOfficial(javaDecodedFromSingle, ktSingle, "Kotlin Histogram -> Java Histogram")
        assertMatchesOfficial(javaDecodedFromAtomic, ktAtomic, "Kotlin Atomic -> Java Atomic")

        // Java -> Kotlin
        val javaSingleBytes = encodeOfficialV2(javaSingle)
        val javaAtomicBytes = encodeOfficialV2(javaAtomic)
        val ktDecodedFromSingle = Histogram.decodeFromByteArray(javaSingleBytes)
        val ktDecodedFromAtomic = AtomicHistogram.decodeFromByteArray(javaAtomicBytes)
        assertMatchesOfficial(javaSingle, ktDecodedFromSingle, "Java Histogram -> Kotlin Histogram")
        assertMatchesOfficial(javaAtomic, ktDecodedFromAtomic, "Java Atomic -> Kotlin Atomic")
    }

    @Test
    fun testDecodeJavaShiftedHistogramWithNonZeroNormalizingIndexOffset() {
        val official = org.HdrHistogram.Histogram(1L, 1_000_000L, 3)
        official.recordValueWithCount(4_000L, 5L)
        official.recordValueWithCount(10_000L, 3L)
        official.recordValueWithCount(50_000L, 2L)
        official.shiftValuesLeft(2)

        val javaBytes = encodeOfficialV2(official)
        val normalizingOffset = ByteBuffer.wrap(javaBytes).order(ByteOrder.BIG_ENDIAN).getInt(8)
        assertNotEquals(0, normalizingOffset, "Java shifted histogram should write non-zero normalizingIndexOffset")

        val decoded = Histogram.decodeFromByteArray(javaBytes)
        assertMatchesOfficial(official, decoded, "Java shifted histogram -> Kotlin")
    }

    @Test
    fun testMinBarCrossCompatibilityWithOfficial() {
        val kt = Histogram(1L, 1_000L, 3).apply { recordValue(123L, 7L) }
        val official = org.HdrHistogram.Histogram(1L, 1_000L, 3).apply {
            recordValueWithCount(123L, 7L)
        }

        val ktDecodedFromJava = Histogram.decodeFromByteArray(
            encodeOfficialV2(official),
            minBarForHighestTrackableValue = 1_000_000L,
        )
        val javaDecodedFromKt = org.HdrHistogram.Histogram.decodeFromByteBuffer(
            ByteBuffer.wrap(kt.encodeToByteArray()).order(ByteOrder.BIG_ENDIAN),
            1_000_000L,
        )
        assertMatchesOfficial(javaDecodedFromKt, ktDecodedFromJava, "minBar=1_000_000L")
    }

    @Test
    fun testSingleZeroAndIsolatedZeroMatchOfficialByteForByte() {
        val kt = Histogram(1L, 1_000L, 2)
        val official = org.HdrHistogram.Histogram(1L, 1_000L, 2)
        for ((value, count) in listOf(0L to 2L, 2L to 3L, 50L to 7L)) {
            kt.recordValue(value, count)
            official.recordValueWithCount(value, count)
        }

        val ktBytes = kt.encodeToByteArray()
        val javaBytes = encodeOfficialV2(official)
        assertContentEquals(javaBytes, ktBytes)

        val ktDecoded = Histogram.decodeFromByteArray(javaBytes)
        val javaDecoded = org.HdrHistogram.Histogram.decodeFromByteBuffer(
            ByteBuffer.wrap(ktBytes).order(ByteOrder.BIG_ENDIAN),
            0L,
        )
        assertMatchesOfficial(javaDecoded, ktDecoded, "isolated zero bidirectional")
    }
}
