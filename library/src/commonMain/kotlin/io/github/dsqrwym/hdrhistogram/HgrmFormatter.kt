package io.github.dsqrwym.hdrhistogram

import io.github.dsqrwym.hdrhistogram.iterators.PercentileIterator
import kotlin.math.abs

/**
 * 将直方图的百分位分布按官方 `.hgrm` 文本或 CSV 格式写入 [appendable]
 * 格式细节与官方 Java `AbstractHistogram.outputPercentileDistribution`（`Locale.US`，`AbstractHistogram.java:1774-1833`）逐字节对齐。
 *
 * ```text
 *        Value     Percentile TotalCount 1/(1-Percentile)
 *
 *       10.000 0.000000000000          5           1.00
 *      100.000 0.500000000000         15           2.00
 *    50000.000 1.000000000000         20
 * #[Mean    =     2662.500, StdDeviation   =    10878.414]
 * #[Max     =    50000.000, Total count    =           20]
 * #[Buckets =           11, SubBuckets     =         2048]
 * ```
 *
 * ```csv
 * "Value","Percentile","TotalCount","1/(1-Percentile)"
 * 10.000,0.000000000000,5,1.00
 * 100.000,0.500000000000,15,2.00
 * 50000.000,1.000000000000,20,Infinity
 * ```
 */
internal fun appendPercentileDistribution(
    histogram: HistogramCoreAlg,
    appendable: Appendable,
    percentileTicksPerHalfDistance: Int,
    outputValueUnitScalingRatio: Double,
    useCsvFormat: Boolean
) {
    require(percentileTicksPerHalfDistance >= 1) {
        "percentileTicksPerHalfDistance must be >= 1, was $percentileTicksPerHalfDistance"
    }
    require(
        outputValueUnitScalingRatio > 0.0 &&
                !outputValueUnitScalingRatio.isNaN() &&
                !outputValueUnitScalingRatio.isInfinite()
    ) {
        "outputValueUnitScalingRatio must be finite and > 0, was $outputValueUnitScalingRatio"
    }

    val valueDigits = histogram.numberOfSignificantValueDigits

    // 表头
    if (useCsvFormat) {
        appendable.append("\"Value\",\"Percentile\",\"TotalCount\",\"1/(1-Percentile)\"\n")
    } else {
        appendRightAligned(appendable, "Value", 12)
        appendable.append(' ')
        appendRightAligned(appendable, "Percentile", 14)
        appendable.append(' ')
        appendRightAligned(appendable, "TotalCount", 10)
        appendable.append(' ')
        // "1/(1-Percentile)" 本身长 16，超过最小宽度 14，不补前导空格与 Java %14s 一致
        appendRightAligned(appendable, "1/(1-Percentile)", 14)
        appendable.append("\n\n")
    }

    val iterator = PercentileIterator(histogram, percentileTicksPerHalfDistance)
    while (iterator.hasNext()) {
        val v = iterator.next()
        val scaledValue = v.valueIteratedTo.toDouble() / outputValueUnitScalingRatio
        val percentileFraction = v.percentileLevelIteratedTo / 100.0
        val isLastLine = v.percentileLevelIteratedTo == 100.0

        if (useCsvFormat) {
            appendFixedDouble(appendable, scaledValue, valueDigits, minWidth = 0)
            appendable.append(',')
            appendFixedDouble(appendable, percentileFraction, 12, minWidth = 0)
            appendable.append(',')
            appendable.append(v.totalCountToThisValue.toString())
            appendable.append(',')
            if (isLastLine) {
                appendable.append("Infinity")
            } else {
                val inverted = 1.0 / (1.0 - percentileFraction)
                appendFixedDouble(appendable, inverted, 2, minWidth = 0)
            }
            appendable.append('\n')
        } else {
            appendFixedDouble(appendable, scaledValue, valueDigits, minWidth = 12)
            appendable.append(' ')
            appendFixedDouble(appendable, percentileFraction, 12, minWidth = 2)
            appendable.append(' ')
            appendRightAligned(appendable, v.totalCountToThisValue.toString(), 10)
            if (!isLastLine) {
                appendable.append(' ')
                val inverted = 1.0 / (1.0 - percentileFraction)
                appendFixedDouble(appendable, inverted, 2, minWidth = 14)
            }
            appendable.append('\n')
        }
    }

    // 文本模式的三行统计页脚 空格数量严格对齐官方 AbstractHistogram.java L1825-1832
    if (useCsvFormat) return

    val mean = histogram.computeMean(histogram.totalCount, histogram.countsArrayLength) {
        histogram.countAtIndex(it)
    } / outputValueUnitScalingRatio
    val stdDev = histogram.computeStdDeviation(histogram.totalCount, histogram.countsArrayLength) {
        histogram.countAtIndex(it)
    } / outputValueUnitScalingRatio
    val scaledMax = histogram.maxValue.toDouble() / outputValueUnitScalingRatio

    appendable.append("#[Mean    = ")
    appendFixedDouble(appendable, mean, valueDigits, minWidth = 12)
    appendable.append(", StdDeviation   = ")
    appendFixedDouble(appendable, stdDev, valueDigits, minWidth = 12)
    appendable.append("]\n")

    appendable.append("#[Max     = ")
    appendFixedDouble(appendable, scaledMax, valueDigits, minWidth = 12)
    appendable.append(", Total count    = ")
    appendRightAligned(appendable, histogram.totalCount.toString(), 12)
    appendable.append("]\n")

    appendable.append("#[Buckets = ")
    appendRightAligned(appendable, histogram.bucketCount.toString(), 12)
    appendable.append(", SubBuckets     = ")
    appendRightAligned(appendable, histogram.subBucketCount.toString(), 12)
    appendable.append("]\n")
}

/**
 * 将 [text] 右对齐写入 [appendable]，不足 [minWidth] 时在左侧补
 */
private fun appendRightAligned(appendable: Appendable, text: String, minWidth: Int) {
    val padding = minWidth - text.length
    repeat(padding){
        appendable.append(' ')
    }
    appendable.append(text)
}

private fun appendFixedDouble(
    appendable: Appendable,
    value: Double,
    fractionDigits: Int,
    minWidth: Int = 0,
) {
    require(fractionDigits >= 0) { "fractionDigits must be >= 0, was $fractionDigits" }

    // 特殊浮点值直接按 Java Locale.US 输出
    if (value.isNaN()) {
        appendRightAligned(appendable, "NaN", minWidth)
        return
    }
    if (value.isInfinite()) {
        appendRightAligned(appendable, if (value < 0.0) "-Infinity" else "Infinity", minWidth)
        return
    }

    // 用符号位判断负号 能正确识别 -0.0，与 Java String.format 一致
    val isNegative = value.toRawBits() < 0L
    val raw = abs(value).toString()

    // 把 raw（可能是 "123.45"、"123"、"1.5E7"、"1e-7"、"1e+21"）拆成 (digits, decimalPos)
    val expIdx = raw.indexOfAny(charArrayOf('E', 'e'))
    val mantissa = if (expIdx >= 0) raw.substring(0, expIdx) else raw
    val exponent = if (expIdx >= 0) raw.substring(expIdx + 1).toInt() else 0

    val dotIdx = mantissa.indexOf('.')
    val rawDigits = if (dotIdx >= 0) {
        mantissa.substring(0, dotIdx) + mantissa.substring(dotIdx + 1)
    } else {
        mantissa
    }
    val rawDecimalPos = (if (dotIdx >= 0) dotIdx else mantissa.length) + exponent

    // 去掉前导 '0'，定位第一个非零数字
    var firstNonZero = 0
    while (firstNonZero < rawDigits.length && rawDigits[firstNonZero] == '0') {
        firstNonZero++
    }

    // 数值本身就是 0 即所有位都是 '0'
    if (firstNonZero == rawDigits.length) {
        val formatted = buildZero(isNegative, fractionDigits)
        appendRightAligned(appendable, formatted, minWidth)
        return
    }

    val digits = rawDigits.substring(firstNonZero)
    var decimalPos = rawDecimalPos - firstNonZero

    // 按 HALF_UP 即 满 5 进 1 舍入到小数点后 fractionDigits 位
    val keep = decimalPos + fractionDigits

    val formatted = when {
        // 第一个非零位远在舍入位之后 -> 全部舍成 0
        keep < 0 -> buildZero(isNegative, fractionDigits)

        // 第一个非零位正好在舍入位 -> 满 5 进成最小刻度 1，否则全 0
        keep == 0 -> {
            if (digits[0] >= '5') {
                buildUnitAtLastFractionPlace(isNegative, fractionDigits)
            } else {
                buildZero(isNegative, fractionDigits)
            }
        }

        // 常规情况 keep > 0
        else -> {
            val roundedDigits: String
            if (keep < digits.length && digits[keep] >= '5') {
                // 触发满 5 进 1，从第 keep - 1 位向左传递进位
                val buf = CharArray(keep) { digits[it] }
                var carry = 1
                var i = keep - 1
                while (i >= 0 && carry > 0) {
                    val d = (buf[i] - '0') + carry
                    if (d == 10) {
                        buf[i] = '0'
                        carry = 1
                    } else {
                        buf[i] = ('0'.code + d).toChar()
                        carry = 0
                    }
                    i--
                }
                if (carry > 0) {
                    // 最高位也进位了（例如 9.99 -> 10.0 或 0.099 -> 0.10）：前面补 '1'，小数点右移 1 位
                    decimalPos++
                    roundedDigits = "1" + buf.concatToString()
                } else {
                    roundedDigits = buf.concatToString()
                }
            } else {
                // 无需进位：截断或原样保留，后面拼装时不足位自动补 '0'
                roundedDigits = if (keep < digits.length) digits.substring(0, keep) else digits
            }
            assembleFixed(isNegative, roundedDigits, decimalPos, fractionDigits)
        }
    }

    appendRightAligned(appendable, formatted, minWidth)
}

private fun buildZero(isNegative: Boolean, fractionDigits: Int): String = buildString {
    if (isNegative) append('-')
    append('0')
    if (fractionDigits > 0) {
        append('.')
        repeat(fractionDigits) { append('0') }
    }
}

private fun buildUnitAtLastFractionPlace(isNegative: Boolean, fractionDigits: Int): String = buildString {
    if (isNegative) append('-')
    if (fractionDigits == 0) {
        append('1')
    } else {
        append("0.")
        repeat(fractionDigits - 1) { append('0') }
        append('1')
    }
}

private fun assembleFixed(
    isNegative: Boolean,
    digits: String,
    decimalPos: Int,
    fractionDigits: Int,
): String = buildString {
    if (isNegative) append('-')

    // 拼整数部分
    if (decimalPos <= 0) {
        append('0')
    } else {
        val copyLen = minOf(decimalPos, digits.length)
        append(digits, 0, copyLen)
        repeat(decimalPos - copyLen) { append('0') }
    }

    // 拼小数部分（当 fractionDigits == 0 时不写小数点）
    if (fractionDigits > 0) {
        append('.')
        var written = 0
        if (decimalPos < 0) {
            val leadingZeros = minOf(-decimalPos, fractionDigits)
            repeat(leadingZeros) { append('0') }
            written += leadingZeros
            val avail = minOf(digits.length, fractionDigits - written)
            if (avail > 0) {
                append(digits, 0, avail)
                written += avail
            }
        } else if (decimalPos < digits.length) {
            val avail = minOf(digits.length - decimalPos, fractionDigits)
            append(digits, decimalPos, decimalPos + avail)
            written += avail
        }
        repeat(fractionDigits - written) { append('0') }
    }
}