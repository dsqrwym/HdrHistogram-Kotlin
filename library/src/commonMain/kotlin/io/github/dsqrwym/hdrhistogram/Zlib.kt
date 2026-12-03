package io.github.dsqrwym.hdrhistogram

/**
 * 使用标准 zlib 格式（RFC 1950：2 字节 zlib 头 + RFC 1951 DEFLATE 流 + 4 字节大端 Adler-32）压缩 [input]。
 *
 * @param compressionLevel 压缩级别：`-1`（默认）或 `0..9`（`0` 为不压缩 Stored 块）
 */
internal expect fun zlibCompress(input: ByteArray, compressionLevel: Int): ByteArray

internal expect fun zlibDecompress(input: ByteArray, offset: Int, length: Int, maxOutputSize: Int): ByteArray
