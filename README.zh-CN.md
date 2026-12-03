中文 | [English](README.md) | [Español](README.es.md)

# HdrHistogram-Kotlin

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg?logo=kotlin)](https://kotlinlang.org)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-orange.svg?logo=kotlin)](https://kotlinlang.org/docs/multiplatform.html)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](http://www.apache.org/licenses/LICENSE-2.0)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.dsqrwym/hdrhistogram-kotlin.svg)](https://central.sonatype.com/artifact/io.github.dsqrwym/hdrhistogram-kotlin)

**HdrHistogram-Kotlin** 是 Gil Tene 的 [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram) 在 [Kotlin Multiplatform (KMP)](https://kotlinlang.org/docs/multiplatform.html) 下的原生实现，用于在宽动态整数范围内以可配置的相对精度（0–5 位有效数字）记录与分析采样分布。

库的核心模块 `commonMain` 不含任何第三方运行时依赖，完整覆盖 JVM、Android、iOS、Linux x64、WasmJS 与 JS，并在行为与性能上对标官方 Java 实现。

---

## 目录

- [引入依赖](#引入依赖)
- [快速上手](#快速上手)
  - [1. 单线程直方图 (`Histogram`)](#1-单线程直方图-histogram)
  - [2. 并发区间采集 (`Recorder`)](#2-并发区间采集-recorder)
  - [3. 多线程无锁原子直方图 (`AtomicHistogram`)](#3-多线程无锁原子直方图-atomichistogram)
  - [4. 协调遗漏校正](#4-协调遗漏校正)
  - [5. 迭代器与 `.hgrm` 导出](#5-迭代器与-hgrm-导出)
  - [6. V2 二进制与 Base64 编解码](#6-v2-二进制与-base64-编解码)
- [核心特性](#核心特性)
- [架构与 API 说明](#架构与-api-说明)
- [支持平台](#支持平台)
- [性能与测试摘要](#性能与测试摘要)
- [相关文档与开源协议](#相关文档与开源协议)

---

## 引入依赖

在 `build.gradle.kts` 中添加依赖：

```kotlin
repositories {
    mavenCentral()
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("io.github.dsqrwym:hdrhistogram-kotlin:0.0.9")
        }
    }
}
```

---

## 快速上手

### 1. 单线程直方图 (`Histogram`)

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram

// 覆盖 1 ns 到 1 小时，3 位有效数字精度（相对误差 <= 0.1%）
val histogram = Histogram(
    lowestDiscernibleValue = 1L,
    highestTrackableValue = 3_600_000_000_000L,
    numberOfSignificantValueDigits = 3,
)

histogram.recordValue(1_500L)
histogram.recordValue(25_000L)
histogram.recordValue(100_000L, count = 10L)

println("总样本数: ${histogram.totalCount}")
println("最小值:   ${histogram.minValue} ns（最小非零值: ${histogram.minNonZeroValue} ns）")
println("最大值:   ${histogram.maxValue} ns")
println("均值:     ${histogram.mean} ns，标准差: ${histogram.stdDeviation} ns")
println("P50:      ${histogram.valueAtPercentile(50.0)} ns")
println("P99:      ${histogram.valueAtPercentile(99.0)} ns")
println("P99.9:    ${histogram.valueAtPercentile(99.9)} ns")

histogram.reset()
```

> **范围与分位边界说明**：由于计数数组按整桶分配，物理可记录上界为 `highestRecordableValue`（通常略高于 `highestTrackableValue`），与 Java/.NET/JS/Python/Rust 一致；`countAtValue` 对超出 `highestRecordableValue` 的值返回 `0`。`valueAtPercentile` 会将越界输入 clamp 到 `[0.0, 100.0]`，传入 `Double.NaN` 时抛出 `IllegalArgumentException`。

### 2. 并发区间采集 (`Recorder`)

`Recorder` 本身不依赖协程或特定线程库，可在任意业务线程或协程中写入，并由单一上报循环定期提取区间直方图：

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.Recorder

val recorder = Recorder(
    lowestDiscernibleValue = 1_000L,          // 1 µs
    highestTrackableValue = 60_000_000_000L,  // 60 s
    numberOfSignificantValueDigits = 3,
)

// 业务工作线程 / 协程调用
fun onRequestFinished(latencyNs: Long) {
    recorder.recordValue(latencyNs)
}

// 后台定期采集循环（将上一次返回的 Histogram 传回即可零分配复用）
var recycled: Histogram? = null
fun reportInterval() {
    recycled = recorder.getIntervalHistogram(recycled)
    println("本区间样本=${recycled!!.totalCount}, p99=${recycled!!.valueAtPercentile(99.0)} ns")
}
```

> 传入的 `histogramToRecycle` 必须与 `Recorder` 的构造配置完全一致；若不匹配，会在重置容器或翻转相位之前抛出 `IllegalArgumentException`。

### 3. 多线程无锁原子直方图 (`AtomicHistogram`)

```kotlin
import io.github.dsqrwym.hdrhistogram.AtomicHistogram

val atomicHistogram = AtomicHistogram(
    lowestDiscernibleValue = 1L,
    highestTrackableValue = 10_000_000L,
    numberOfSignificantValueDigits = 3,
)

// 可安全地在多个线程间并发写入
atomicHistogram.recordValue(12_345L)
```

> `AtomicHistogram` 保证多线程并发写入不丢计数，但读取操作（如 `valueAtPercentile`、`mean`、迭代）在写入进行中时**不提供跨全部桶的全局原子快照**。既要高频多线程写又要定期读取一致快照时，请优先使用 `Recorder`。

### 4. 协调遗漏校正

录制期校正与事后校正**二选一**，切勿对同一批样本同时叠加使用：

```kotlin
// 方案 A：录制期校正（Histogram、AtomicHistogram、Recorder 均提供）
histogram.recordValueWithExpectedInterval(
    value = latencyNs,
    expectedIntervalBetweenValueSamples = 1_000_000L, // 例如期望采样间隔 1 ms
)

// 方案 B：对未校正的直方图做事后校正
val corrected = rawHistogram.copyCorrectedForCoordinatedOmission(
    expectedIntervalBetweenValueSamples = 1_000_000L,
)
```

### 5. 迭代器与 `.hgrm` 导出

内置 5 种迭代器（`recordedValues`、`allValues`、`percentiles`、`linearBucketValues`、`logarithmicBucketValues`）都会在遍历过程中**原地复用同一个 `HistogramIterationValue` 实例**。请在循环内提取字段或调用 `.copy()`；若需要高频零分配遍历，可直接实例化对应迭代器（如 `PercentileIterator`）并在每次遍历前调用 `.reset(histogram)`。

```kotlin
import io.github.dsqrwym.hdrhistogram.iterators.PercentileIterator

// 便捷 Iterable（循环内直接读取字段，不要把 step 引用直接存进集合）
for (step in histogram.linearBucketValues(valueUnitsPerBucket = 10_000L)) {
    println("<= ${step.valueIteratedTo}: +${step.countAddedInThisIterationStep}")
}

// 零分配复用具体迭代器
val iterator = PercentileIterator(histogram, percentileTicksPerHalfDistance = 5)
while (iterator.hasNext()) {
    val v = iterator.next()
    println("p${v.percentileLevelIteratedTo} = ${v.valueIteratedTo}")
}

// 导出官方 .hgrm 文本或 CSV 格式（可直接导入 HdrHistogram Plotter）
val hgrmText = histogram.outputPercentileDistribution(
    percentileTicksPerHalfDistance = 5,
    outputValueUnitScalingRatio = 1_000.0, // 例如将 ns 缩放为 µs 输出
    useCsvFormat = false,
)
```

### 6. V2 二进制与 Base64 编解码

输出与官方 Java 版 `HdrHistogram` 的 V2 格式完全互通（`encodeIntoByteBuffer`、`encodeIntoCompressedByteBuffer`、`decodeFromCompressedByteBuffer`）：

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram

// V2 zlib 压缩 + Base64 字符串
val encodedBase64: String = histogram.encodeToCompressedBase64()
val decodedFromBase64: Histogram = Histogram.decodeFromCompressedBase64(encodedBase64)

// 无压缩或 zlib 压缩 V2 ByteArray
val rawBytes: ByteArray = histogram.encodeToByteArray()
val compressedBytes: ByteArray = histogram.encodeToCompressedByteArray()
val restored: Histogram = Histogram.decodeFromCompressedByteArray(compressedBytes)
```

---

## 核心特性

- **空间恒定、热路径零堆分配**：底层计数数组在构造时一次性分配；`recordValue`、`recordValueWithExpectedInterval`、`add`、`stdDeviation`、`reset`、复用容器的 `Recorder` 快照与复用迭代器在稳态下均为 0 B/op 堆分配。
- **无分支位运算寻址**：通过 `countLeadingZeroBits()` 与位掩码直接计算桶和子桶索引，热路径无分支预测惩罚。
- **双模式并发支持**：
  - `Recorder`：基于 `WriterReaderPhaser` 的双缓冲采集器（并发平台使用 `AtomicHistogram` 双缓冲，JS/WasmJS 单线程平台使用 `Histogram` 双缓冲切换）。
  - `AtomicHistogram`：基于 `AtomicLongArray` 的无锁并发写入直方图。
- **对齐官方工具链与完整统计功能**：
  - 只读视图接口 `HistogramSnapshot`（`totalCount`、`minValue`、`minNonZeroValue`、`maxValue`、`mean`、`stdDeviation`、`valueAtPercentile`、`countAtValue`、`countAtIndex`）。
  - 协调遗漏校正：支持录制期校正与事后校正。
  - 全部 5 种官方迭代器（`recordedValues`、`allValues`、`percentiles`、`linearBucketValues`、`logarithmicBucketValues`）。
  - 官方 `.hgrm` 文本与 CSV 分布输出（`outputPercentileDistribution`）。
  - 官方 V2 无压缩、zlib 压缩二进制与 Base64 编解码，可与 Java 版 `HdrHistogram` 双向互通；底层内置零依赖跨平台 zlib（`PureKotlinZlib` + 各平台原生绑定）。
- **依赖干净**：`commonMain` 仅依赖 Kotlin 标准库（`kotlinx-atomicfu` 仅作用域在 `concurrentMain`）。

---

## 架构与 API 说明

```mermaid
classDiagram
    direction TB
    class HistogramSnapshot {
        <<interface>>
        +totalCount: Long
        +minValue: Long
        +minNonZeroValue: Long
        +maxValue: Long
        +mean: Double
        +stdDeviation: Double
        +countAtIndex(index: Int) Long
        +countAtValue(value: Long) Long
        +valueAtPercentile(percentile: Double) Long
    }

    class HistogramCoreAlg {
        <<abstract>>
        +lowestDiscernibleValue: Long
        +highestTrackableValue: Long
        +highestRecordableValue: Long
        +numberOfSignificantValueDigits: Int
        +estimatedFootprintInBytes: Long
        +add(other: HistogramCoreAlg)
        +reset()
        +copy() HistogramCoreAlg
        +copyInto(target: HistogramCoreAlg)
        +copyCorrectedForCoordinatedOmission(...)
        +recordedValues() Iterable
        +percentiles(...) Iterable
        +outputPercentileDistribution(...)
        +encodeToByteArray() ByteArray
        +encodeToCompressedBase64(...) String
    }

    class Histogram {
        +recordValue(value: Long, count: Long)
        +recordValueWithExpectedInterval(...)
        +decodeFromByteArray(...) Histogram$
        +decodeFromCompressedByteArray(...) Histogram$
        +decodeFromCompressedBase64(...) Histogram$
    }

    class AtomicHistogram {
        +recordValue(value: Long, count: Long)
        +recordValueWithExpectedInterval(...)
        +decodeFromByteArray(...) AtomicHistogram$
        +decodeFromCompressedByteArray(...) AtomicHistogram$
        +decodeFromCompressedBase64(...) AtomicHistogram$
    }

    class Recorder {
        +recordValue(value: Long, count: Long)
        +recordValueWithExpectedInterval(...)
        +getIntervalHistogram(histogramToRecycle: Histogram?) Histogram
    }

    HistogramSnapshot <|.. Histogram
    HistogramSnapshot <|.. AtomicHistogram
    HistogramCoreAlg <|-- Histogram
    HistogramCoreAlg <|-- AtomicHistogram
    Recorder ..> Histogram : 返回区间快照
    Recorder ..> AtomicHistogram : 并发平台内部缓冲
```

- **`Histogram`**：非线程安全，适合单线程采集、离线分析与区间聚合。
- **`AtomicHistogram`**：无锁原子写入，适合多线程直接并发累加。
- **`Recorder`**：推荐用于持续高并发写入 + 后台定期汇报；写者无阻塞写入活跃缓冲，读者定时翻转相位取出区间直方图。
- **`HistogramSnapshot`**：`Histogram` 与 `AtomicHistogram` 共享的只读查询接口。

---

## 支持平台

| 平台 Target | 运行时 / 架构 | 并发与压缩实现 |
| :--- | :--- | :--- |
| **JVM** | Java 11+ | `AtomicLongArray` + `Thread.onSpinWait()` + `WriterReaderPhaser`；`java.util.zip` |
| **Android** | Android 7.0+ (API 24+) | `AtomicLongArray` + `WriterReaderPhaser`；兼容 API 1 的 `java.util.zip` `ByteArray` 接口 |
| **Linux x64** | Kotlin/Native | 原子操作 + `kmp_cpu_relax()`（`pause` cinterop）+ `WriterReaderPhaser`；运行期 `dlopen`/`dlsym` 动态探测 `libz` 并回退到 `PureKotlinZlib` |
| **iOS** | `iosArm64`, `iosSimulatorArm64` | 原子操作 + `WriterReaderPhaser`；`platform.zlib` |
| **WasmJS** | Node.js / 浏览器 | 单线程双缓冲 `Recorder`；`PureKotlinZlib` |
| **JS** | Node.js / 浏览器 | 单线程双缓冲 `Recorder`；`PureKotlinZlib` |

---

## 性能与测试摘要

在相同机器与配置下（AMD Ryzen 5 7530U、GraalVM CE 25.0.2、Node.js v24.15.0，`2026-12-03` 实测）与官方 Java 库 `org.hdrhistogram:HdrHistogram:2.2.2` 对标。**核心结论：JVM 上整体表现不差于官方 Java 实现，热路径稳态零堆分配，在直接遍历/合入底层数组的场景表现更优；Web 端 WasmJS 相比 JS 具有量级优势。**

| 测试场景 (JVM) | 官方 Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | 说明 |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` *(官方 1:1 写入吞吐)* | 267.94M ± 68.11M ops/s | 290.43M ± 23.50M ops/s | 持平 |
| `recordVarying` *(微秒至毫秒长尾写入)* | 258.05M ± 71.05M ops/s | 259.28M ± 40.67M ops/s | 持平 |
| `rawRecordingLatency` *(官方 1:1 写入延迟)* | 3.510 ± 0.175 ns | 3.471 ± 0.431 ns | 持平 |
| `getP99` | 3,418.36 ± 87.96 ns | 1,730.93 ± 80.20 ns | 不差于官方 |
| `getMean` | 87.12 ± 4.87 µs | 19.59 ± 17.51 µs | 更快（直接扫描数组） |
| `mergeSameLayout` | 38.58 ± 0.75 µs | 10.84 ± 0.30 µs | 更快（直接逐槽累加） |
| `reset` | 2.158 ± 0.106 µs | 2.640 ± 0.074 µs | 持平 |

- **零 GC 分配**：基于 `ThreadMXBean` 验证，`Histogram.recordValue`、`Recorder.getIntervalHistogram`（复用容器）、`Histogram.add`（同布局）、`recordValueWithExpectedInterval`、`stdDeviation` 及复用迭代器稳态堆分配均为 `0 B/op`。
- **KMP 跨平台**：WasmJS 在 `rawRecordingSpeed` / `rawRecordingLatency` 达到 `104.42M ops/s`（`9.13 ns`），JS 为 `5.48M ops/s`（`185.15 ns`）。
- **测试覆盖（`2026-12-03`）**：本机 `jvmTest`（192）、`jsNodeTest`（133）、`wasmJsNodeTest`（129）、`testAndroidHostTest`（129）全部通过（含 10 组针对官方 Java `HdrHistogram 2.2.2` 的差分对拍测试）；`linuxX64Test` 与 `iosSimulatorArm64Test` 由 CI 矩阵执行验证。

完整基准数据与复现命令请看 **[BENCHMARKS.zh-CN.md](BENCHMARKS.zh-CN.md)**，版本变更请看 **[CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md)**。

```bash
# 运行本机全平台单元测试（Linux / iOS 目标在对应宿主环境或 CI 运行）
./gradlew :library:jvmTest :library:jsNodeTest :library:wasmJsNodeTest :library:testAndroidHostTest
```

---

## 相关文档与开源协议

- [版本更新记录 (CHANGELOG)](CHANGELOG.zh-CN.md) | [基准测试报告 (BENCHMARKS)](BENCHMARKS.zh-CN.md)
- 基于 [Apache License 2.0](LICENSE) 开源。
- 核心算法与数据结构源自 [Gil Tene](https://github.com/giltene) 的 [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram)。
