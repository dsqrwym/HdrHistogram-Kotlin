package io.github.dsqrwym.hdrhistogram

internal actual fun zlibCompress(input: ByteArray, compressionLevel: Int): ByteArray =
    PureKotlinZlib.compress(input, compressionLevel)

internal actual fun zlibDecompress(
    input: ByteArray,
    offset: Int,
    length: Int,
    maxOutputSize: Int,
): ByteArray = PureKotlinZlib.decompress(input, offset, length, maxOutputSize)
