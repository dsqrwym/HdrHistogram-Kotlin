package io.github.dsqrwym.hdrhistogram

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@OptIn(ExperimentalAtomicApi::class)
actual class Recorder actual constructor(
    actual val lowestDiscernibleValue: Long,
    actual val highestTrackableValue: Long,
    actual val numberOfSignificantValueDigits: Int
) : SynchronizedObject() {
    private val phaser = WriterReaderPhaser()

    // 双缓冲内部储存
    private var activeHistogram =
        AtomicHistogram(lowestDiscernibleValue, highestTrackableValue, numberOfSignificantValueDigits)
    private var inactiveHistogram =
        AtomicHistogram(lowestDiscernibleValue, highestTrackableValue, numberOfSignificantValueDigits)

    private val activeRef = AtomicReference(activeHistogram)

    actual fun recordValue(value: Long, count: Long) {
        val ticket = phaser.writerCriticalSectionEnter()
        try {
            activeRef.load().recordValue(value, count)
        } finally {
            phaser.writeCriticalSectionExit(ticket)
        }
    }

    actual fun recordValueWithExpectedInterval(value: Long, expectedIntervalBetweenValueSamples: Long) {
        val ticket = phaser.writerCriticalSectionEnter()
        try {
            activeRef.load().recordValueWithExpectedInterval(value, expectedIntervalBetweenValueSamples)
        } finally {
            phaser.writeCriticalSectionExit(ticket)
        }
    }

    actual fun getIntervalHistogram(histogramToRecycle: Histogram?): Histogram = synchronized(this) {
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

        // 互换活跃桶引用
        val temp = inactiveHistogram
        inactiveHistogram = activeHistogram
        activeHistogram = temp

        // 将新的桶暴露给写者
        activeRef.store(activeHistogram)

        // 相位翻转，等待旧桶写入结束
        phaser.flipPhase()

        try {
            target.add(inactiveHistogram)
        } finally {
            inactiveHistogram.reset()
        }
        return target
    }

}
