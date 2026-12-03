@file:OptIn(ExperimentalForeignApi::class)

package io.github.dsqrwym.hdrhistogram

import kotlinx.cinterop.*
import platform.zlib.*

internal actual fun zlibCompress(input: ByteArray, compressionLevel: Int): ByteArray {
    require(compressionLevel == -1 || compressionLevel in 0..9) {
        "compressionLevel must be -1 (default) or in 0..9, was $compressionLevel"
    }
    return memScoped {
        val strm = alloc<z_stream>()
        strm.zalloc = null
        strm.zfree = null
        strm.opaque = null
        val dummyIn = alloc<UByteVar>()

        val initRc = deflateInit(strm.ptr, compressionLevel)
        check(initRc == Z_OK) { "zlib deflateInit failed with code $initRc" }
        try {
            val bound = deflateBound(strm.ptr, input.size.toULong())
                .coerceAtMost(Int.MAX_VALUE.toULong() - 16uL)
                .toInt()
            var out = ByteArray(maxOf(bound + 16, 64))
            var totalOut = 0

            fun runDeflate(inPtr: CPointer<UByteVar>): ByteArray {
                strm.next_in = inPtr
                strm.avail_in = input.size.toUInt()
                while (true) {
                    if (totalOut == out.size) {
                        out = out.copyOf(out.size * 2)
                    }
                    val rc = out.usePinned { outPinned ->
                        val space = out.size - totalOut
                        strm.next_out = outPinned.addressOf(totalOut).reinterpret()
                        strm.avail_out = space.toUInt()
                        val res = deflate(strm.ptr, Z_FINISH)
                        totalOut += space - strm.avail_out.toInt()
                        res
                    }
                    when (rc) {
                        Z_STREAM_END -> return if (totalOut == out.size) out else out.copyOf(totalOut)
                        Z_OK, Z_BUF_ERROR -> continue
                        else -> throw IllegalStateException("zlib deflate failed with code $rc")
                    }
                }
            }

            if (input.isEmpty()) {
                runDeflate(dummyIn.ptr)
            } else {
                input.usePinned { inPinned ->
                    runDeflate(inPinned.addressOf(0).reinterpret())
                }
            }
        } finally {
            deflateEnd(strm.ptr)
        }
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
    require(length > 0) {
        "Truncated zlib stream"
    }

    return memScoped {
        val strm = alloc<z_stream>()
        strm.zalloc = null
        strm.zfree = null
        strm.opaque = null

        val initRc = inflateInit(strm.ptr)
        check(initRc == Z_OK) { "zlib inflateInit failed with code $initRc" }
        try {
            val initialCap = if (length > maxOutputSize / 2) {
                maxOutputSize
            } else {
                maxOf(length * 2, minOf(64, maxOutputSize))
            }
            var out = ByteArray(initialCap)
            var totalOut = 0
            val probe = alloc<UByteVar>()

            input.usePinned { inPinned ->
                strm.next_in = inPinned.addressOf(offset).reinterpret()
                strm.avail_in = length.toUInt()

                while (true) {
                    if (totalOut == maxOutputSize) {
                        strm.next_out = probe.ptr
                        strm.avail_out = 1u
                        val availInBefore = strm.avail_in
                        val rc = inflate(strm.ptr, Z_NO_FLUSH)
                        val produced = 1 - strm.avail_out.toInt()
                        if (produced > 0) {
                            throw IllegalArgumentException(
                                "Decompressed zlib payload exceeds maximum allowed size ($maxOutputSize bytes)"
                            )
                        }
                        when (rc) {
                            Z_STREAM_END -> return@usePinned if (totalOut == out.size) out else out.copyOf(totalOut)
                            Z_NEED_DICT -> throw IllegalArgumentException("Preset zlib dictionary is not supported")
                            Z_BUF_ERROR -> {
                                if (strm.avail_in == 0u) {
                                    throw IllegalArgumentException("Truncated zlib stream")
                                }
                                continue
                            }
                            Z_OK -> {
                                if (strm.avail_in == availInBefore) {
                                    throw IllegalArgumentException("Truncated or stalled zlib stream")
                                }
                                continue
                            }
                            else -> throw IllegalArgumentException("Invalid zlib/DEFLATE stream (error=$rc)")
                        }
                    }

                    if (totalOut == out.size) {
                        val nextCap = if (out.size > maxOutputSize / 2) maxOutputSize else maxOf(out.size * 2, 64)
                        out = out.copyOf(minOf(nextCap, maxOutputSize))
                    }

                    val availInBefore = strm.avail_in
                    val rc = out.usePinned { outPinned ->
                        val space = out.size - totalOut
                        strm.next_out = outPinned.addressOf(totalOut).reinterpret()
                        strm.avail_out = space.toUInt()
                        val res = inflate(strm.ptr, Z_NO_FLUSH)
                        totalOut += space - strm.avail_out.toInt()
                        res
                    }

                    when (rc) {
                        Z_STREAM_END -> return@usePinned if (totalOut == out.size) out else out.copyOf(totalOut)
                        Z_NEED_DICT -> throw IllegalArgumentException("Preset zlib dictionary is not supported")
                        Z_BUF_ERROR -> {
                            if (strm.avail_in == 0u) {
                                throw IllegalArgumentException("Truncated zlib stream")
                            }
                            if (strm.avail_in == availInBefore && strm.avail_out > 0u) {
                                throw IllegalArgumentException("Truncated zlib stream")
                            }
                        }
                        Z_OK -> {
                            if (strm.avail_in == availInBefore && strm.avail_out > 0u) {
                                throw IllegalArgumentException("Truncated or stalled zlib stream")
                            }
                        }
                        else -> throw IllegalArgumentException("Invalid zlib/DEFLATE stream (error=$rc)")
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                out
            }
        } finally {
            inflateEnd(strm.ptr)
        }
    }
}
