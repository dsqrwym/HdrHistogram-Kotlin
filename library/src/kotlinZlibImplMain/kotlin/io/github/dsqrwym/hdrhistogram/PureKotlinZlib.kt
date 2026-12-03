package io.github.dsqrwym.hdrhistogram

/**
 * 纯 Kotlin 零依赖 RFC 1950 (zlib) + RFC 1951 (DEFLATE) 编解码实现
 *
 * 用于 JS、WasmJS 以及运行期未检测到系统 `libz` 时的 Linux/Native 回退路径。
 * - 解压支持全部三种 RFC 1951 块类型：Stored (`00`)、Fixed Huffman (`01`)、Dynamic Huffman (`10`)，
 *   可无损解码标准 `java.util.zip.Deflater` 与原生 `libz` 生成的任意合法 zlib 载荷，并校验 Adler-32 与防 zip-bomb 上限。
 * - 压缩支持 Stored 块（`level == 0` 或不可压缩数据自动回退）与 32 KiB 滑动窗口 LZ77 + Fixed Huffman（`01`）。
 *
 * 参考规范与权威实现：
 * - RFC 1950 (ZLIB Compressed Data Format Specification): https://www.rfc-editor.org/rfc/rfc1950
 * - RFC 1951 (DEFLATE Compressed Data Format Specification): https://www.rfc-editor.org/rfc/rfc1951
 * - Mark Adler's reference DEFLATE decoder (`puff.c`): https://github.com/madler/zlib/blob/master/contrib/puff/puff.c
 */
internal object PureKotlinZlib {
    private const val MOD_ADLER: Int = 65521

    // 关键：Kotlin Int 为有符号 32 位，不能使用 C zlib 无符号 uint32 的 NMAX = 5552，否则 s2 会溢出为负数！
    // 在 NMAX = 3800 时，最坏情况 s2 < 2,090,619,020 < Int.MAX_VALUE (2,147,483,647)
    private const val ADLER_NMAX: Int = 3800

    private const val WINDOW_SIZE: Int = 32768
    private const val WINDOW_MASK: Int = WINDOW_SIZE - 1
    private const val HASH_SIZE: Int = 4096
    private const val HASH_MASK: Int = HASH_SIZE - 1
    private const val MIN_MATCH: Int = 3
    private const val MAX_MATCH: Int = 258
    private const val MAX_STORED_BLOCK: Int = 65535
    private const val MAX_HUFFMAN_BITS: Int = 15

    // RFC 1951 §3.2.5 长度码 符号 257..285
    private val LENGTH_BASE = intArrayOf(
        3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31,
        35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258
    )
    private val LENGTH_EXTRA = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2,
        3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0
    )

    // RFC 1951 §3.2.5 距离码 符号 0..29
    private val DIST_BASE = intArrayOf(
        1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193,
        257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577
    )
    private val DIST_EXTRA = intArrayOf(
        0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6,
        7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13
    )

    // RFC 1951 §3.2.7 码长码表（CLCL）在字节流中的排列顺序
    private val CODE_LENGTH_ORDER = intArrayOf(
        16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15
    )

    // Fixed Huffman 静态解码树 RFC 1951 §3.2.6
    private val FIXED_LIT_LEN_DECODE_TABLE: HuffmanTable
    private val FIXED_DIST_DECODE_TABLE: HuffmanTable

    // Fixed Huffman 静态编码表 预比特反转后的码字，可直接按 LSB-first 写入位流
    private val FIXED_LIT_REV_CODE = IntArray(288)
    private val FIXED_LIT_BIT_LEN = IntArray(288)
    private val FIXED_DIST_REV_CODE = IntArray(30)

    // 按长度 3..258 查长度符号索引 0..28，对应 257..285
    private val LENGTH_TO_CODE_INDEX = IntArray(MAX_MATCH + 1)

    init {
        val litLengths = IntArray(288)
        for (i in 0..143) litLengths[i] = 8
        for (i in 144..255) litLengths[i] = 9
        for (i in 256..279) litLengths[i] = 7
        for (i in 280..287) litLengths[i] = 8
        FIXED_LIT_LEN_DECODE_TABLE = buildHuffmanTable(litLengths, 288, allowSingleCode = false)

        val distLengths = IntArray(32) { 5 }
        FIXED_DIST_DECODE_TABLE = buildHuffmanTable(distLengths, 32, allowSingleCode = false)

        for (i in 0..143) {
            FIXED_LIT_BIT_LEN[i] = 8
            FIXED_LIT_REV_CODE[i] = reverseBits(0x30 + i, 8)
        }
        for (i in 144..255) {
            FIXED_LIT_BIT_LEN[i] = 9
            FIXED_LIT_REV_CODE[i] = reverseBits(0x190 + (i - 144), 9)
        }
        for (i in 256..279) {
            FIXED_LIT_BIT_LEN[i] = 7
            FIXED_LIT_REV_CODE[i] = reverseBits(i - 256, 7)
        }
        for (i in 280..287) {
            FIXED_LIT_BIT_LEN[i] = 8
            FIXED_LIT_REV_CODE[i] = reverseBits(0xC0 + (i - 280), 8)
        }
        for (i in 0 until 30) {
            FIXED_DIST_REV_CODE[i] = reverseBits(i, 5)
        }

        for (idx in LENGTH_BASE.indices) {
            val base = LENGTH_BASE[idx]
            val span = 1 shl LENGTH_EXTRA[idx]
            for (len in base until minOf(base + span, MAX_MATCH + 1)) {
                LENGTH_TO_CODE_INDEX[len] = idx
            }
        }
    }

    internal fun adler32(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        require(offset >= 0 && length >= 0 && offset <= data.size - length) {
            "Invalid Adler-32 slice: offset=$offset, length=$length, data.size=${data.size}"
        }
        var s1 = 1
        var s2 = 0
        var pos = offset
        var remaining = length
        while (remaining > 0) {
            val chunk = minOf(remaining, ADLER_NMAX)
            val chunkEnd = pos + chunk
            while (pos < chunkEnd) {
                s1 += data[pos++].toInt() and 0xFF
                s2 += s1
            }
            s1 %= MOD_ADLER
            s2 %= MOD_ADLER
            remaining -= chunk
        }
        return (s2 shl 16) or s1
    }

    fun compress(input: ByteArray, compressionLevel: Int): ByteArray {
        require(compressionLevel == -1 || compressionLevel in 0..9) {
            "compressionLevel must be -1 (default) or in 0..9, was $compressionLevel"
        }

        val flevel = when (compressionLevel) {
            0 -> 0
            in 1..3 -> 1
            -1, in 4..6 -> 2
            else -> 3
        }
        val cmf = 0x78
        val flgBase = (cmf shl 8) or (flevel shl 6)
        val flg = (flevel shl 6) or ((31 - (flgBase % 31)) % 31)
        val checksum = adler32(input, 0, input.size)

        if (compressionLevel == 0 || input.isEmpty()) {
            return encodeStored(input, cmf, flg, checksum)
        }

        val maxChain = when (compressionLevel) {
            1 -> 4
            2 -> 8
            3 -> 16
            4 -> 24
            5 -> 32
            -1, 6 -> 48
            7 -> 64
            8 -> 128
            else -> 256
        }

        val numStoredBlocks = maxOf(1, (input.size + MAX_STORED_BLOCK - 1) / MAX_STORED_BLOCK)
        val storedTotalSize = 2 + numStoredBlocks * 5 + input.size + 4

        val writer = BitWriter(minOf(maxOf(input.size / 2 + 32, 64), storedTotalSize))
        writer.writeByte(cmf)
        writer.writeByte(flg)
        // BFINAL = 1, BTYPE = 01 (Fixed Huffman)
        writer.writeBits(1, 1)
        writer.writeBits(1, 2)

        val head = IntArray(HASH_SIZE) { -1 }
        val prev = IntArray(minOf(input.size, WINDOW_SIZE)) { -1 }

        var pos = 0
        val inputSize = input.size
        while (pos < inputSize) {
            var bestLen = 0
            var bestDist = 0

            if (pos + MIN_MATCH <= inputSize) {
                val hash = hash3(input, pos)
                var candidate = head[hash]
                prev[pos and WINDOW_MASK] = candidate
                head[hash] = pos

                val minAllowedPos = maxOf(0, pos - WINDOW_SIZE)
                val maxMatchHere = minOf(MAX_MATCH, inputSize - pos)
                var chain = maxChain

                while (candidate >= minAllowedPos && chain-- > 0) {
                    if (bestLen < MIN_MATCH ||
                        (bestLen < maxMatchHere &&
                            input[candidate + bestLen] == input[pos + bestLen])
                    ) {
                        var matchLen = 0
                        while (matchLen < maxMatchHere &&
                            input[candidate + matchLen] == input[pos + matchLen]
                        ) {
                            matchLen++
                        }
                        if (matchLen >= MIN_MATCH && matchLen > bestLen) {
                            bestLen = matchLen
                            bestDist = pos - candidate
                            if (bestLen == maxMatchHere) break
                        }
                    }
                    val next = prev[candidate and WINDOW_MASK]
                    // 关键：当 pos - candidate == WINDOW_SIZE 时 prev[candidate & mask] 指向自身或更前，防死循环
                    if (next >= candidate) break
                    candidate = next
                }
            }

            if (bestLen >= MIN_MATCH) {
                emitMatch(writer, bestLen, bestDist)
                val limit = minOf(pos + bestLen, inputSize - (MIN_MATCH - 1))
                var p = pos + 1
                while (p < limit) {
                    val h = hash3(input, p)
                    prev[p and WINDOW_MASK] = head[h]
                    head[h] = p
                    p++
                }
                pos += bestLen
            } else {
                val lit = input[pos].toInt() and 0xFF
                writer.writeBits(FIXED_LIT_REV_CODE[lit], FIXED_LIT_BIT_LEN[lit])
                pos++
            }
        }

        // End of Block (256)
        writer.writeBits(FIXED_LIT_REV_CODE[256], FIXED_LIT_BIT_LEN[256])
        writer.alignToByte()
        writer.writeIntBE(checksum)

        val compressedBytes = writer.toByteArray()
        return if (compressedBytes.size > storedTotalSize) {
            encodeStored(input, cmf, flg, checksum)
        } else {
            compressedBytes
        }
    }

    fun decompress(input: ByteArray, offset: Int, length: Int, maxOutputSize: Int): ByteArray {
        require(offset >= 0 && length >= 0 && offset <= input.size - length) {
            "Invalid zlib input slice: offset=$offset, length=$length, input.size=${input.size}"
        }
        require(maxOutputSize >= 0) {
            "maxOutputSize must be >= 0, was $maxOutputSize"
        }
        require(length >= 6) {
            "Truncated zlib stream: need at least 6 bytes, was $length"
        }

        val cmf = input[offset].toInt() and 0xFF
        val flg = input[offset + 1].toInt() and 0xFF
        require(((cmf shl 8) or flg) % 31 == 0) {
            "Invalid zlib header checksum (FCHECK)"
        }
        val cm = cmf and 0x0F
        require(cm == 8) {
            "Unsupported zlib compression method: $cm (expected 8 = DEFLATE)"
        }
        val cinfo = (cmf ushr 4) and 0x0F
        require(cinfo <= 7) {
            "Invalid zlib window size (CINFO=$cinfo > 7)"
        }
        require((flg and 0x20) == 0) {
            "Preset zlib dictionary is not supported"
        }

        val reader = BitReader(input, offset + 2, offset + length)
        val outBuf = OutBuffer(
            initialSize = minOf(maxOf(length * 2, 64), maxOutputSize),
            maxSize = maxOutputSize,
        )

        var bfinal: Int
        do {
            bfinal = reader.readBits(1)
            when (val btype = reader.readBits(2)) {
                0 -> {
                    reader.alignToByte()
                    val len = reader.readUint16LE()
                    val nlen = reader.readUint16LE()
                    require((len xor 0xFFFF) == nlen) {
                        "Corrupted DEFLATE stored block length (len=$len, nlen=$nlen)"
                    }
                    outBuf.ensureCapacity(len)
                    reader.readBytesInto(outBuf.data, outBuf.size, len)
                    outBuf.size += len
                }

                1 -> {
                    decodeHuffmanBlock(
                        reader = reader,
                        litLenTable = FIXED_LIT_LEN_DECODE_TABLE,
                        distTable = FIXED_DIST_DECODE_TABLE,
                        outBuf = outBuf,
                    )
                }

                2 -> {
                    val hlit = reader.readBits(5) + 257
                    val hdist = reader.readBits(5) + 1
                    val hclen = reader.readBits(4) + 4
                    require(hlit <= 286 && hdist <= 30) {
                        "Invalid dynamic Huffman counts: hlit=$hlit, hdist=$hdist"
                    }

                    val codeLenLengths = IntArray(19)
                    for (i in 0 until hclen) {
                        codeLenLengths[CODE_LENGTH_ORDER[i]] = reader.readBits(3)
                    }
                    val codeLenTable = buildHuffmanTable(codeLenLengths, 19, allowSingleCode = true)

                    val totalCodes = hlit + hdist
                    val lengths = IntArray(totalCodes)
                    var idx = 0
                    while (idx < totalCodes) {
                        val sym = codeLenTable.decode(reader)
                        when {
                            sym < 16 -> lengths[idx++] = sym
                            sym == 16 -> {
                                require(idx > 0) { "Invalid DEFLATE bit-length repeat code 16 at start" }
                                val repeat = 3 + reader.readBits(2)
                                require(idx + repeat <= totalCodes) { "Bit-length repeat exceeds totalCodes" }
                                val prevLen = lengths[idx - 1]
                                repeat(repeat) { lengths[idx++] = prevLen }
                            }

                            sym == 17 -> {
                                val repeat = 3 + reader.readBits(3)
                                require(idx + repeat <= totalCodes) { "Bit-length repeat exceeds totalCodes" }
                                repeat(repeat) { lengths[idx++] = 0 }
                            }

                            sym == 18 -> {
                                val repeat = 11 + reader.readBits(7)
                                require(idx + repeat <= totalCodes) { "Bit-length repeat exceeds totalCodes" }
                                repeat(repeat) { lengths[idx++] = 0 }
                            }

                            else -> throw IllegalArgumentException("Invalid code length symbol: $sym")
                        }
                    }

                    require(lengths[256] != 0) {
                        "Missing end-of-block symbol (256) in dynamic Huffman tree"
                    }
                    val litLenTable = buildHuffmanTable(lengths, hlit, allowSingleCode = true)
                    val distLengths = lengths.copyOfRange(hlit, totalCodes)
                    val distTable = buildHuffmanTableOrNull(distLengths, hdist)

                    decodeHuffmanBlock(
                        reader = reader,
                        litLenTable = litLenTable,
                        distTable = distTable,
                        outBuf = outBuf,
                    )
                }

                else -> throw IllegalArgumentException("Invalid DEFLATE block type: $btype")
            }
        } while (bfinal == 0)

        reader.alignToByte()
        val expectedAdler = reader.readIntBE()
        val actualAdler = adler32(outBuf.data, 0, outBuf.size)
        require(actualAdler == expectedAdler) {
            "Zlib Adler-32 checksum mismatch: expected=0x${expectedAdler.toUInt().toString(16)}, " +
                "actual=0x${actualAdler.toUInt().toString(16)}"
        }

        return outBuf.toExactByteArray()
    }

    private fun decodeHuffmanBlock(
        reader: BitReader,
        litLenTable: HuffmanTable,
        distTable: HuffmanTable?,
        outBuf: OutBuffer,
    ) {
        while (true) {
            val sym = litLenTable.decode(reader)
            when {
                sym < 256 -> {
                    outBuf.ensureCapacity(1)
                    outBuf.data[outBuf.size++] = sym.toByte()
                }

                sym == 256 -> return

                sym in 257..285 -> {
                    if (distTable == null) {
                        throw IllegalArgumentException("Encountered LZ77 match without distance Huffman table")
                    }
                    val lenIdx = sym - 257
                    val matchLen = LENGTH_BASE[lenIdx] + reader.readBits(LENGTH_EXTRA[lenIdx])
                    val distSym = distTable.decode(reader)
                    if (distSym >= 30) {
                        throw IllegalArgumentException("Invalid DEFLATE distance symbol: $distSym")
                    }
                    val distance = DIST_BASE[distSym] + reader.readBits(DIST_EXTRA[distSym])
                    require(distance <= outBuf.size) {
                        "Invalid LZ77 back-reference distance $distance (current output size=${outBuf.size})"
                    }
                    outBuf.ensureCapacity(matchLen)
                    val buf = outBuf.data
                    var srcPos = outBuf.size - distance
                    // 必须逐字节拷贝以正确处理重叠 RLE 匹配 distance < matchLen
                    repeat(matchLen){
                        buf[outBuf.size++] = buf[srcPos++]
                    }
                }

                else -> throw IllegalArgumentException("Invalid DEFLATE literal/length symbol: $sym")
            }
        }
    }

    private class OutBuffer(
        initialSize: Int,
        private val maxSize: Int,
    ) {
        var data: ByteArray = ByteArray(initialSize)
        var size: Int = 0

        fun ensureCapacity(additional: Int) {
            if (additional > maxSize - size) {
                throw IllegalArgumentException(
                    "Decompressed zlib payload exceeds maximum allowed size ($maxSize bytes)"
                )
            }
            val needed = size + additional
            if (needed > data.size) {
                var nextCap = maxOf(data.size * 2, 64)
                if (nextCap !in 0..maxSize) nextCap = maxSize
                if (nextCap < needed) nextCap = needed
                data = data.copyOf(nextCap)
            }
        }

        fun toExactByteArray(): ByteArray = if (size == data.size) data else data.copyOf(size)
    }

    private fun encodeStored(input: ByteArray, cmf: Int, flg: Int, checksum: Int): ByteArray {
        val blockCount = maxOf(1, (input.size + MAX_STORED_BLOCK - 1) / MAX_STORED_BLOCK)
        val result = ByteArray(2 + blockCount * 5 + input.size + 4)
        var outPos = 0
        result[outPos++] = cmf.toByte()
        result[outPos++] = flg.toByte()

        var inPos = 0
        var blockIdx = 0
        while (blockIdx < blockCount) {
            val remaining = input.size - inPos
            val len = minOf(remaining, MAX_STORED_BLOCK)
            val isFinal = (blockIdx == blockCount - 1)
            val nlen = len xor 0xFFFF

            result[outPos++] = if (isFinal) 0x01 else 0x00
            result[outPos++] = (len and 0xFF).toByte()
            result[outPos++] = ((len ushr 8) and 0xFF).toByte()
            result[outPos++] = (nlen and 0xFF).toByte()
            result[outPos++] = ((nlen ushr 8) and 0xFF).toByte()

            if (len > 0) {
                input.copyInto(result, destinationOffset = outPos, startIndex = inPos, endIndex = inPos + len)
                outPos += len
                inPos += len
            }
            blockIdx++
        }

        writeIntBE(result, outPos, checksum)
        return result
    }

    private fun emitMatch(writer: BitWriter, length: Int, distance: Int) {
        val lenIdx = LENGTH_TO_CODE_INDEX[length]
        val lenSym = 257 + lenIdx
        writer.writeBits(FIXED_LIT_REV_CODE[lenSym], FIXED_LIT_BIT_LEN[lenSym])
        val lenExtraBits = LENGTH_EXTRA[lenIdx]
        if (lenExtraBits > 0) {
            writer.writeBits(length - LENGTH_BASE[lenIdx], lenExtraBits)
        }

        val distSym = findDistanceSymbol(distance)
        writer.writeBits(FIXED_DIST_REV_CODE[distSym], 5)
        val distExtraBits = DIST_EXTRA[distSym]
        if (distExtraBits > 0) {
            writer.writeBits(distance - DIST_BASE[distSym], distExtraBits)
        }
    }

    private fun findDistanceSymbol(distance: Int): Int {
        var lo = 0
        var hi = DIST_BASE.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (DIST_BASE[mid] <= distance) {
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return hi
    }

    private fun hash3(data: ByteArray, pos: Int): Int {
        val a = data[pos].toInt() and 0xFF
        val b = data[pos + 1].toInt() and 0xFF
        val c = data[pos + 2].toInt() and 0xFF
        return ((a shl 8) xor (b shl 4) xor c) and HASH_MASK
    }

    private fun reverseBits(code: Int, length: Int): Int {
        var src = code
        var dst = 0
        repeat(length) {
            dst = (dst shl 1) or (src and 1)
            src = src ushr 1
        }
        return dst
    }

    private fun buildHuffmanTable(
        lengths: IntArray,
        symbolCount: Int,
        allowSingleCode: Boolean,
    ): HuffmanTable {
        return buildHuffmanTableOrNull(lengths, symbolCount, allowSingleCode)
            ?: throw IllegalArgumentException("Empty Huffman code length table")
    }

    private fun buildHuffmanTableOrNull(
        lengths: IntArray,
        symbolCount: Int,
        allowSingleCode: Boolean = true,
    ): HuffmanTable? {
        val counts = IntArray(MAX_HUFFMAN_BITS + 1)
        for (i in 0 until symbolCount) {
            val len = lengths[i]
            require(len in 0..MAX_HUFFMAN_BITS) {
                "Invalid Huffman code length: $len"
            }
            counts[len]++
        }

        val nonZeroCount = symbolCount - counts[0]
        if (nonZeroCount == 0) return null

        var left = 1
        for (len in 1..MAX_HUFFMAN_BITS) {
            left = left shl 1
            left -= counts[len]
            if (left < 0) {
                throw IllegalArgumentException("Oversubscribed Huffman code lengths")
            }
        }
        if (left > 0 && !(allowSingleCode && nonZeroCount == 1 && counts[1] == 1)) {
            throw IllegalArgumentException("Incomplete Huffman code lengths")
        }

        val offsets = IntArray(MAX_HUFFMAN_BITS + 1)
        for (len in 1 until MAX_HUFFMAN_BITS) {
            offsets[len + 1] = offsets[len] + counts[len]
        }

        val symbols = IntArray(nonZeroCount)
        for (sym in 0 until symbolCount) {
            val len = lengths[sym]
            if (len != 0) {
                symbols[offsets[len]++] = sym
            }
        }
        return HuffmanTable(counts, symbols)
    }

    private class HuffmanTable(
        private val counts: IntArray,
        private val symbols: IntArray,
    ) {
        fun decode(reader: BitReader): Int {
            var code = 0
            var first = 0
            var index = 0
            for (len in 1..MAX_HUFFMAN_BITS) {
                code = code or reader.readBits(1)
                val count = counts[len]
                if (code - count < first) {
                    return symbols[index + (code - first)]
                }
                index += count
                first += count
                first = first shl 1
                code = code shl 1
            }
            throw IllegalArgumentException("Invalid Huffman code in DEFLATE stream")
        }
    }

    private class BitReader(
        private val input: ByteArray,
        initialPos: Int,
        private val end: Int,
    ) {
        private var pos: Int = initialPos
        private var bitBuf: Int = 0
        private var bitCount: Int = 0

        fun readBits(count: Int): Int {
            if (count == 0) return 0
            while (bitCount < count) {
                if (pos >= end) {
                    throw IllegalArgumentException("Truncated zlib/DEFLATE stream")
                }
                bitBuf = bitBuf or ((input[pos++].toInt() and 0xFF) shl bitCount)
                bitCount += 8
            }
            val result = bitBuf and ((1 shl count) - 1)
            bitBuf = bitBuf ushr count
            bitCount -= count
            return result
        }

        fun alignToByte() {
            bitBuf = 0
            bitCount = 0
        }

        fun readUint16LE(): Int {
            if (pos + 2 > end) {
                throw IllegalArgumentException("Truncated zlib/DEFLATE stream reading stored block header")
            }
            val lo = input[pos++].toInt() and 0xFF
            val hi = input[pos++].toInt() and 0xFF
            return lo or (hi shl 8)
        }

        fun readBytesInto(dest: ByteArray, destOffset: Int, len: Int) {
            if (pos + len > end) {
                throw IllegalArgumentException("Truncated zlib/DEFLATE stream in stored block")
            }
            if (len > 0) {
                input.copyInto(dest, destinationOffset = destOffset, startIndex = pos, endIndex = pos + len)
                pos += len
            }
        }

        fun readIntBE(): Int {
            if (pos + 4 > end) {
                throw IllegalArgumentException("Truncated zlib Adler-32 trailer")
            }
            val value = ((input[pos].toInt() and 0xFF) shl 24) or
                ((input[pos + 1].toInt() and 0xFF) shl 16) or
                ((input[pos + 2].toInt() and 0xFF) shl 8) or
                (input[pos + 3].toInt() and 0xFF)
            pos += 4
            return value
        }
    }

    private class BitWriter(initialCapacity: Int) {
        private var buf: ByteArray = ByteArray(maxOf(initialCapacity, 32))
        private var size: Int = 0
        private var bitBuf: Int = 0
        private var bitCount: Int = 0

        private fun ensureCapacity(extra: Int) {
            val needed = size + extra
            if (needed > buf.size) {
                var next = maxOf(buf.size * 2, 32)
                if (next < needed) next = needed
                buf = buf.copyOf(next)
            }
        }

        fun writeByte(b: Int) {
            ensureCapacity(1)
            buf[size++] = b.toByte()
        }

        fun writeBits(bits: Int, count: Int) {
            bitBuf = bitBuf or (bits shl bitCount)
            bitCount += count
            while (bitCount >= 8) {
                ensureCapacity(1)
                buf[size++] = bitBuf.toByte()
                bitBuf = bitBuf ushr 8
                bitCount -= 8
            }
        }

        fun alignToByte() {
            if (bitCount > 0) {
                ensureCapacity(1)
                buf[size++] = bitBuf.toByte()
                bitBuf = 0
                bitCount = 0
            }
        }

        fun writeIntBE(value: Int) {
            ensureCapacity(4)
            writeIntBE(buf, size, value)
            size += 4
        }

        fun toByteArray(): ByteArray = if (size == buf.size) buf else buf.copyOf(size)
    }
}
