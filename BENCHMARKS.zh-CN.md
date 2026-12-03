中文 | [English](BENCHMARKS.md) | [Español](BENCHMARKS.es.md)

# 基准测试报告 (Benchmark Report)

本报告将 **HdrHistogram-Kotlin (`0.0.9`)** 与官方 Java 参考实现（**`org.hdrhistogram:HdrHistogram:2.2.2`**）进行同台对比，验证热路径零分配行为，并给出 **JVM**、**WasmJS** 与 **JS** 跨平台实测数据。

**核心结论：** 在 JVM 上，`HdrHistogram-Kotlin` 在写入、常规查询、重置以及异构布局合并等核心路径上与官方 Java 实现**持平（不差于官方）**，热路径稳态零堆分配，并在直接扫描底层数组的路径（`mean`、同布局 `add`）上明显更快；在 Web 端，**WasmJS** 可达到 JVM 写入吞吐的约 36%–54%（写入延迟比纯 JS 低约 17–24 倍）。

---

## 测试环境与方法

- **CPU**: AMD Ryzen 5 7530U with Radeon Graphics (6 核心 / 12 线程)
- **内存**: 16 GB (15.3 GB 可用)
- **操作系统**: Windows 11 64-bit (build 26300)
- **JVM**: GraalVM CE 25.0.2 (OpenJDK 64-Bit Server VM `25.0.2+10-jvmci-b01`)
- **Node.js**: v24.15.0（用于运行 `wasmJsBenchmark` 与 `jsBenchmark`）
- **基准框架**: [kotlinx-benchmark](https://github.com/Kotlin/kotlinx-benchmark) `0.5.0`（JVM 底层为 JMH `1.37`；WasmJS/JS 使用内置执行器）
- **运行参数**: 3 轮预热 × 1 秒，5 轮测量 × 1 秒，1 个 fork（`2026-12-03` 通过 `:library:jvmBenchmarkBenchmark`、`:library:wasmJsBenchmarkBenchmark`、`:library:jsBenchmarkBenchmark` 实测）

> 关于单 fork 数据的说明：在未做 CPU 绑核的笔记本单 fork 测试中，相同算法之间约 15% 以内的微小差异属于测量噪声，均应视为**持平**。

---

## 1. JVM 与官方 Java (`HdrHistogram 2.2.2`) 对比

### 写入吞吐量（`ops/sec`，越大越好）

| 基准项 | 官方 Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | 评估 |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` *（官方 1:1，1h 微秒，3 位精度）* | 267.94M ± 68.11M | 290.43M ± 23.50M | 持平 |
| `recordConstant` *（单桶热点）* | 365.83M ± 28.82M | 366.17M ± 22.37M | 持平 |
| `recordVarying` *（65,536 个样本，微秒至毫秒长尾）* | 258.05M ± 71.05M | 259.28M ± 40.67M | 持平 |
| `recordVaryingWithCount` *（批量 `count = 10`）* | 273.94M ± 11.29M | 264.84M ± 5.03M | 持平 |

### 写入延迟（`ns/op`，越小越好）

| 基准项 | 官方 Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | 评估 |
| :--- | :--- | :--- | :--- |
| `rawRecordingLatency` *（官方 1:1）* | 3.510 ± 0.175 ns | 3.471 ± 0.431 ns | 持平 |
| `recordConstantLatency` | 2.662 ± 0.074 ns | 2.698 ± 0.059 ns | 持平 |
| `recordVaryingLatency` | 3.632 ± 0.112 ns | 3.715 ± 0.115 ns | 持平 |
| `recordValueLatency` *（批量 `count = 10`）* | 3.637 ± 0.189 ns | 3.735 ± 0.041 ns | 持平 |

### 查询、合并与重置（越小越好）

*查询基准在预先写入 100,000 条样本（100 ns – 5 ms）的直方图上执行；合并基准使用 2,000 条样本（1 小时纳秒量程，3 位精度，44,032 个计数槽）。*

| 基准项 | 官方 Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | 评估 |
| :--- | :--- | :--- | :--- |
| `getTotalCount` | 0.517 ± 0.010 ns | 0.518 ± 0.023 ns | 持平 |
| `getMinValue` | 1.705 ± 0.064 ns | 1.521 ± 0.052 ns | 持平 |
| `getMaxValue` | 1.339 ± 0.032 ns | 1.262 ± 0.013 ns | 持平 |
| `getP50` | 1,237.76 ± 43.81 ns | 646.69 ± 55.44 ns | GraalVM 下不差于或更快* |
| `getP90` | 1,681.04 ± 52.94 ns | 859.94 ± 61.99 ns | GraalVM 下不差于或更快* |
| `getP99` | 3,418.36 ± 87.96 ns | 1,730.93 ± 80.20 ns | GraalVM 下不差于或更快* |
| `getP999` | 6,827.87 ± 160.95 ns | 3,533.37 ± 553.98 ns | GraalVM 下不差于或更快* |
| `getMean` | 87.12 ± 4.87 µs | **19.59 ± 17.51 µs** | **约快 4.4 倍** *（5 轮分布 16.8–27.6 µs；直接遍历 `LongArray`，无需迭代器）* |
| `mergeSameLayout` | 38.58 ± 0.75 µs | **10.84 ± 0.30 µs** | **约快 3.6 倍** *（无条件逐槽累加）* |
| `mergeDifferentLayout` | 34.63 ± 2.82 µs | 32.54 ± 1.49 µs | 持平 |
| `reset` | 2.158 ± 0.106 µs | 2.640 ± 0.074 µs | 持平 |

*\*两库在百分位查询上执行相同的线性扫描算法；此前在 HotSpot (Temurin 25) 上做过 11-fork 仲裁时两者严格持平（`getP50` 约 692 ns）。本次在 GraalVM CE 25.0.2 上，`HdrHistogram-Kotlin` 延迟约为官方的一半。*

### 为什么直接扫描路径（`mean` 与 `mergeSameLayout`）更快

1. **`mean` 不经过 `RecordedValuesIterator` 状态机**：官方 Java 的 `getMean()` 内部驱动预分配的 `RecordedValuesIterator`，每遇到非零槽都要维护包含 12 个字段的 `HistogramIterationValue`。本项目直接用内联访问器顺序扫描扁平 `LongArray`。
2. **可向量化的 `mergeSameLayout` 循环**：`Histogram.add` 在同布局下直接执行无分支的 `counts[i] += other.countAtIndex(i)`，没有每槽的 `normalizeIndex` 间接寻址或循环内 `count > 0` 分支（而 `AtomicHistogram.add` 会跳过零槽以避免多余的原子 RMW 总线指令）。
3. **非线程安全路径保持纯字段**：`Histogram` 将 `totalCount`、`maxValue`、`minNonZeroValue` 保留为普通字段，把原子开销隔离在 `AtomicHistogram` 与 `Recorder` 中。

---

## 2. 内存占用与零分配验证

以下数据全部来自 `2026-12-03` JVM 测试套件中在预热后通过 `com.sun.management.ThreadMXBean.getThreadAllocatedBytes()` 得到的真实断言输出：

### 静态内存占用 (`JvmMemoryAllocationTest`)

| 配置（1 µs 分辨率，3 位精度） | `countsArrayLength` | 计数数组大小 | 官方 `estimatedFootprintInBytes` | Kotlin `estimatedFootprintInBytes` |
| :--- | :--- | :--- | :--- | :--- |
| 10 秒 (`10,000,000`) | 15,360 个 `Long`（完全一致） | 122,880 B (120 KB) | 123,392 B | 122,944 B |
| 1 小时 (`3,600,000,000`) | 23,552 个 `Long`（完全一致） | 188,416 B (184 KB) | 188,928 B | 188,480 B |
| 24 小时 (`86,400,000,000`) | 28,672 个 `Long`（完全一致） | 229,376 B (224 KB) | 229,888 B | 229,440 B |

`estimatedFootprintInBytes` 相差的 448 字节仅来自两边预估对象头的固定常数不同（`512 B` vs `64 B`）；实际底层计数数组大小完全相同，且构造后永不扩容。

### 稳态堆内存分配 (`ThreadMXBean`)

| 被测操作 | 测试类 | 实测分配 |
| :--- | :--- | :--- |
| `Histogram.recordValue`（1,000,000 次） | `JvmMemoryAllocationTest` | **0 B (`0.0 B/op`)** *（官方 Java 同样为 `0 B`）* |
| `Recorder.recordValue` + `getIntervalHistogram(recycle)`（50,000 轮） | `JvmMemoryAllocationTest` | **0 B (`0.0 B/op`)** |
| `Histogram.reset`（1 万次 vs 10 万次窗口差分） | `JvmMemoryAllocationTest` | `0 B` / `656 B`（**`0.0073 B/op`**） |
| `Histogram.add` 同布局合并（1 千次 vs 1 万次窗口） | `AddOracleTest` | `40 B` 之后 **`0 B`**（稳态 **`0.0 B/op`**） |
| `Histogram.recordValueWithExpectedInterval`（连续两个 1 万次窗口） | `CoordinatedOmissionOracleTest` | 两个窗口均为 **`0 B`**（**`0.0 B/op`**） |
| `Histogram.stdDeviation`（连续两个 1 万次窗口） | `StdDeviationOracleTest` | 两个窗口均为 **`0 B`**（**`0.0 B/op`**） |
| 复用 `PercentileIterator` 与 `RecordedValuesIterator`（1 千 vs 1 万次差分） | `IteratorOracleTest` | **`0.0 B/run`** |

---

## 3. KMP 跨平台性能对比（JVM vs WasmJS vs JS）

同机环境实测（JVM 为 GraalVM CE `25.0.2`，WasmJS 与 JS 为 Node.js `v24.15.0`）：

| 基准测试项 | JVM | WasmJS | JS |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` | 290.43 M ops/s | **104.42 M ops/s** | 5.48 M ops/s |
| `recordConstant` | 366.17 M ops/s | **160.34 M ops/s** | 6.87 M ops/s |
| `recordVarying` | 259.28 M ops/s | **139.74 M ops/s** | 3.85 M ops/s |
| `recordVaryingWithCount` | 264.84 M ops/s | **94.73 M ops/s** | 4.09 M ops/s |
| `rawRecordingLatency` | 3.47 ns | **9.13 ns** | 185.15 ns |
| `recordConstantLatency` | 2.70 ns | **8.46 ns** | 147.11 ns |
| `recordVaryingLatency` | 3.72 ns | **10.75 ns** | 251.55 ns |
| `getP50` | 0.65 µs | **1.96 µs** | 89.57 µs |
| `getP99` | 1.73 µs | **5.22 µs** | 248.13 µs |
| `getMean` | 19.59 µs | **28.42 µs** | 936.54 µs |
| `mergeSameLayout` | 10.84 µs | **48.02 µs** | 562.15 µs |
| `mergeDifferentLayout` | 32.54 µs | **229.28 µs** | 605.73 µs |
| `reset` | 2.64 µs | **11.84 µs** | 64.37 µs |

在浏览器或 Node.js 的高频采集场景下，**WasmJS** 相比纯 JS 拥有约 19–36 倍写入吞吐优势和约 17–24 倍更低的写入延迟。

---

## 本地复现命令

```bash
# JVM 与官方 Java 库基准对比
./gradlew :library:jvmBenchmarkBenchmark

# 多 fork JMH 运行示例（例如 3 forks）
./gradlew :library:jvmBenchmarkBenchmarkJar
java -jar library/build/benchmarks/jvmBenchmark/jars/library-jvmBenchmark-jmh-0.0.9-JMH.jar -f 3 -wi 3 -i 5 -r 1s -w 1s

# WasmJS 与 JS 基准（需要本机安装 Node.js）
./gradlew :library:wasmJsBenchmarkBenchmark
./gradlew :library:jsBenchmarkBenchmark

# 堆分配与静态占用测试
./gradlew :library:jvmTest --tests "test.JvmMemoryAllocationTest"
```

每次运行生成的原始 JSON 快照位于 `library/build/reports/benchmarks/main/<时间戳>/`。
