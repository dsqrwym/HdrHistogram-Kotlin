package io.github.dsqrwym.hdrhistogram

actual class Recorder actual constructor(
    actual val lowestDiscernibleValue: Long,
    actual val highestTrackableValue: Long,
    actual val numberOfSignificantValueDigits: Int
) {
    private var activeHistogram =
        Histogram(lowestDiscernibleValue, highestTrackableValue, numberOfSignificantValueDigits)
    private var inactiveHistogram =
        Histogram(lowestDiscernibleValue, highestTrackableValue, numberOfSignificantValueDigits)

    actual fun recordValue(value: Long, count: Long) {
        activeHistogram.recordValue(value, count)
    }

    actual fun recordValueWithExpectedInterval(
        value: Long,
        expectedIntervalBetweenValueSamples: Long
    ) {
        activeHistogram.recordValueWithExpectedInterval(value, expectedIntervalBetweenValueSamples)
    }

    actual fun getIntervalHistogram(histogramToRecycle: Histogram?): Histogram {
        histogramToRecycle?.let {
            validateRecycleHistogram(
                it,
                lowestDiscernibleValue,
                highestTrackableValue,
                numberOfSignificantValueDigits
            )
        }

        val target = histogramToRecycle ?: Histogram(
            lowestDiscernibleValue,
            highestTrackableValue,
            numberOfSignificantValueDigits
        )
        target.reset()

        val temp = inactiveHistogram
        inactiveHistogram = activeHistogram
        activeHistogram = temp

        try {
            target.add(inactiveHistogram)
        }
        finally {
            inactiveHistogram.reset()
        }

        return target
    }
}
