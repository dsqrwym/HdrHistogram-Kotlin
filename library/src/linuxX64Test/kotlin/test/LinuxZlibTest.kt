package test

import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.PureKotlinZlib
import io.github.dsqrwym.hdrhistogram.isNativeLinuxZlibLoaded
import io.github.dsqrwym.hdrhistogram.zlibCompress
import io.github.dsqrwym.hdrhistogram.zlibDecompress
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class LinuxZlibTest {

    @Test
    fun testNativeAndPureKotlinZlibCrossCompatibility() {
        // Record whether dynamic libz was detected on host (both true and false are valid depending on container)
        val hasNative = isNativeLinuxZlibLoaded
        val inputs = listOf(
            byteArrayOf(),
            "HdrHistogram-linux-x64-$hasNative".encodeToByteArray(),
            ByteArray(80_000) { (it % 29).toByte() },
            Random(2026).nextBytes(70_000),
        )

        for (payload in inputs) {
            for (level in intArrayOf(-1, 0, 1, 6, 9)) {
                val nativeOrActualZ = zlibCompress(payload, level)
                val pureZ = PureKotlinZlib.compress(payload, level)

                // Both must decode each other's output identically
                assertContentEquals(payload, PureKotlinZlib.decompress(nativeOrActualZ, 0, nativeOrActualZ.size, 200_000))
                assertContentEquals(payload, zlibDecompress(pureZ, 0, pureZ.size, 200_000))
            }
        }

        val h = Histogram(1L, 1_000_000L, 3).apply {
            for (v in 1..200) recordValue(v * 33L, (v % 7 + 1).toLong())
        }
        val b64 = h.encodeToCompressedBase64()
        assertEquals(h, Histogram.decodeFromCompressedBase64(b64))
    }
}
