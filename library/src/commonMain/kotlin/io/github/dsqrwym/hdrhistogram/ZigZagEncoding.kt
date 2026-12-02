package io.github.dsqrwym.hdrhistogram

/**
 * ZigZag + LEB128-64b9B 变长整数编码器
 * 仅支持 HdrHistogram V2 格式
 *
 * 移植自 HdrHistogram 官方 Java 实现 `org.HdrHistogram.ZigZagEncoding`（作者：Gil Tene，CC0 1.0 Public Domain）：
 * - 原版源码：https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/ZigZagEncoding.java
 * - ZigZag 编码参考：https://protobuf.dev/programming-guides/encoding/#signed-ints
 * - LEB128 编码参考：https://en.wikipedia.org/wiki/LEB128
 */
internal object ZigZagEncoding {
    /**
     * 计算 [value] 按 ZigZag + LEB128-64b9B 编码后所需的确切字节数（范围 `1..9`）
     *
     * 阈值判断对应原版 Java `ZigZagEncoding.putLong` 中的分段逻辑：
     * https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/ZigZagEncoding.java#L35-L78
     */
    fun encodedLength(value: Long): Int {
        val z = (value shl 1) xor (value shr 63)
        return when {
            (z ushr 7) == 0L -> 1
            (z ushr 14) == 0L -> 2
            (z ushr 21) == 0L -> 3
            (z ushr 28) == 0L -> 4
            (z ushr 35) == 0L -> 5
            (z ushr 42) == 0L -> 6
            (z ushr 49) == 0L -> 7
            (z ushr 56) == 0L -> 8
            else -> 9
        }
    }

    /**
     * 将 [value] 以 ZigZag + LEB128-64b9B 格式写入 [target] 的 [offset] 处，返回写入后的下一个位置
     *
     * @throws IllegalArgumentException 如果 [target] 剩余空间不足以容纳编码结果
     *
     * 原版 Java 源码（https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/ZigZagEncoding.java#L35-L78）：
     * ```java
     * static void putLong(ByteBuffer buffer, long value) {
     *     value = (value << 1) ^ (value >> 63);
     *     if (value >>> 7 == 0) {
     *         buffer.put((byte) value);
     *     } else {
     *         buffer.put((byte) ((value & 0x7F) | 0x80));
     *         if (value >>> 14 == 0) {
     *             buffer.put((byte) (value >>> 7));
     *         } else {
     *             buffer.put((byte) (value >>> 7 | 0x80));
     *             if (value >>> 21 == 0) {
     *                 buffer.put((byte) (value >>> 14));
     *             } else {
     *                 buffer.put((byte) (value >>> 14 | 0x80));
     *                 if (value >>> 28 == 0) {
     *                     buffer.put((byte) (value >>> 21));
     *                 } else {
     *                     buffer.put((byte) (value >>> 21 | 0x80));
     *                     if (value >>> 35 == 0) {
     *                         buffer.put((byte) (value >>> 28));
     *                     } else {
     *                         buffer.put((byte) (value >>> 28 | 0x80));
     *                         if (value >>> 42 == 0) {
     *                             buffer.put((byte) (value >>> 35));
     *                         } else {
     *                             buffer.put((byte) (value >>> 35 | 0x80));
     *                             if (value >>> 49 == 0) {
     *                                 buffer.put((byte) (value >>> 42));
     *                             } else {
     *                                 buffer.put((byte) (value >>> 42 | 0x80));
     *                                 if (value >>> 56 == 0) {
     *                                     buffer.put((byte) (value >>> 49));
     *                                 } else {
     *                                     buffer.put((byte) (value >>> 49 | 0x80));
     *                                     buffer.put((byte) (value >>> 56));
     *                                 }
     *                             }
     *                         }
     *                     }
     *                 }
     *             }
     *         }
     *     }
     * }
     * ```
     */
    fun putLong(target: ByteArray, offset: Int, value: Long): Int {
        var z = (value shl 1) xor (value shr 63)
        var pos = offset
        var written = 0
        // 前 8 字节：只要更高位还有非零比特，就写出低 7 位并置续传位 0x80
        while (written < 8 && (z ushr 7) != 0L) {
            if (pos >= target.size) {
                throw IllegalArgumentException(
                    "Target buffer too small for V2 encoded histogram at offset $pos"
                )
            }
            target[pos++] = ((z and 0x7FL) or 0x80L).toByte()
            z = z ushr 7
            written++
        }
        //  末字节 即 第 1..8 字节的终止字节，或第 9 字节的全部 8 位 直接写入
        if (pos >= target.size) {
            throw IllegalArgumentException(
                "Target buffer too small for V2 encoded histogram at offset $pos"
            )
        }
        target[pos++] = z.toByte()
        return pos
    }

    /**
     * 从 [source] 的 `[offset, limit)` 区间读取一个 ZigZag + LEB128-64b9B 编码的 `Long`，
     * 并通过 [onDecoded] 回调返回 `(value, nextOffset)`
     *
     * @throws IllegalArgumentException 如果字节流在遇到终止字节前已到达 [limit]（载荷截断）。
     *
     * 原版 Java 源码（https://github.com/HdrHistogram/HdrHistogram/blob/master/src/main/java/org/HdrHistogram/ZigZagEncoding.java#L115-L152）：
     * ```java
     * static long getLong(ByteBuffer buffer) {
     *     long v = buffer.get();
     *     long value = v & 0x7F;
     *     if ((v & 0x80) != 0) {
     *         v = buffer.get();
     *         value |= (v & 0x7F) << 7;
     *         if ((v & 0x80) != 0) {
     *             v = buffer.get();
     *             value |= (v & 0x7F) << 14;
     *             if ((v & 0x80) != 0) {
     *                 v = buffer.get();
     *                 value |= (v & 0x7F) << 21;
     *                 if ((v & 0x80) != 0) {
     *                     v = buffer.get();
     *                     value |= (v & 0x7F) << 28;
     *                     if ((v & 0x80) != 0) {
     *                         v = buffer.get();
     *                         value |= (v & 0x7F) << 35;
     *                         if ((v & 0x80) != 0) {
     *                             v = buffer.get();
     *                             value |= (v & 0x7F) << 42;
     *                             if ((v & 0x80) != 0) {
     *                                 v = buffer.get();
     *                                 value |= (v & 0x7F) << 49;
     *                                 if ((v & 0x80) != 0) {
     *                                     v = buffer.get();
     *                                     value |= v << 56;
     *                                 }
     *                             }
     *                         }
     *                     }
     *                 }
     *             }
     *         }
     *     }
     *     value = (value >>> 1) ^ (-(value & 1));
     *     return value;
     * }
     * ```
     */
    inline fun getLong(
        source: ByteArray,
        offset: Int,
        limit: Int,
        onDecoded: (value: Long, nextOffset: Int) -> Unit
    ) {
        var pos = offset
        if (pos >= limit) {
            throw IllegalArgumentException("Truncated ZigZag-LEB128 payload at offset $pos")
        }
        var b = source[pos++].toLong()
        var z = b and 0x7FL
        if ((b and 0x80L) != 0L) {
            var shift = 7
            while (shift <= 49) {
                if (pos >= limit) {
                    throw IllegalArgumentException("Truncated ZigZag-LEB128 payload at offset $pos")
                }
                b = source[pos++].toLong()
                z = z or ((b and 0x7FL) shl shift)
                if ((b and 0x80L) == 0L) {
                    break
                }
                shift += 7
            }
            // 若第 8 字节（shift == 49）仍置有续传位 0x80，则 shift 递增到 56，
            // 此时第 9 字节无续传位，直接读取全部 8 位填入高 8 位 [56..63]
            if (shift == 56) {
                if (pos >= limit) {
                    throw IllegalArgumentException("Truncated ZigZag-LEB128 payload at offset $pos")
                }
                b = source[pos++].toLong()
                z = z or ((b and 0xFFL) shl 56)
            }
        }
        val signed = (z ushr 1) xor -(z and 1L)
        onDecoded(signed, pos)
    }
}