package io.github.dsqrwym.hdrhistogram

/**
 * HdrHistogram V2 无压缩二进制编解码器（40 字节大端序头部 + TLZE / ZigZag-LEB128-64b9B 载荷）
 *
 * 移植自 HdrHistogram 官方 Java 实现 `org.HdrHistogram.AbstractHistogram`（作者：Gil Tene，CC0 1.0 Public Domain）：
 * - 原版源码：https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L1924-L1963
 *
 * ```java
 * private static final int ENCODING_HEADER_SIZE = 40;
 * private static final int V2EncodingCookieBase = 0x1c849303;
 * private static final int V2CompressedEncodingCookieBase = 0x1c849304;
 * private static final int V2maxWordSizeInBytes = 9; // LEB128-64b9B + ZigZag require up to 9 bytes per word
 *
 * private int getEncodingCookie() {
 *     return encodingCookieBase | 0x10; // LSBit of wordSize byte indicates TLZE Encoding
 * }
 *
 * private static int getCookieBase(final int cookie) {
 *     return (cookie & ~0xf0);
 * }
 * ```
 */
internal const val V2_HEADER_SIZE: Int = 40
private const val V2_MAX_WORD_SIZE_IN_BYTES: Int = 9

internal const val V2_ENCODING_COOKIE_BASE: Int = 0x1c849303
internal const val V2_COMPRESSED_ENCODING_COOKIE_BASE: Int = 0x1c849304
private const val V2_ENCODING_COOKIE: Int = V2_ENCODING_COOKIE_BASE or 0x10 // 0x1c849313

internal fun getCookieBase(cookie: Int): Int = cookie and 0xF0.inv()

/**
 * 计算 V2 无压缩编码的最坏缓冲容量（字节）。
 *
 * 原版 Java 源码（https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L1920-L1933）：
 * ```java
 * public int getNeededByteBufferCapacity() {
 *     return getNeededByteBufferCapacity(countsArrayLength);
 * }
 *
 * int getNeededByteBufferCapacity(final int relevantLength) {
 *     return getNeededPayloadByteBufferCapacity(relevantLength) + ENCODING_HEADER_SIZE;
 * }
 *
 * int getNeededPayloadByteBufferCapacity(final int relevantLength) {
 *     return (relevantLength * V2maxWordSizeInBytes);
 * }
 * ```
 */
internal fun neededV2Capacity(relevantLength: Int): Int = relevantLength * V2_MAX_WORD_SIZE_IN_BYTES + V2_HEADER_SIZE

/**
 * 将 [histogram] 按官方 V2 无压缩二进制格式（40 字节大端头 + TLZE/ZigZag-LEB128-64b9B 载荷）
 * 写入 [target] 从 [offset] 开始的位置，返回实际写入的总字节数。
 *
 * 原版 Java 源码（https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L1979-L2001）：
 * ```java
 * synchronized public int encodeIntoByteBuffer(final ByteBuffer buffer) {
 *     final long maxValue = getMaxValue();
 *     final int relevantLength = countsArrayIndex(maxValue) + 1;
 *     if (buffer.capacity() < getNeededByteBufferCapacity(relevantLength)) {
 *         throw new ArrayIndexOutOfBoundsException("buffer does not have capacity for " +
 *                 getNeededByteBufferCapacity(relevantLength) + " bytes");
 *     }
 *     int initialPosition = buffer.position();
 *     buffer.putInt(getEncodingCookie());
 *     buffer.putInt(0); // Placeholder for payload length in bytes.
 *     buffer.putInt(getNormalizingIndexOffset());
 *     buffer.putInt(numberOfSignificantValueDigits);
 *     buffer.putLong(lowestDiscernibleValue);
 *     buffer.putLong(highestTrackableValue);
 *     buffer.putDouble(getIntegerToDoubleValueConversionRatio());
 *
 *     int payloadStartPosition = buffer.position();
 *     fillBufferFromCountsArray(buffer);
 *     buffer.putInt(initialPosition + 4, buffer.position() - payloadStartPosition); // Record the payload length
 *
 *     return buffer.position() - initialPosition;
 * }
 * ```
 */
internal fun encodeV2IntoByteArray(histogram: HistogramCoreAlg, target: ByteArray, offset: Int): Int {
    require(offset in 0..target.size) {
        "Offset $offset is out of bounds for target array of size ${target.size}"
    }
    require(target.size - offset >= V2_HEADER_SIZE) {
        "Target buffer too small for V2 header: need at least $V2_HEADER_SIZE bytes, available=${target.size - offset}"
    }

    val countsLimit = histogram.countsArrayIndex(histogram.maxValue) + 1
    writeV2Header(histogram, target, offset, payloadLength = 0)

    val payloadStart = offset + V2_HEADER_SIZE
    val payloadEnd = writeV2CountsPayload(histogram, countsLimit, target, payloadStart)
    val payloadLength = payloadEnd - payloadStart
    // 回填载荷字节长度（offset + 4）
    writeIntBE(target, offset + 4, payloadLength)

    return V2_HEADER_SIZE + payloadLength
}

/**
 * 将 [histogram] 编码为精确大小的 V2 无压缩 [ByteArray]。
 *
 * 先零分配预扫一次精确载荷长度，再一次性分配确切大小的 [ByteArray]，
 * 避免高精度（如 `digits = 5`）稀疏直方图浪费数十 MB 的最坏容量临时缓冲。
 *
 * 头部与载荷二进制格式与 Java `encodeIntoByteBuffer` 完全一致：
 * https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L1979-L2001
 */
internal fun encodeV2ToByteArray(histogram: HistogramCoreAlg): ByteArray {
    val countsLimit = histogram.countsArrayIndex(histogram.maxValue) + 1
    val payloadLength = computeV2PayloadLength(histogram, countsLimit)
    val result = ByteArray(V2_HEADER_SIZE + payloadLength)

    writeV2Header(histogram, result, offset = 0, payloadLength = payloadLength)
    val payloadEnd = writeV2CountsPayload(histogram, countsLimit, result, payloadStart = V2_HEADER_SIZE)
    check(payloadEnd == result.size) {
        "Histogram was modified during encoding (expected ${result.size} bytes, wrote $payloadEnd)"
    }
    return result
}

/**
 * 从 [source] 的 `[offset, offset + length)` 切片解码官方 V2 无压缩二进制直方图。
 *
 * 逻辑对应原版 Java 以下三个方法（跨度较长，请直接对照原版源码行号）：
 * - 头部解析与直方图构造 `decodeFromByteBuffer`：
 *   https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L2082-L2174
 * - 载荷解码与 TLZE 展开 `fillCountsArrayFromSourceBuffer`：
 *   https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L2176-L2225
 * - 总计数与极值重建 `establishInternalTackingValues`：
 *   https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L2342-L2365
 */
internal inline fun <T : HistogramCoreAlg> decodeV2FromByteArray(
    source: ByteArray,
    offset: Int,
    length: Int,
    minBarForHighestTrackableValue: Long,
    createHistogram: (lowest: Long, highest: Long, digits: Int) -> T,
): T {
    require(offset >= 0 && length >= 0 && offset <= source.size - length) {
        "Invalid slice: offset=$offset, length=$length, source.size=${source.size}"
    }
    require(minBarForHighestTrackableValue >= 0L) {
        "minBarForHighestTrackableValue must be >= 0, was $minBarForHighestTrackableValue"
    }
    require(length >= V2_HEADER_SIZE) {
        "Source buffer too short for V2 histogram header: expected at least $V2_HEADER_SIZE bytes, was $length"
    }

    val cookie = readIntBE(source, offset)
    val cookieBase = getCookieBase(cookie)
    if (cookieBase == V2_COMPRESSED_ENCODING_COOKIE_BASE) {
        throw IllegalArgumentException(
            "Compressed V2 histogram format is not supported by decodeFromByteArray (cookie=0x${
                cookie.toUInt().toString(16)
            })"
        )
    }
    require(cookieBase == V2_ENCODING_COOKIE_BASE) {
        "Invalid or unsupported histogram encoding cookie: 0x${cookie.toUInt().toString(16)}"
    }

    val payloadLengthInBytes = readIntBE(source, offset + 4)
    val availablePayloadBytes = length - V2_HEADER_SIZE
    require(payloadLengthInBytes in 0..availablePayloadBytes) {
        "Invalid V2 payload length: $payloadLengthInBytes (available: $availablePayloadBytes bytes)"
    }

    // offset + 8 处为 normalizingIndexOffset：V2 载荷始终按逻辑桶序写出，
    // 忽略该字段即可无缝解码 Java shift 后的直方图以及早期 hdrhistogram-go <= 1.2.0 产出的数据。
    val digits = readIntBE(source, offset + 12)
    val lowestDiscernibleValue = readLongBE(source, offset + 16)
    val encodedHighestTrackableValue = readLongBE(source, offset + 24)
    val conversionRatio = Double.fromBits(readLongBE(source, offset + 32))

    require(conversionRatio == 1.0) {
        "Unsupported integerToDoubleValueConversionRatio: $conversionRatio (only 1.0 is supported)"
    }

    val highestTrackableValue = maxOf(encodedHighestTrackableValue, minBarForHighestTrackableValue)
    val histogram = createHistogram(lowestDiscernibleValue, highestTrackableValue, digits)

    val payloadStart = offset + V2_HEADER_SIZE
    val payloadEnd = payloadStart + payloadLengthInBytes
    val countsArrayLength = histogram.countsArrayLength

    var pos = payloadStart
    var dstIndex = 0
    var observedTotalCount = 0L
    var maxIndex = -1
    var minNonZeroIndex = -1

    while (pos < payloadEnd) {
        var count = 0L
        ZigZagEncoding.getLong(source, pos, payloadEnd) { value, nextPos ->
            count = value
            pos = nextPos
        }

        if (count < 0L) {
            // 先排除 Long.MIN_VALUE（-Long.MIN_VALUE 会溢出回自身）以及超过 Int.MAX_VALUE 的跳零长度
            if (count < -Int.MAX_VALUE.toLong()) {
                throw IllegalArgumentException(
                    "Encoded zero run length exceeds Int.MAX_VALUE: $count"
                )
            }
            val zerosCount = (-count).toInt()
            if (zerosCount > countsArrayLength - dstIndex) {
                throw IllegalArgumentException(
                    "Encoded zero run ($zerosCount) exceeds histogram counts array length ($countsArrayLength) at index $dstIndex"
                )
            }
            dstIndex += zerosCount
        } else {
            if (dstIndex >= countsArrayLength) {
                throw IllegalArgumentException(
                    "Decoded counts exceed histogram counts array length ($countsArrayLength)"
                )
            }
            if (count > 0L) {
                if (observedTotalCount > Long.MAX_VALUE - count) {
                    throw IllegalArgumentException("Decoded totalCount overflows Long.MAX_VALUE")
                }
                histogram.setCountAtIndexUnchecked(dstIndex, count)
                observedTotalCount += count
                maxIndex = dstIndex
                if (minNonZeroIndex == -1 && dstIndex != 0) {
                    minNonZeroIndex = dstIndex
                }
            }
            dstIndex++
        }
    }

    val maxValue = if (maxIndex >= 0) {
        histogram.highestEquivalentValue(histogram.valueFromIndex(maxIndex))
    } else {
        0L
    }
    val minNonZeroValue = if (minNonZeroIndex >= 0) {
        histogram.valueFromIndex(minNonZeroIndex)
    } else {
        Long.MAX_VALUE
    }
    histogram.finishDecode(observedTotalCount, maxValue, minNonZeroValue)
    return histogram
}

private fun writeV2Header(
    histogram: HistogramCoreAlg,
    target: ByteArray,
    offset: Int,
    payloadLength: Int,
) {
    writeIntBE(target, offset, V2_ENCODING_COOKIE)
    writeIntBE(target, offset + 4, payloadLength)
    writeIntBE(target, offset + 8, 0) // normalizingIndexOffset
    writeIntBE(target, offset + 12, histogram.numberOfSignificantValueDigits)
    writeLongBE(target, offset + 16, histogram.lowestDiscernibleValue)
    writeLongBE(target, offset + 24, histogram.highestTrackableValue)
    writeLongBE(target, offset + 32, 1.0.toRawBits())
}

private fun computeV2PayloadLength(histogram: HistogramCoreAlg, countsLimit: Int): Int {
    var totalBytes = 0
    forEachV2EncodedEntry(histogram, countsLimit) { encodedValue ->
        totalBytes += ZigZagEncoding.encodedLength(encodedValue)
    }
    return totalBytes
}

private fun writeV2CountsPayload(
    histogram: HistogramCoreAlg,
    countsLimit: Int,
    target: ByteArray,
    payloadStart: Int,
): Int {
    var pos = payloadStart
    forEachV2EncodedEntry(histogram, countsLimit) { encodedValue ->
        pos = ZigZagEncoding.putLong(target, pos, encodedValue)
    }
    return pos
}

/**
 * 按官方 V2 TLZE 规则扫描 `[0, countsLimit)` 的桶计数：
 * - 非零计数原样输出
 * - 单个孤立的 0 原样输出 `0L`（与官方 Java 一致）
 * - 连续 2 个及以上的 0 合并为单个负数 `-zerosCount`
 *
 * 原版 Java 源码（https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L2227-L2256）：
 * ```java
 * synchronized void fillBufferFromCountsArray(ByteBuffer buffer) {
 *     final int countsLimit = countsArrayIndex(maxValue) + 1;
 *     int srcIndex = 0;
 *
 *     while (srcIndex < countsLimit) {
 *         long count = getCountAtIndex(srcIndex++);
 *         if (count < 0) {
 *             throw new RuntimeException("Cannot encode histogram containing negative counts ...");
 *         }
 *         // Count trailing 0s (which follow this count):
 *         long zerosCount = 0;
 *         if (count == 0) {
 *             zerosCount = 1;
 *             while ((srcIndex < countsLimit) && (getCountAtIndex(srcIndex) == 0)) {
 *                 zerosCount++;
 *                 srcIndex++;
 *             }
 *         }
 *         if (zerosCount > 1) {
 *             ZigZagEncoding.putLong(buffer, -zerosCount);
 *         } else {
 *             ZigZagEncoding.putLong(buffer, count);
 *         }
 *     }
 * }
 * ```
 */
private inline fun forEachV2EncodedEntry(
    histogram: HistogramCoreAlg,
    countsLimit: Int,
    action: (Long) -> Unit,
) {
    var srcIndex = 0
    while (srcIndex < countsLimit) {
        val count = histogram.countAtIndex(srcIndex++)
        if (count < 0L) {
            throw IllegalStateException(
                "Cannot encode histogram containing negative count ($count) at index ${srcIndex - 1}"
            )
        }
        var zerosCount = 0L
        if (count == 0L) {
            zerosCount = 1L
            while (srcIndex < countsLimit && histogram.countAtIndex(srcIndex) == 0L) {
                zerosCount++
                srcIndex++
            }
        }
        action(if (zerosCount > 1L) -zerosCount else count)
    }
}

// 官方 Java 端使用 java.nio.ByteBuffer (BIG_ENDIAN) 读写定长头字段；
// KMP commonMain 直接在 ByteArray 上按大端序编解码，保证全平台无依赖且零分配。

internal fun writeIntBE(target: ByteArray, offset: Int, value: Int) {
    target[offset] = (value ushr 24).toByte()
    target[offset + 1] = (value ushr 16).toByte()
    target[offset + 2] = (value ushr 8).toByte()
    target[offset + 3] = value.toByte()
}

private fun writeLongBE(target: ByteArray, offset: Int, value: Long) {
    target[offset] = (value ushr 56).toByte()
    target[offset + 1] = (value ushr 48).toByte()
    target[offset + 2] = (value ushr 40).toByte()
    target[offset + 3] = (value ushr 32).toByte()
    target[offset + 4] = (value ushr 24).toByte()
    target[offset + 5] = (value ushr 16).toByte()
    target[offset + 6] = (value ushr 8).toByte()
    target[offset + 7] = value.toByte()
}

internal fun readIntBE(source: ByteArray, offset: Int): Int {
    return ((source[offset].toInt() and 0xFF) shl 24) or
            ((source[offset + 1].toInt() and 0xFF) shl 16) or
            ((source[offset + 2].toInt() and 0xFF) shl 8) or
            (source[offset + 3].toInt() and 0xFF)
}

internal fun readLongBE(source: ByteArray, offset: Int): Long {
    return ((source[offset].toLong() and 0xFFL) shl 56) or
            ((source[offset + 1].toLong() and 0xFFL) shl 48) or
            ((source[offset + 2].toLong() and 0xFFL) shl 40) or
            ((source[offset + 3].toLong() and 0xFFL) shl 32) or
            ((source[offset + 4].toLong() and 0xFFL) shl 24) or
            ((source[offset + 5].toLong() and 0xFFL) shl 16) or
            ((source[offset + 6].toLong() and 0xFFL) shl 8) or
            (source[offset + 7].toLong() and 0xFFL)
}