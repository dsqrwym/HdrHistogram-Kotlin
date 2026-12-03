package io.github.dsqrwym.hdrhistogram

import kotlin.io.encoding.Base64

/**
 * HdrHistogram V2 zlib 压缩二进制编解码器与 Base64 转换器
 *
 * 移植自 HdrHistogram 官方 Java 实现 `org.HdrHistogram.AbstractHistogram`（作者：Gil Tene，CC0 1.0 Public Domain）：
 * - 压缩编码：`encodeIntoCompressedByteBuffer`
 *   https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L2010-L2067
 * - 解压缩解码：`decodeFromCompressedByteBuffer`
 *   https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/AbstractHistogram.java#L2258-L2294
 *
 * 格式规范（大端序）：
 * - `[0..3]`: 压缩魔数 cookie `0x1c849314` (`V2_COMPRESSED_ENCODING_COOKIE_BASE | 0x10`)
 * - `[4..7]`: RFC 1950 zlib 压缩流字节长度 `compressedLength`
 * - `[8..8+compressedLength)`: 标准 zlib DEFLATE 流，解压后为完整的 V2 无压缩二进制流（40 字节头 + TLZE 载荷）
 */
internal const val V2_COMPRESSED_HEADER_SIZE: Int = 8
private const val V2_COMPRESSED_ENCODING_COOKIE: Int = V2_COMPRESSED_ENCODING_COOKIE_BASE or 0x10 // 0x1c849314
internal const val DEFAULT_COMPRESSION_LEVEL: Int = -1
internal const val MAX_V2_DECOMPRESSED_BYTES: Int = 64 * 1024 * 1024

internal fun encodeV2CompressedToByteArray(
    histogram: HistogramCoreAlg,
    compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
): ByteArray {
    require(compressionLevel == -1 || compressionLevel in 0..9) {
        "compressionLevel must be -1 (default) or in 0..9, was $compressionLevel"
    }
    val uncompressed = encodeV2ToByteArray(histogram)
    val compressed = zlibCompress(uncompressed, compressionLevel)
    val result = ByteArray(V2_COMPRESSED_HEADER_SIZE + compressed.size)
    writeIntBE(result, 0, V2_COMPRESSED_ENCODING_COOKIE)
    writeIntBE(result, 4, compressed.size)
    compressed.copyInto(result, destinationOffset = V2_COMPRESSED_HEADER_SIZE)
    return result
}

internal fun encodeV2CompressedIntoByteArray(
    histogram: HistogramCoreAlg,
    target: ByteArray,
    offset: Int = 0,
    compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
): Int {
    require(offset in 0..target.size) {
        "Offset $offset is out of bounds for target array of size ${target.size}"
    }
    require(compressionLevel == -1 || compressionLevel in 0..9) {
        "compressionLevel must be -1 (default) or in 0..9, was $compressionLevel"
    }
    val uncompressed = encodeV2ToByteArray(histogram)
    val compressed = zlibCompress(uncompressed, compressionLevel)
    val totalBytes = V2_COMPRESSED_HEADER_SIZE + compressed.size
    require(target.size - offset >= totalBytes) {
        "Target buffer too small for compressed V2 histogram: need $totalBytes bytes, available=${target.size - offset}"
    }
    writeIntBE(target, offset, V2_COMPRESSED_ENCODING_COOKIE)
    writeIntBE(target, offset + 4, compressed.size)
    compressed.copyInto(target, destinationOffset = offset + V2_COMPRESSED_HEADER_SIZE)
    return totalBytes
}

internal fun encodeV2CompressedToBase64(
    histogram: HistogramCoreAlg,
    compressionLevel: Int = DEFAULT_COMPRESSION_LEVEL,
): String = Base64.encode(encodeV2CompressedToByteArray(histogram, compressionLevel))

internal inline fun <T : HistogramCoreAlg> decodeV2CompressedFromByteArray(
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
    require(length >= V2_COMPRESSED_HEADER_SIZE) {
        "Source buffer too short for compressed V2 histogram header: expected at least $V2_COMPRESSED_HEADER_SIZE bytes, was $length"
    }

    val cookie = readIntBE(source, offset)
    require(getCookieBase(cookie) == V2_COMPRESSED_ENCODING_COOKIE_BASE) {
        "Invalid or unsupported compressed histogram encoding cookie: 0x${cookie.toUInt().toString(16)}"
    }

    val compressedLength = readIntBE(source, offset + 4)
    val availableCompressedBytes = length - V2_COMPRESSED_HEADER_SIZE
    require(compressedLength in 0..availableCompressedBytes) {
        "Invalid compressed V2 payload length: $compressedLength (available: $availableCompressedBytes bytes)"
    }

    val decompressed = zlibDecompress(
        input = source,
        offset = offset + V2_COMPRESSED_HEADER_SIZE,
        length = compressedLength,
        maxOutputSize = MAX_V2_DECOMPRESSED_BYTES,
    )

    return decodeV2FromByteArray(
        source = decompressed,
        offset = 0,
        length = decompressed.size,
        minBarForHighestTrackableValue = minBarForHighestTrackableValue,
        createHistogram = createHistogram,
    )
}

internal inline fun <T : HistogramCoreAlg> decodeV2CompressedFromBase64(
    encoded: String,
    minBarForHighestTrackableValue: Long,
    createHistogram: (lowest: Long, highest: Long, digits: Int) -> T,
): T {
    val bytes = Base64.decode(encoded)
    return decodeV2CompressedFromByteArray(
        source = bytes,
        offset = 0,
        length = bytes.size,
        minBarForHighestTrackableValue = minBarForHighestTrackableValue,
        createHistogram = createHistogram,
    )
}
