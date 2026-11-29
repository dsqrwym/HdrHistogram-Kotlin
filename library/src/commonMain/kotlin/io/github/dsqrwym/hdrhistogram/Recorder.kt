package io.github.dsqrwym.hdrhistogram

/**
 * A concurrent recorder that provides stable interval [Histogram] snapshots from live recorded
 * data without interrupting or stalling active recording of values.
 *
 * Each interval histogram provided contains all value counts accumulated since the previous
 * interval histogram was taken. This pattern is commonly used for logging interval histogram
 * information while recording is ongoing.
 *
 * [Recorder] supports concurrent [recordValue] calls. Recording calls are wait-free on
 * architectures that support atomic increment operations (e.g., JVM, Native), and use a simple
 * single-buffer approach on single-threaded platforms (JS, WasmJS).
 *
 * **Usage pattern / 使用模式:**
 * ```kotlin
 * val recorder = Recorder(highestTrackableValue = 3_600_000_000L)
 * var intervalHistogram: Histogram? = null
 *
 * // In recording threads / 在记录线程中：
 * recorder.recordValue(latencyValue)
 *
 * // Periodically in reporting thread / 在报告线程中定期调用：
 * intervalHistogram = recorder.getIntervalHistogram(intervalHistogram)
 * println("p99 = ${intervalHistogram.valueAtPercentile(99.0)}")
 * ```
 *
 * 一个支持并发的记录器，可在不中断或阻塞活跃值记录的情况下，提供稳定的区间 [Histogram] 快照。
 *
 * 每个提供的区间直方图包含自上次获取区间直方图以来累积的所有值计数。
 * 此模式通常用于在持续记录时记录区间直方图信息。
 *
 * [Recorder] 支持并发 [recordValue] 调用。在支持原子递增操作的架构上（如 JVM、Native），
 * 记录调用是无等待的；在单线程平台（JS、WasmJS）上使用简单的单缓冲方案。
 *
 * @param lowestDiscernibleValue The lowest value that can be discerned (distinguished from 0).
 *     Must be >= 1. Defaults to 1000 (1 microsecond when tracking nanoseconds).
 *     可辨识的最低值（与 0 可区分的最小值）。必须 >= 1。默认为 1000（追踪纳秒时即 1 微秒）。
 * @param highestTrackableValue The highest value to be tracked. Must be >= (2 * lowestDiscernibleValue).
 *     可追踪的最高值。必须 >= (2 * lowestDiscernibleValue)。
 * @param numberOfSignificantValueDigits Specifies the precision (0-5). Defaults to 3.
 *     指定精度（0-5）。默认为 3。
 *
 * @see Histogram
 * @see AtomicHistogram
 */
expect class Recorder(
    lowestDiscernibleValue: Long = 1_000,
    highestTrackableValue: Long,
    numberOfSignificantValueDigits: Int = 3
) {
    /**
     * The lowest value that can be discerned (distinguished from 0) by this recorder.
     *
     * 此记录器可辨识的最低值（与 0 可区分的最小值）
     */
    val lowestDiscernibleValue: Long

    /**
     * The highest value configured to be tracked by this recorder.
     *
     * 此记录器配置的可追踪最高值
     */
    val highestTrackableValue: Long

    /**
     * The number of significant decimal digits maintained by this recorder (0-5)
     *
     * 此记录器保持的有效十进制位数精度（0-5）
     */
    val numberOfSignificantValueDigits: Int

    /**
     * Record a value in the recorder.
     *
     * This method is thread-safe on concurrent platforms (JVM, Native).
     *
     * 在记录器中记录一个值。
     *
     * 此方法在并发平台（JVM、Native）上是线程安全的。
     *
     * @param value The value to record. Must be >= 0 and <= highestRecordableValue.
     *              要记录的值。必须 >= 0 且 <= highestRecordableValue。
     * @param count The number of occurrences to record. Must be > 0. Defaults to 1.
     *              要记录的出现次数。必须 > 0。默认为 1。
     */
    fun recordValue(value: Long, count: Long = 1L)

    /**
     * Record a value in the recorder, correcting for coordinated omission.
     *
     * The value and all its implied correction values are recorded into the same interval
     * histogram; the whole correction runs inside a single writer critical section, so a sample
     * can never be split across two intervals. On platforms that block (e.g. a long pause on
     * the reading side), a large correction set will delay the phase flip accordingly.
     *
     * 在记录器中记录一个值，并校正协调遗漏。
     *
     * 原值与所有补点值会写入同一个区间直方图；整个补点过程在一次写者临界区内完成，
     * 因此一个样本不可能被拆分到两个区间。在读取侧发生较长暂停的平台（例如长 GC）上，
     * 较大的补点集合会相应推迟相位翻转。
     *
     * @param value The value to record. Must be >= 0 and <= highestRecordableValue
     *        (the top of the last counts bucket, usually slightly above highestTrackableValue).
     *              要记录的值。必须 >= 0 且 <= highestRecordableValue（最后一个计数桶的上界，通常略大于 highestTrackableValue）。
     * @param expectedIntervalBetweenValueSamples The expected interval between samples.
     *        Values <= 0 disable the correction, so only [value] is recorded.
     *        两次采样之间的期望间隔。<= 0 时不做校正，只记录 [value]。
     */
    fun recordValueWithExpectedInterval(value: Long, expectedIntervalBetweenValueSamples: Long)

    /**
     * Get a new interval histogram that contains all values recorded since the last call
     * to this method, and reset the recording for the next interval.
     *
     * The caller may optionally pass a previously returned [Histogram] via [histogramToRecycle]
     * to avoid repeated allocation. The recycled histogram must match this recorder's
     * configuration ([lowestDiscernibleValue], [highestTrackableValue],
     * [numberOfSignificantValueDigits]); otherwise an [IllegalArgumentException] is thrown
     * before the current interval is flipped or [histogramToRecycle] is modified.
     *
     * 获取包含自上次调用此方法以来记录的所有值的新区间直方图，并为下一个区间重置记录。
     *
     * 调用者可选择通过 [histogramToRecycle] 传入之前返回的 [Histogram] 以避免重复分配。
     * 回收的直方图必须与本记录器的配置（[lowestDiscernibleValue]、[highestTrackableValue]、
     * [numberOfSignificantValueDigits]）完全一致；否则会在翻转当前区间或修改 [histogramToRecycle]
     * 之前抛出 [IllegalArgumentException]。
     *
     * @param histogramToRecycle A previously returned histogram with identical configuration to recycle (optional).
     *                           要回收的、配置完全一致的先前直方图（可选）。
     * @return A histogram containing the value counts accumulated since the last interval.
     *         包含自上次区间以来累积值计数的直方图。
     * @throws IllegalArgumentException if [histogramToRecycle] does not match this recorder's configuration.
     *                                  如果 [histogramToRecycle] 的配置与本记录器不一致则抛出异常。
     */
    fun getIntervalHistogram(histogramToRecycle: Histogram? = null): Histogram
}

/**
 * 校验用于复用的区间直方图是否与 Recorder 配置完全一致。
 *
 * 必须在 `target.reset()` 与相位翻转之前调用，确保配置不匹配时提供强异常安全保证：
 * 既不清空调用方传入的直方图，也不丢失或破坏 Recorder 当前活跃区间的数据。
 */
internal fun validateRecycleHistogram(
    histogram: Histogram,
    lowestDiscernibleValue: Long,
    highestTrackableValue: Long,
    numberOfSignificantValueDigits: Int
) {
    require(
        histogram.lowestDiscernibleValue == lowestDiscernibleValue &&
                histogram.highestTrackableValue == highestTrackableValue &&
                histogram.numberOfSignificantValueDigits == numberOfSignificantValueDigits
    ) {
        """
            histogramToRecycle configuration (${histogram.lowestDiscernibleValue}, ${histogram.highestTrackableValue}, ${histogram.numberOfSignificantValueDigits}) 
            does not match Recorder configuration ($lowestDiscernibleValue, $highestTrackableValue, $numberOfSignificantValueDigits)"
            """
    }
}