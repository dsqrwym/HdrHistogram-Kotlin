package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import io.github.dsqrwym.hdrhistogram.ZigZagEncoding
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class V2EncodingTest {

    private fun putIntBE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }

    private fun putLongBE(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value ushr 56).toByte()
        buf[offset + 1] = (value ushr 48).toByte()
        buf[offset + 2] = (value ushr 40).toByte()
        buf[offset + 3] = (value ushr 32).toByte()
        buf[offset + 4] = (value ushr 24).toByte()
        buf[offset + 5] = (value ushr 16).toByte()
        buf[offset + 6] = (value ushr 8).toByte()
        buf[offset + 7] = value.toByte()
    }

    @Test
    fun testZigZagRoundTripAllByteLengthBoundaries() {
        val cases = listOf(
            0L to 1,
            -1L to 1,
            1L to 1,
            63L to 1,
            -64L to 1,
            64L to 2,
            -65L to 2,
            8_191L to 2,
            -8_192L to 2,
            8_192L to 3,
            (1L shl 20) - 1L to 3,
            1L shl 20 to 4,
            (1L shl 27) - 1L to 4,
            1L shl 27 to 5,
            (1L shl 34) - 1L to 5,
            1L shl 34 to 6,
            (1L shl 41) - 1L to 6,
            1L shl 41 to 7,
            (1L shl 48) - 1L to 7,
            1L shl 48 to 8,
            (1L shl 55) - 1L to 8,
            -(1L shl 55) to 8,
            1L shl 55 to 9,
            -(1L shl 55) - 1L to 9,
            Long.MAX_VALUE to 9,
            Long.MIN_VALUE to 9,
        )

        for ((value, expectedBytes) in cases) {
            assertEquals(expectedBytes, ZigZagEncoding.encodedLength(value), "encodedLength($value)")

            val buf = ByteArray(16) { 0x5A.toByte() }
            val startOffset = 3
            val endOffset = ZigZagEncoding.putLong(buf, startOffset, value)
            assertEquals(startOffset + expectedBytes, endOffset, "written bytes for $value")
            assertEquals(0x5A.toByte(), buf[startOffset - 1])
            assertEquals(0x5A.toByte(), buf[endOffset])

            var decodedValue = 0L
            var nextOffset = -1
            ZigZagEncoding.getLong(buf, startOffset, endOffset) { v, next ->
                decodedValue = v
                nextOffset = next
            }
            assertEquals(value, decodedValue, "round-trip for $value")
            assertEquals(endOffset, nextOffset, "nextOffset for $value")
        }
    }

    @Test
    fun testZigZagKnownWireBytes() {
        fun encodeSingle(value: Long): ByteArray {
            val out = ByteArray(ZigZagEncoding.encodedLength(value))
            val end = ZigZagEncoding.putLong(out, 0, value)
            assertEquals(out.size, end)
            return out
        }

        assertContentEquals(byteArrayOf(0x00), encodeSingle(0L))
        assertContentEquals(byteArrayOf(0x01), encodeSingle(-1L))
        assertContentEquals(byteArrayOf(0x02), encodeSingle(1L))
        assertContentEquals(byteArrayOf(0x03), encodeSingle(-2L))
        assertContentEquals(byteArrayOf(0x7F), encodeSingle(-64L))
        assertContentEquals(byteArrayOf(0x80.toByte(), 0x01), encodeSingle(64L))
        assertContentEquals(ByteArray(9) { 0xFF.toByte() }, encodeSingle(Long.MIN_VALUE))
        assertContentEquals(
            byteArrayOf(
                0xFE.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
                0xFF.toByte(),
            ),
            encodeSingle(Long.MAX_VALUE),
        )
    }

    @Test
    fun testZigZagRejectsSmallTargetAndTruncatedInput() {
        val values = listOf(64L, 1L shl 20, Long.MAX_VALUE, Long.MIN_VALUE)
        for (value in values) {
            val needed = ZigZagEncoding.encodedLength(value)
            val tooSmall = ByteArray(needed - 1)
            assertFailsWith<IllegalArgumentException> {
                ZigZagEncoding.putLong(tooSmall, 0, value)
            }
        }

        val truncatedInputs = listOf(
            byteArrayOf(),
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0x80.toByte(), 0x80.toByte()),
            ByteArray(8) { 0xFF.toByte() },
        )
        for (input in truncatedInputs) {
            assertFailsWith<IllegalArgumentException> {
                ZigZagEncoding.getLong(input, 0, input.size) { _, _ -> }
            }
        }
    }

    @Test
    fun testEmptyHistogramEncodesTo41BytesAndRoundTrips() {
        val empty = Histogram(1L, 1_000_000L, 3)
        val encoded = empty.encodeToByteArray()

        assertEquals(41, encoded.size)
        // cookie = 0x1c849313
        assertEquals(0x1c.toByte(), encoded[0])
        assertEquals(0x84.toByte(), encoded[1])
        assertEquals(0x93.toByte(), encoded[2])
        assertEquals(0x13.toByte(), encoded[3])
        // payloadLength = 1, payload = [0x00]
        assertEquals(0.toByte(), encoded[4])
        assertEquals(0.toByte(), encoded[5])
        assertEquals(0.toByte(), encoded[6])
        assertEquals(1.toByte(), encoded[7])
        assertEquals(0x00.toByte(), encoded[40])

        val decoded = Histogram.decodeFromByteArray(encoded)
        assertEquals(0L, decoded.totalCount)
        assertEquals(0L, decoded.minValue)
        assertEquals(0L, decoded.maxValue)
        assertEquals(Long.MAX_VALUE, decoded.minNonZeroValue)
        assertEquals(empty, decoded)
    }

    @Test
    fun testSingleIsolatedZeroAndZeroRunsEncodeAndDecode() {
        val histogram = Histogram(1L, 1_000L, 2)
        histogram.recordValue(0L, 2L)
        histogram.recordValue(2L, 3L)
        histogram.recordValue(10L, 5L)

        val encoded = histogram.encodeToByteArray()
        val payload = encoded.copyOfRange(40, encoded.size)
        assertContentEquals(
            byteArrayOf(0x04, 0x00, 0x06, 0x0D, 0x0A),
            payload,
        )

        val decoded = Histogram.decodeFromByteArray(encoded)
        assertEquals(histogram, decoded)
        assertEquals(2L, decoded.countAtValue(0L))
        assertEquals(0L, decoded.countAtValue(1L))
        assertEquals(3L, decoded.countAtValue(2L))
        assertEquals(5L, decoded.countAtValue(10L))
    }

    @Test
    fun testRoundTripHistogramAndAtomicHistogramWithSliceAndOffset() {
        val single = Histogram(1L, 1_000_000L, 3)
        val atomic = AtomicHistogram(1L, 1_000_000L, 3)
        val samples = listOf(
            0L to 4L,
            15L to 12L,
            1_234L to 1_000_000_000L,
            45_678L to 7L,
            single.highestRecordableValue to 2L,
        )
        for ((value, count) in samples) {
            single.recordValue(value, count)
            atomic.recordValue(value, count)
        }

        val exactSingle = single.encodeToByteArray()
        val exactAtomic = atomic.encodeToByteArray()
        assertContentEquals(exactSingle, exactAtomic)
        assertTrue(single.neededByteArrayCapacity >= exactSingle.size)

        val offset = 17
        val buf = ByteArray(offset + exactSingle.size + 13) { 0x5A.toByte() }
        val written = single.encodeIntoByteArray(buf, offset)
        assertEquals(exactSingle.size, written)
        for (i in 0 until offset) {
            assertEquals(0x5A.toByte(), buf[i])
        }
        for (i in (offset + written) until buf.size) {
            assertEquals(0x5A.toByte(), buf[i])
        }
        assertContentEquals(exactSingle, buf.copyOfRange(offset, offset + written))

        val decodedSingle = Histogram.decodeFromByteArray(buf, offset = offset, length = written)
        val decodedAtomic = AtomicHistogram.decodeFromByteArray(buf, offset = offset, length = written)
        assertEquals(single, decodedSingle)
        assertEquals<HistogramCoreAlg>(single, decodedAtomic)
        assertEquals(atomic, decodedAtomic)
    }

    @Test
    fun testMinBarForHighestTrackableValueExpandsRange() {
        val source = Histogram(1L, 1_000L, 3)
        source.recordValue(42L, 5L)
        val encoded = source.encodeToByteArray()

        val expanded = Histogram.decodeFromByteArray(encoded, minBarForHighestTrackableValue = 1_000_000L)
        assertEquals(1_000_000L, expanded.highestTrackableValue)
        assertEquals(5L, expanded.totalCount)
        assertEquals(5L, expanded.countAtValue(42L))
        expanded.recordValue(500_000L)
        assertEquals(6L, expanded.totalCount)

        val kept = Histogram.decodeFromByteArray(encoded, minBarForHighestTrackableValue = 100L)
        assertEquals(1_000L, kept.highestTrackableValue)
    }

    @Test
    fun testSubUnitZeroBucketPreservesMinNonZeroAfterRoundTrip() {
        val source = Histogram(1_000L, 1_000_000L, 3)
        source.recordValue(0L, 3L)

        val encoded = source.encodeToByteArray()
        val decodedSingle = Histogram.decodeFromByteArray(encoded)
        val decodedAtomic = AtomicHistogram.decodeFromByteArray(encoded)

        for (decoded in listOf<HistogramCoreAlg>(decodedSingle, decodedAtomic)) {
            assertEquals(3L, decoded.totalCount)
            assertEquals(511L, decoded.maxValue)
            assertEquals(Long.MAX_VALUE, decoded.minNonZeroValue)
            assertEquals(source, decoded)
        }
        assertEquals(0L, decodedSingle.minValue)
        assertEquals(0L, decodedAtomic.minValue)
    }

    @Test
    fun testNonZeroNormalizingIndexOffsetInHeaderIsAccepted() {
        val source = Histogram(1L, 100_000L, 3)
        source.recordValue(123L, 4L)
        source.recordValue(9_999L, 2L)

        for (fakeOffset in listOf(1, 42)) {
            val mutated = source.encodeToByteArray()
            putIntBE(mutated, 8, fakeOffset)
            val decoded = Histogram.decodeFromByteArray(mutated)
            assertEquals(source, decoded, "normalizingIndexOffset=$fakeOffset")
        }
    }

    @Test
    fun testMalformedAndMaliciousPayloadsAreRejected() {
        val valid = Histogram(1L, 1_000L, 2).apply { recordValue(10L, 2L) }.encodeToByteArray()

        // Invalid slice bounds
        assertFailsWith<IllegalArgumentException> { Histogram.decodeFromByteArray(valid, offset = -1) }
        assertFailsWith<IllegalArgumentException> { Histogram.decodeFromByteArray(valid, offset = 0, length = -1) }
        assertFailsWith<IllegalArgumentException> {
            Histogram.decodeFromByteArray(valid, offset = Int.MAX_VALUE, length = 10)
        }
        assertFailsWith<IllegalArgumentException> {
            Histogram.decodeFromByteArray(valid, offset = 0, length = valid.size + 1)
        }
        assertFailsWith<IllegalArgumentException> {
            Histogram.decodeFromByteArray(valid, minBarForHighestTrackableValue = -1L)
        }

        // Header shorter than 40 bytes
        assertFailsWith<IllegalArgumentException> { Histogram.decodeFromByteArray(ByteArray(39)) }

        // Unsupported / invalid cookies
        for (badCookie in listOf(0x1c849314, 0x1c849308, 0x1c849301, 0x12345678)) {
            val mutated = valid.copyOf()
            putIntBE(mutated, 0, badCookie)
            assertFailsWith<IllegalArgumentException>("cookie=$badCookie") {
                Histogram.decodeFromByteArray(mutated)
            }
        }

        // Invalid payload length
        run {
            val negLen = valid.copyOf()
            putIntBE(negLen, 4, -1)
            assertFailsWith<IllegalArgumentException> { Histogram.decodeFromByteArray(negLen) }

            val tooLong = valid.copyOf()
            putIntBE(tooLong, 4, (tooLong.size - 40) + 1)
            assertFailsWith<IllegalArgumentException> { Histogram.decodeFromByteArray(tooLong) }
        }

        // Unsupported conversionRatio
        for (badRatio in listOf(2.0, Double.NaN)) {
            val mutated = valid.copyOf()
            putLongBE(mutated, 32, badRatio.toRawBits())
            assertFailsWith<IllegalArgumentException>("ratio=$badRatio") {
                Histogram.decodeFromByteArray(mutated)
            }
        }

        fun withPayload(payload: ByteArray): ByteArray {
            val out = ByteArray(40 + payload.size)
            valid.copyInto(out, startIndex = 0, endIndex = 40)
            putIntBE(out, 4, payload.size)
            payload.copyInto(out, destinationOffset = 40)
            return out
        }

        // Malicious count == Long.MIN_VALUE (9 * 0xFF)
        assertFailsWith<IllegalArgumentException> {
            Histogram.decodeFromByteArray(withPayload(ByteArray(9) { 0xFF.toByte() }))
        }

        // Zero-run exceeding countsArrayLength
        run {
            val tooManyZeros = Histogram(1L, 1_000L, 2).countsArrayLength + 1
            val payload = ByteArray(ZigZagEncoding.encodedLength(-tooManyZeros.toLong()))
            ZigZagEncoding.putLong(payload, 0, -tooManyZeros.toLong())
            assertFailsWith<IllegalArgumentException> {
                Histogram.decodeFromByteArray(withPayload(payload))
            }
        }

        // Positive counts exceeding countsArrayLength
        run {
            val len = Histogram(1L, 1_000L, 2).countsArrayLength + 1
            val payload = ByteArray(len) { 0x02 } // each byte encodes count = 1
            assertFailsWith<IllegalArgumentException> {
                Histogram.decodeFromByteArray(withPayload(payload))
            }
        }

        // Truncated ZigZag payload inside declared payload length
        assertFailsWith<IllegalArgumentException> {
            Histogram.decodeFromByteArray(withPayload(byteArrayOf(0x80.toByte())))
        }

        // totalCount overflow (two slots each containing Long.MAX_VALUE)
        run {
            val lenPer = ZigZagEncoding.encodedLength(Long.MAX_VALUE)
            val payload = ByteArray(lenPer * 2)
            val mid = ZigZagEncoding.putLong(payload, 0, Long.MAX_VALUE)
            ZigZagEncoding.putLong(payload, mid, Long.MAX_VALUE)
            assertFailsWith<IllegalArgumentException> {
                Histogram.decodeFromByteArray(withPayload(payload))
            }
        }

        // encodeIntoByteArray validation
        val h = Histogram(1L, 1_000L, 2).apply { recordValue(10L) }
        assertFailsWith<IllegalArgumentException> { h.encodeIntoByteArray(ByteArray(128), offset = -1) }
        assertFailsWith<IllegalArgumentException> { h.encodeIntoByteArray(ByteArray(128), offset = 129) }
        assertFailsWith<IllegalArgumentException> { h.encodeIntoByteArray(ByteArray(39)) }
        assertFailsWith<IllegalArgumentException> { h.encodeIntoByteArray(ByteArray(40)) }
    }
}
