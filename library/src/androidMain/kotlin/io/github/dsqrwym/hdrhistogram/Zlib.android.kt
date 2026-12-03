package io.github.dsqrwym.hdrhistogram

import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

// 显式仅使用自 Android API Level 1 起即存在的 ByteArray 重载，避免在 API <= 34 上调用 ByteBuffer 重载导致 NoSuchMethodError
internal actual fun zlibCompress(input: ByteArray, compressionLevel: Int): ByteArray {
    require(compressionLevel == -1 || compressionLevel in 0..9) {
        "compressionLevel must be -1 (default) or in 0..9, was $compressionLevel"
    }
    val deflater = Deflater(compressionLevel)
    try {
        deflater.setInput(input)
        deflater.finish()

        var result = ByteArray(maxOf(input.size / 2 + 16, 64))
        var totalSize = 0
        while (!deflater.finished()) {
            if (totalSize == result.size) {
                result = result.copyOf(result.size * 2)
            }
            totalSize += deflater.deflate(result, totalSize, result.size - totalSize)
        }
        return if (totalSize == result.size) result else result.copyOf(totalSize)
    } finally {
        deflater.end()
    }
}

internal actual fun zlibDecompress(
    input: ByteArray,
    offset: Int,
    length: Int,
    maxOutputSize: Int,
): ByteArray {
    require(offset >= 0 && length >= 0 && offset <= input.size - length) {
        "Invalid zlib input slice: offset=$offset, length=$length, input.size=${input.size}"
    }
    require(maxOutputSize >= 0) {
        "maxOutputSize must be >= 0, was $maxOutputSize"
    }
    val inflater = Inflater()
    try {
        inflater.setInput(input, offset, length)

        val initialCap = if (length > maxOutputSize / 2) {
            maxOutputSize
        } else {
            maxOf(length * 2, minOf(64, maxOutputSize))
        }
        var result = ByteArray(initialCap)
        var totalSize = 0
        while (!inflater.finished()) {
            if (totalSize == result.size) {
                if (totalSize == maxOutputSize) {
                    val probe = ByteArray(1)
                    val extra = inflater.inflate(probe, 0, 1)
                    if (extra > 0) {
                        throw IllegalArgumentException(
                            "Decompressed zlib payload exceeds maximum allowed size ($maxOutputSize bytes)"
                        )
                    }
                    if (inflater.finished()) break
                    if (inflater.needsDictionary()) {
                        throw IllegalArgumentException("Preset zlib dictionary is not supported")
                    }
                    if (inflater.needsInput()) {
                        throw IllegalArgumentException("Truncated zlib stream")
                    }
                    continue
                }
                val nextCap = if (result.size > maxOutputSize / 2) maxOutputSize else maxOf(result.size * 2, 64)
                result = result.copyOf(minOf(nextCap, maxOutputSize))
            }

            val n = inflater.inflate(result, totalSize, result.size - totalSize)
            if (n > 0) {
                totalSize += n
            } else {
                if (inflater.finished()) break
                if (inflater.needsDictionary()) {
                    throw IllegalArgumentException("Preset zlib dictionary is not supported")
                }
                if (inflater.needsInput()) {
                    throw IllegalArgumentException("Truncated zlib stream")
                }
            }
        }
        return if (totalSize == result.size) result else result.copyOf(totalSize)
    } catch (ex: DataFormatException) {
        throw IllegalArgumentException("Invalid zlib/DEFLATE stream: ${ex.message}", ex)
    } finally {
        inflater.end()
    }
}
