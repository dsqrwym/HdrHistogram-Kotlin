@file:OptIn(ExperimentalForeignApi::class)

package io.github.dsqrwym.hdrhistogram

import kotlinx.cinterop.*
import platform.posix.RTLD_LAZY
import platform.posix.dlclose
import platform.posix.dlopen
import platform.posix.dlsym

private const val ZLIB_OK: Int = 0
private const val ZLIB_STREAM_END: Int = 1
private const val ZLIB_NEED_DICT: Int = 2
private const val ZLIB_BUF_ERROR: Int = -5
private const val ZLIB_NO_FLUSH: Int = 0
private const val ZLIB_FINISH: Int = 4

// Linux x86_64 LP64 z_stream ABI 布局（112 字节，8 字节对齐，已在 Kotlin/Native platform.zlib klib 元数据中验证）：
// offset 0: next_in (8B) | offset 8: avail_in (4B) | offset 16: total_in (8B)
// offset 24: next_out (8B) | offset 32: avail_out (4B) | offset 40: total_out (8B)
private const val LP64_Z_STREAM_SIZE: Int = 112
private const val LP64_Z_STREAM_LONGS: Int = 14

private class DynamicLibZ private constructor(
    private val zlibVersionFn: CPointer<CFunction<() -> CPointer<ByteVar>?>>,
    private val deflateInitFn: CPointer<CFunction<(COpaquePointer?, Int, CPointer<ByteVar>?, Int) -> Int>>,
    private val deflateFn: CPointer<CFunction<(COpaquePointer?, Int) -> Int>>,
    private val deflateEndFn: CPointer<CFunction<(COpaquePointer?) -> Int>>,
    private val deflateBoundFn: CPointer<CFunction<(COpaquePointer?, ULong) -> ULong>>?,
    private val inflateInitFn: CPointer<CFunction<(COpaquePointer?, CPointer<ByteVar>?, Int) -> Int>>,
    private val inflateFn: CPointer<CFunction<(COpaquePointer?, Int) -> Int>>,
    private val inflateEndFn: CPointer<CFunction<(COpaquePointer?) -> Int>>,
) {
    fun compress(input: ByteArray, compressionLevel: Int): ByteArray {
        return memScoped {
            val strm = allocArray<LongVar>(LP64_Z_STREAM_LONGS)
            for (i in 0 until LP64_Z_STREAM_LONGS) strm[i] = 0L

            val nextInSlot = (strm + 0)!!.reinterpret<CPointerVar<UByteVar>>()
            val availInSlot = (strm + 1)!!.reinterpret<UIntVar>()
            val nextOutSlot = (strm + 3)!!.reinterpret<CPointerVar<UByteVar>>()
            val availOutSlot = (strm + 4)!!.reinterpret<UIntVar>()
            val dummyIn = alloc<UByteVar>()

            val versionPtr = zlibVersionFn()
            val initRc = deflateInitFn(strm, compressionLevel, versionPtr, LP64_Z_STREAM_SIZE)
            check(initRc == ZLIB_OK) { "libz deflateInit_ failed with code $initRc" }
            try {
                val bound =
                    deflateBoundFn?.invoke(strm, input.size.toULong())?.coerceAtMost(Int.MAX_VALUE.toULong() - 16uL)
                        ?.toInt()
                        ?: maxOf(input.size + input.size / 16 + 64, 64)
                var out = ByteArray(maxOf(bound + 16, 64))
                var totalOut = 0

                fun runDeflate(inPtr: CPointer<UByteVar>): ByteArray {
                    nextInSlot.pointed.value = inPtr
                    availInSlot.pointed.value = input.size.toUInt()
                    while (true) {
                        if (totalOut == out.size) {
                            out = out.copyOf(out.size * 2)
                        }
                        val rc = out.usePinned { outPinned ->
                            val space = out.size - totalOut
                            nextOutSlot.pointed.value = outPinned.addressOf(totalOut).reinterpret()
                            availOutSlot.pointed.value = space.toUInt()
                            val res = deflateFn(strm, ZLIB_FINISH)
                            totalOut += space - availOutSlot.pointed.value.toInt()
                            res
                        }
                        when (rc) {
                            ZLIB_STREAM_END -> return if (totalOut == out.size) out else out.copyOf(totalOut)
                            ZLIB_OK, ZLIB_BUF_ERROR -> continue
                            else -> throw IllegalStateException("libz deflate failed with code $rc")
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
                deflateEndFn(strm)
            }
        }
    }

    fun decompress(
        input: ByteArray,
        offset: Int,
        length: Int,
        maxOutputSize: Int,
    ): ByteArray {
        require(length > 0) { "Truncated zlib stream" }

        return memScoped {
            val strm = allocArray<LongVar>(LP64_Z_STREAM_LONGS)
            for (i in 0 until LP64_Z_STREAM_LONGS) strm[i] = 0L

            val nextInSlot = (strm + 0)!!.reinterpret<CPointerVar<UByteVar>>()
            val availInSlot = (strm + 1)!!.reinterpret<UIntVar>()
            val nextOutSlot = (strm + 3)!!.reinterpret<CPointerVar<UByteVar>>()
            val availOutSlot = (strm + 4)!!.reinterpret<UIntVar>()

            val versionPtr = zlibVersionFn()
            val initRc = inflateInitFn(strm, versionPtr, LP64_Z_STREAM_SIZE)
            check(initRc == ZLIB_OK) { "libz inflateInit_ failed with code $initRc" }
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
                    nextInSlot.pointed.value = inPinned.addressOf(offset).reinterpret()
                    availInSlot.pointed.value = length.toUInt()

                    while (true) {
                        if (totalOut == maxOutputSize) {
                            nextOutSlot.pointed.value = probe.ptr
                            availOutSlot.pointed.value = 1u
                            val availInBefore = availInSlot.pointed.value
                            val rc = inflateFn(strm, ZLIB_NO_FLUSH)
                            val produced = 1 - availOutSlot.pointed.value.toInt()
                            if (produced > 0) {
                                throw IllegalArgumentException(
                                    "Decompressed zlib payload exceeds maximum allowed size ($maxOutputSize bytes)"
                                )
                            }
                            when (rc) {
                                ZLIB_STREAM_END -> return@usePinned if (totalOut == out.size) out else out.copyOf(totalOut)
                                ZLIB_NEED_DICT -> throw IllegalArgumentException("Preset zlib dictionary is not supported")
                                ZLIB_BUF_ERROR -> {
                                    if (availInSlot.pointed.value == 0u) {
                                        throw IllegalArgumentException("Truncated zlib stream")
                                    }
                                    continue
                                }
                                ZLIB_OK -> {
                                    if (availInSlot.pointed.value == availInBefore) {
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

                        val availInBefore = availInSlot.pointed.value
                        val rc = out.usePinned { outPinned ->
                            val space = out.size - totalOut
                            nextOutSlot.pointed.value = outPinned.addressOf(totalOut).reinterpret()
                            availOutSlot.pointed.value = space.toUInt()
                            val res = inflateFn(strm, ZLIB_NO_FLUSH)
                            totalOut += space - availOutSlot.pointed.value.toInt()
                            res
                        }

                        when (rc) {
                            ZLIB_STREAM_END -> return@usePinned if (totalOut == out.size) out else out.copyOf(totalOut)
                            ZLIB_NEED_DICT -> throw IllegalArgumentException("Preset zlib dictionary is not supported")
                            ZLIB_BUF_ERROR -> {
                                if (availInSlot.pointed.value == 0u) {
                                    throw IllegalArgumentException("Truncated zlib stream")
                                }
                                if (availInSlot.pointed.value == availInBefore && availOutSlot.pointed.value > 0u) {
                                    throw IllegalArgumentException("Truncated zlib stream")
                                }
                            }
                            ZLIB_OK -> {
                                if (availInSlot.pointed.value == availInBefore && availOutSlot.pointed.value > 0u) {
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
                inflateEndFn(strm)
            }
        }
    }

    companion object {
        // 线程安全惰性初始化 运行期仅通过 dlopen/dlsym 探测 libz，不依赖 platform.zlib 的 linkerOpts=-lz
        val instance: DynamicLibZ? by lazy { tryLoad() }

        private fun tryLoad(): DynamicLibZ? {
            for (candidate in listOf("libz.so.1", "libz.so", null)) {
                val handle = dlopen(candidate, RTLD_LAZY) ?: continue
                try {
                    val zlibVersionSym = dlsym(handle, "zlibVersion")
                    val deflateInitSym = dlsym(handle, "deflateInit_")
                    val deflateSym = dlsym(handle, "deflate")
                    val deflateEndSym = dlsym(handle, "deflateEnd")
                    val inflateInitSym = dlsym(handle, "inflateInit_")
                    val inflateSym = dlsym(handle, "inflate")
                    val inflateEndSym = dlsym(handle, "inflateEnd")

                    if (zlibVersionSym != null &&
                        deflateInitSym != null &&
                        deflateSym != null &&
                        deflateEndSym != null &&
                        inflateInitSym != null &&
                        inflateSym != null &&
                        inflateEndSym != null
                    ) {
                        val libz = DynamicLibZ(
                            zlibVersionFn = zlibVersionSym.reinterpret(),
                            deflateInitFn = deflateInitSym.reinterpret(),
                            deflateFn = deflateSym.reinterpret(),
                            deflateEndFn = deflateEndSym.reinterpret(),
                            deflateBoundFn = dlsym(handle, "deflateBound")?.reinterpret(),
                            inflateInitFn = inflateInitSym.reinterpret(),
                            inflateFn = inflateSym.reinterpret(),
                            inflateEndFn = inflateEndSym.reinterpret(),
                        )
                        val probe = "hdr".encodeToByteArray()
                        val compressed = libz.compress(probe, -1)
                        val roundTrip = libz.decompress(compressed, 0, compressed.size, 64)
                        if (roundTrip.contentEquals(probe)) {
                            return libz
                        }
                    }
                } catch (_: Throwable) {
                    // 探测或自检失败，安全关闭句柄并尝试下一候选或回退 PureKotlinZlib
                }
                if (candidate != null) {
                    dlclose(handle)
                }
            }
            return null
        }
    }
}

internal val isNativeLinuxZlibLoaded: Boolean
    get() = DynamicLibZ.instance != null

internal actual fun zlibCompress(input: ByteArray, compressionLevel: Int): ByteArray {
    require(compressionLevel == -1 || compressionLevel in 0..9) {
        "compressionLevel must be -1 (default) or in 0..9, was $compressionLevel"
    }
    return DynamicLibZ.instance?.compress(input, compressionLevel)
        ?: PureKotlinZlib.compress(input, compressionLevel)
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
    return DynamicLibZ.instance?.decompress(input, offset, length, maxOutputSize)
        ?: PureKotlinZlib.decompress(input, offset, length, maxOutputSize)
}
