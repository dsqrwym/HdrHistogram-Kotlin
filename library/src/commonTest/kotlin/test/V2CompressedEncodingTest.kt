package test

import io.github.dsqrwym.hdrhistogram.AtomicHistogram
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.HistogramCoreAlg
import io.github.dsqrwym.hdrhistogram.readIntBE
import io.github.dsqrwym.hdrhistogram.zlibCompress
import io.github.dsqrwym.hdrhistogram.zlibDecompress
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class V2CompressedEncodingTest {

    private fun putIntBE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value ushr 24).toByte()
        buf[offset + 1] = (value ushr 16).toByte()
        buf[offset + 2] = (value ushr 8).toByte()
        buf[offset + 3] = value.toByte()
    }

    @Test
    fun testCompressedAndBase64RoundTripForSingleAndAtomicHistograms() {
        val empty = Histogram(1L, 1_000_000L, 3)
        for (level in intArrayOf(-1, 0, 1, 6, 9)) {
            val encoded = empty.encodeToCompressedByteArray(level)
            assertEquals(0x1c849314, readIntBE(encoded, 0))
            assertEquals(encoded.size - 8, readIntBE(encoded, 4))
            assertEquals(empty, Histogram.decodeFromCompressedByteArray(encoded))
            assertEquals<HistogramCoreAlg>(empty, AtomicHistogram.decodeFromCompressedByteArray(encoded))

            val base64 = empty.encodeToCompressedBase64(level)
            assertEquals(empty, Histogram.decodeFromCompressedBase64(base64))
            assertEquals<HistogramCoreAlg>(empty, AtomicHistogram.decodeFromCompressedBase64(base64))
        }

        // Populated histogram should compress smaller than uncompressed V2
        val populated = Histogram(1_000L, 60_000_000_000L, 4).apply {
            recordValue(0L, 3L)
            for (i in 1..400) {
                recordValue(i * 1_000L + (i % 17) * 500L, (i % 19 + 1).toLong())
            }
            recordValue(45_000_000_000L, 2L)
        }

        val uncompressed = populated.encodeToByteArray()
        val compressed = populated.encodeToCompressedByteArray()
        assertTrue(
            compressed.size < uncompressed.size,
            "expected compressed (${compressed.size}) < uncompressed (${uncompressed.size})"
        )
        assertEquals(populated, Histogram.decodeFromCompressedByteArray(compressed))
        assertEquals<HistogramCoreAlg>(populated, AtomicHistogram.decodeFromCompressedByteArray(compressed))

        // AtomicHistogram -> compressed Base64 -> Histogram & AtomicHistogram
        val atomic = AtomicHistogram(1L, 10_000_000L, 3).apply {
            recordValue(1L, 7L)
            recordValue(12_345L, 42L)
            recordValue(9_876_543L, 3L)
        }
        val atomicBase64 = atomic.encodeToCompressedBase64()
        assertEquals<HistogramCoreAlg>(atomic, Histogram.decodeFromCompressedBase64(atomicBase64))
        assertEquals(atomic, AtomicHistogram.decodeFromCompressedBase64(atomicBase64))
    }

    @Test
    fun testEncodeIntoCompressedByteArrayWithOffsetAndMinBar() {
        val source = Histogram(1L, 50_000L, 3).apply {
            recordValue(10L, 4L)
            recordValue(25_000L, 9L)
        }
        val expected = source.encodeToCompressedByteArray()
        val offset = 11
        val target = ByteArray(offset + expected.size + 13) { 0x5A.toByte() }
        val written = source.encodeIntoCompressedByteArray(target, offset = offset)
        assertEquals(expected.size, written)
        assertEquals(0x5A.toByte(), target[offset - 1])
        assertEquals(0x5A.toByte(), target[offset + written])

        val decoded = Histogram.decodeFromCompressedByteArray(
            source = target,
            offset = offset,
            length = written,
            minBarForHighestTrackableValue = 5_000_000L,
        )
        assertEquals(source, decoded)
        assertTrue(decoded.highestTrackableValue >= 5_000_000L)
    }

    @Test
    fun testZlibEdgeCasesAndRlePatterns() {
        // Empty & 1-byte
        for (payload in listOf(byteArrayOf(), byteArrayOf(0x42))) {
            for (level in intArrayOf(-1, 0, 1, 6, 9)) {
                val z = zlibCompress(payload, level)
                assertContentEquals(payload, zlibDecompress(z, 0, z.size, maxOutputSize = 128))
            }
        }

        // Overlapping RLE patterns at distances 1, 2, 3, 7, 258, 32768
        for (dist in intArrayOf(1, 2, 3, 7, 258, 32768)) {
            val size = if (dist == 32768) 70_000 else 12_000
            val pattern = ByteArray(size) { i -> ((i % dist) * 37 + 13).toByte() }
            val compressed = zlibCompress(pattern, compressionLevel = 6)
            assertContentEquals(pattern, zlibDecompress(compressed, 0, compressed.size, maxOutputSize = size))
            assertFailsWith<IllegalArgumentException>("maxOutputSize = size - 1 should fail (dist=$dist)") {
                zlibDecompress(compressed, 0, compressed.size, maxOutputSize = size - 1)
            }
        }

        // Incompressible 64 KiB pseudo-random payload triggers stored block fallback / pass-through cleanly
        val rng = Random(20261203)
        val randomBytes = rng.nextBytes(65_536)
        for (level in intArrayOf(0, 6)) {
            val z = zlibCompress(randomBytes, level)
            assertContentEquals(randomBytes, zlibDecompress(z, 0, z.size, maxOutputSize = randomBytes.size))
        }

        // Trailing garbage bytes after a valid zlib stream (when length is exact or sliced)
        val sample = "HdrHistogram-Kotlin-zlib".encodeToByteArray()
        val zSample = zlibCompress(sample, 6)
        val withTrailing = ByteArray(10 + zSample.size + 10) { 0x7E }
        zSample.copyInto(withTrailing, destinationOffset = 10)
        assertContentEquals(sample, zlibDecompress(withTrailing, 10, zSample.size + 10, maxOutputSize = 1024))

        // maxOutputSize == 0: empty succeeds, non-empty fails
        val zEmpty = zlibCompress(byteArrayOf(), 6)
        assertContentEquals(byteArrayOf(), zlibDecompress(zEmpty, 0, zEmpty.size, maxOutputSize = 0))
        assertFailsWith<IllegalArgumentException> {
            zlibDecompress(zSample, 0, zSample.size, maxOutputSize = 0)
        }
    }

    @Test
    fun testRejectsMalformedZlibAndCompressedV2Payloads() {
        val sample = "HdrHistogram-malformed-check".encodeToByteArray()
        val validZ = zlibCompress(sample, 6)

        // Bad compression levels
        for (badLevel in intArrayOf(-2, 10, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException> { zlibCompress(sample, badLevel) }
            val h = Histogram(1L, 1_000L, 2)
            assertFailsWith<IllegalArgumentException> { h.encodeToCompressedByteArray(badLevel) }
            assertFailsWith<IllegalArgumentException> { h.encodeToCompressedBase64(badLevel) }
        }

        // Corrupted FCHECK (header byte 0)
        val badFcheck = validZ.copyOf().apply { this[0] = (this[0].toInt() xor 0x01).toByte() }
        assertFailsWith<IllegalArgumentException> { zlibDecompress(badFcheck, 0, badFcheck.size, 1024) }

        // Preset dictionary FDICT=1 (valid FCHECK for CM=8,CINFO=7,FDICT=1: 0x78 0xBB -> (0x78BB)%31 == 0)
        val fdictZlib = byteArrayOf(0x78, 0xBB.toByte(), 0x00, 0x00, 0x00, 0x01, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01)
        assertFailsWith<IllegalArgumentException> { zlibDecompress(fdictZlib, 0, fdictZlib.size, 1024) }

        // Corrupted Adler-32 trailer (last byte)
        val badAdler = validZ.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        assertFailsWith<IllegalArgumentException> { zlibDecompress(badAdler, 0, badAdler.size, 1024) }

        // Truncated streams (including missing Adler-32 trailer)
        for (cut in 0 until validZ.size) {
            assertFailsWith<IllegalArgumentException>("cut=$cut") {
                zlibDecompress(validZ, 0, cut, 1024)
            }
        }

        // Compressed V2 container validation
        val hist = Histogram(1L, 1_000L, 2).apply { recordValue(15L, 3L) }
        val encoded = hist.encodeToCompressedByteArray()

        assertFailsWith<IllegalArgumentException> { Histogram.decodeFromCompressedByteArray(ByteArray(7)) }

        // Uncompressed V2 cookie 0x1c849313 must be rejected by compressed decoder
        for (badCookie in listOf(0x1c849313, 0x1c849303, 0x12345678)) {
            val mutated = encoded.copyOf()
            putIntBE(mutated, 0, badCookie)
            assertFailsWith<IllegalArgumentException> { Histogram.decodeFromCompressedByteArray(mutated) }
        }

        // Bad compressed length
        run {
            val negLen = encoded.copyOf()
            putIntBE(negLen, 4, -1)
            assertFailsWith<IllegalArgumentException> { Histogram.decodeFromCompressedByteArray(negLen) }

            val tooLong = encoded.copyOf()
            putIntBE(tooLong, 4, (encoded.size - 8) + 1)
            assertFailsWith<IllegalArgumentException> { Histogram.decodeFromCompressedByteArray(tooLong) }
        }

        // Invalid target buffer for encodeIntoCompressedByteArray
        assertFailsWith<IllegalArgumentException> { hist.encodeIntoCompressedByteArray(ByteArray(8), offset = 0) }
        assertFailsWith<IllegalArgumentException> { hist.encodeIntoCompressedByteArray(ByteArray(128), offset = -1) }
        assertFailsWith<IllegalArgumentException> { hist.encodeIntoCompressedByteArray(ByteArray(128), offset = 129) }

        // Invalid Base64
        assertFailsWith<IllegalArgumentException> { Histogram.decodeFromCompressedBase64("not!valid!base64!!!") }
        assertFailsWith<IllegalArgumentException> { AtomicHistogram.decodeFromCompressedBase64("AAAA") }

        // Silence unused import warning if HistogramCoreAlg isn't referenced directly
        val base: HistogramCoreAlg = hist
        assertEquals(hist, Histogram.decodeFromCompressedBase64(base.encodeToCompressedBase64()))
    }
}
