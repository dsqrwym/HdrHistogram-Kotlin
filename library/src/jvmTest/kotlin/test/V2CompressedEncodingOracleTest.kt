package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import io.github.dsqrwym.hdrhistogram.HistogramSnapshot
import io.github.dsqrwym.hdrhistogram.readIntBE
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class V2CompressedEncodingOracleTest {

    private fun encodeOfficialCompressedV2(
        official: org.HdrHistogram.AbstractHistogram,
        compressionLevel: Int = -1,
    ): ByteArray {
        val buf = ByteBuffer
            .allocate(maxOf(official.getNeededByteBufferCapacity() + 64, 1024))
            .order(ByteOrder.BIG_ENDIAN)
        val written = official.encodeIntoCompressedByteBuffer(buf, compressionLevel)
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
    fun testBidirectionalCompressedBytesAndBase64WithOfficial() {
        for (digits in 0..5) {
            val ktSingle = Histogram(1L, 1_000_000L, digits)
            val ktAtomic = AtomicHistogram(1L, 1_000_000L, digits)
            val javaSingle = org.HdrHistogram.Histogram(1L, 1_000_000L, digits)
            val javaAtomic = org.HdrHistogram.AtomicHistogram(1L, 1_000_000L, digits)

            val rng = Random(20261203 + digits)
            repeat(300) {
                val value = rng.nextLong(1L, 1_000_000L)
                val count = rng.nextLong(1L, 80L)
                ktSingle.recordValue(value, count)
                ktAtomic.recordValue(value, count)
                javaSingle.recordValueWithCount(value, count)
                javaAtomic.recordValueWithCount(value, count)
            }

            for (level in intArrayOf(-1, 0, 1, 6, 9)) {
                // Kotlin -> Official Java
                val ktBytes = ktSingle.encodeToCompressedByteArray(level)
                assertEquals(0x1c849314, readIntBE(ktBytes, 0))
                assertEquals(ktBytes.size - 8, readIntBE(ktBytes, 4))

                val javaFromKtBytes = org.HdrHistogram.Histogram.decodeFromCompressedByteBuffer(
                    ByteBuffer.wrap(ktBytes).order(ByteOrder.BIG_ENDIAN),
                    0L,
                )
                assertMatchesOfficial(javaFromKtBytes, ktSingle, "Kt->Java digits=$digits level=$level")

                val ktBase64 = ktAtomic.encodeToCompressedBase64(level)
                val javaFromKtBase64 = org.HdrHistogram.AtomicHistogram.fromString(ktBase64)
                assertMatchesOfficial(javaFromKtBase64, ktAtomic, "KtBase64->JavaAtomic digits=$digits level=$level")

                // Official Java -> Kotlin
                val javaBytes = encodeOfficialCompressedV2(javaSingle, level)
                val ktFromJavaBytes = Histogram.decodeFromCompressedByteArray(javaBytes)
                assertMatchesOfficial(javaSingle, ktFromJavaBytes, "Java->Kt digits=$digits level=$level")

                val javaBase64 = Base64.getEncoder().encodeToString(encodeOfficialCompressedV2(javaAtomic, level))
                val ktAtomicFromJavaBase64 = AtomicHistogram.decodeFromCompressedBase64(javaBase64)
                assertMatchesOfficial(javaAtomic, ktAtomicFromJavaBase64, "JavaBase64->KtAtomic digits=$digits level=$level")
            }
        }
    }

    @Test
    fun testJavaShiftedAndMinBarCompressedCrossCompatibility() {
        val official = org.HdrHistogram.Histogram(1L, 1_000_000L, 3).apply {
            recordValueWithCount(4_000L, 5L)
            recordValueWithCount(10_000L, 3L)
            recordValueWithCount(50_000L, 2L)
            shiftValuesLeft(2)
        }

        val javaCompressed = encodeOfficialCompressedV2(official)
        val ktDecodedShifted = Histogram.decodeFromCompressedByteArray(javaCompressed)
        assertMatchesOfficial(official, ktDecodedShifted, "Java shifted compressed -> Kotlin")

        val javaDecodedWithMinBar = org.HdrHistogram.Histogram.decodeFromCompressedByteBuffer(
            ByteBuffer.wrap(javaCompressed).order(ByteOrder.BIG_ENDIAN),
            50_000_000L,
        )
        val ktDecodedWithMinBar = Histogram.decodeFromCompressedByteArray(
            javaCompressed,
            minBarForHighestTrackableValue = 50_000_000L,
        )
        assertMatchesOfficial(javaDecodedWithMinBar, ktDecodedWithMinBar, "Java compressed minBar -> Kotlin")
    }
}
