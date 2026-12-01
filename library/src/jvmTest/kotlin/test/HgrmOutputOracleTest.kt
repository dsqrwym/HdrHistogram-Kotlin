package test

import io.github.dsqrwym.hdrhistogram.Histogram
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class HgrmOutputOracleTest {

    private fun officialHgrm(
        histogram: org.HdrHistogram.Histogram,
        ticks: Int = 5,
        scale: Double = 1.0,
        csv: Boolean = false,
    ): String {
        val baos = ByteArrayOutputStream()
        PrintStream(baos, true, Charsets.UTF_8).use { ps ->
            histogram.outputPercentileDistribution(ps, ticks, scale, csv)
        }
        return baos.toString(Charsets.UTF_8).replace("\r\n", "\n")
    }

    @Test
    fun plainTextMatchesOfficialByteForByte() {
        val kt = Histogram(1L, 10_000_000L, 3)
        val java = org.HdrHistogram.Histogram(1L, 10_000_000L, 3)
        val rng = Random(42)
        repeat(5_000) {
            val v = rng.nextLong(1L, 10_000_000L)
            kt.recordValue(v)
            java.recordValue(v)
        }

        for (ticks in listOf(1, 5)) {
            for (scale in listOf(1.0, 1_000.0, 1_000_000.0)) {
                assertEquals(
                    officialHgrm(java, ticks = ticks, scale = scale, csv = false),
                    kt.outputPercentileDistribution(ticks, scale, false),
                    "Mismatch for plain text ticks=$ticks, scale=$scale",
                )
            }
        }
    }

    @Test
    fun csvMatchesOfficialByteForByte() {
        val kt = Histogram(1L, 10_000_000L, 3)
        val java = org.HdrHistogram.Histogram(1L, 10_000_000L, 3)
        val rng = Random(1337)
        repeat(5_000) {
            val v = rng.nextLong(1L, 10_000_000L)
            kt.recordValue(v)
            java.recordValue(v)
        }

        for (ticks in listOf(1, 5)) {
            for (scale in listOf(1.0, 1_000.0)) {
                assertEquals(
                    officialHgrm(java, ticks = ticks, scale = scale, csv = true),
                    kt.outputPercentileDistribution(ticks, scale, true),
                    "Mismatch for csv ticks=$ticks, scale=$scale",
                )
            }
        }
    }

    @Test
    fun allSignificantDigitsZeroToFiveMatchOfficial() {
        for (digits in 0..5) {
            val kt = Histogram(1L, 1_000_000L, digits)
            val java = org.HdrHistogram.Histogram(1L, 1_000_000L, digits)
            val rng = Random(100 + digits)
            repeat(500) {
                val v = rng.nextLong(1L, 1_000_000L)
                kt.recordValue(v)
                java.recordValue(v)
            }

            for (csv in listOf(false, true)) {
                assertEquals(
                    officialHgrm(java, ticks = 5, scale = 1_000.0, csv = csv),
                    kt.outputPercentileDistribution(5, 1_000.0, csv),
                    "Mismatch for digits=$digits, csv=$csv",
                )
            }
        }
    }

    @Test
    fun emptyAndSingleSampleMatchOfficial() {
        val emptyKt = Histogram(1L, 100_000L, 2)
        val emptyJava = org.HdrHistogram.Histogram(1L, 100_000L, 2)
        for (csv in listOf(false, true)) {
            assertEquals(
                officialHgrm(emptyJava, csv = csv),
                emptyKt.outputPercentileDistribution(useCsvFormat = csv),
            )
        }

        val singleKt = Histogram(1L, 100_000L, 2)
        val singleJava = org.HdrHistogram.Histogram(1L, 100_000L, 2)
        singleKt.recordValue(42L)
        singleJava.recordValue(42L)
        for (csv in listOf(false, true)) {
            assertEquals(
                officialHgrm(singleJava, csv = csv),
                singleKt.outputPercentileDistribution(useCsvFormat = csv),
            )
        }
    }

    @Test
    fun coarseLowestDiscernibleValueMatchesOfficial() {
        val kt = Histogram(1_000L, 10_000_000L, 3)
        val java = org.HdrHistogram.Histogram(1_000L, 10_000_000L, 3)
        val rng = Random(999)
        repeat(1_000) {
            val v = rng.nextLong(1_000L, 10_000_000L)
            kt.recordValue(v)
            java.recordValue(v)
        }

        for (csv in listOf(false, true)) {
            assertEquals(
                officialHgrm(java, ticks = 5, scale = 1_000.0, csv = csv),
                kt.outputPercentileDistribution(5, 1_000.0, csv),
            )
        }
    }

    @Test
    fun largeNanosecondValuesMatchOfficialWithoutOverflow() {
        val kt = Histogram(1L, 3_600_000_000_000L, 5)
        val java = org.HdrHistogram.Histogram(1L, 3_600_000_000_000L, 5)
        kt.recordValue(1_000L)
        kt.recordValue(3_600_000_000_000L)
        java.recordValue(1_000L)
        java.recordValue(3_600_000_000_000L)

        for (scale in listOf(1.0, 1_000_000.0)) {
            for (csv in listOf(false, true)) {
                assertEquals(
                    officialHgrm(java, ticks = 5, scale = scale, csv = csv),
                    kt.outputPercentileDistribution(5, scale, csv),
                    "Mismatch for large nanosecond values scale=$scale, csv=$csv",
                )
            }
        }
    }

    @Test
    fun halfwayRoundingCasesMatchOfficialByteForByte() {
        data class Case(val value: Long, val digits: Int, val scale: Double)

        val cases = listOf(
            Case(105L, 2, 1_000.0),
            Case(99L, 2, 10_000.0),
            Case(5L, 2, 1_000.0),
            Case(4L, 2, 1_000.0),
            Case(995L, 3, 10_000.0),
            Case(1L, 0, 0.4),
            Case(7L, 0, 2.0),
        )

        for (case in cases) {
            val kt = Histogram(1L, 1_000_000L, case.digits)
            val java = org.HdrHistogram.Histogram(1L, 1_000_000L, case.digits)
            kt.recordValue(case.value)
            java.recordValue(case.value)

            for (csv in listOf(false, true)) {
                assertEquals(
                    officialHgrm(java, ticks = 1, scale = case.scale, csv = csv),
                    kt.outputPercentileDistribution(1, case.scale, csv),
                    "Mismatch for case=$case, csv=$csv",
                )
            }
        }
    }
}
