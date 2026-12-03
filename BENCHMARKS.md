English | [中文](BENCHMARKS.zh-CN.md) | [Español](BENCHMARKS.es.md)

# Benchmark Report

This report compares **HdrHistogram-Kotlin (`0.0.9`)** against the official Java reference library (**`org.hdrhistogram:HdrHistogram:2.2.2`**), verifies zero-allocation behavior on hot paths, and measures KMP target performance across **JVM**, **WasmJS**, and **JS**.

**Key takeaway:** On JVM, `HdrHistogram-Kotlin` matches the official Java implementation across recording, scalar queries, resets, and cross-layout merges, achieves zero steady-state heap allocation on hot paths, and outperforms on direct backing-array scans (`mean`, same-layout `add`). On Web targets, **WasmJS** delivers ~36–54% of JVM recording throughput (~17x–24x lower write latency than JS).

---

## Test Environment & Methodology

- **CPU**: AMD Ryzen 5 7530U with Radeon Graphics (6 cores / 12 threads)
- **RAM**: 16 GB (15.3 GB usable)
- **OS**: Windows 11 64-bit (build 26300)
- **JVM**: GraalVM CE 25.0.2 (OpenJDK 64-Bit Server VM `25.0.2+10-jvmci-b01`)
- **Node.js**: v24.15.0 (used for `wasmJsBenchmark` and `jsBenchmark`)
- **Framework**: [kotlinx-benchmark](https://github.com/Kotlin/kotlinx-benchmark) `0.5.0` (JMH `1.37` on JVM; built-in executor on WasmJS/JS)
- **Run parameters**: 3 warm-up iterations × 1 s, 5 measurement iterations × 1 s, 1 fork (freshly run on `2026-12-03` via Gradle tasks `:library:jvmBenchmarkBenchmark`, `:library:wasmJsBenchmarkBenchmark`, `:library:jsBenchmarkBenchmark`)

> Note on reading JMH results: On a single-fork laptop run without CPU pinning, small differences (< ~15%) between identical algorithms are within measurement noise and should be read as **parity**.

---

## 1. JVM vs Official Java (`HdrHistogram 2.2.2`)

### Write Throughput (`ops/sec`, higher is better)

| Benchmark | Official Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Assessment |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` *(Official 1:1, 1h µs, 3 digits)* | 267.94M ± 68.11M | 290.43M ± 23.50M | Parity |
| `recordConstant` *(Single hot bucket)* | 365.83M ± 28.82M | 366.17M ± 22.37M | Parity |
| `recordVarying` *(65,536 values, µs–ms tail)* | 258.05M ± 71.05M | 259.28M ± 40.67M | Parity |
| `recordVaryingWithCount` *(Batch `count = 10`)* | 273.94M ± 11.29M | 264.84M ± 5.03M | Parity |

### Write Latency (`ns/op`, lower is better)

| Benchmark | Official Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Assessment |
| :--- | :--- | :--- | :--- |
| `rawRecordingLatency` *(Official 1:1)* | 3.510 ± 0.175 ns | 3.471 ± 0.431 ns | Parity |
| `recordConstantLatency` | 2.662 ± 0.074 ns | 2.698 ± 0.059 ns | Parity |
| `recordVaryingLatency` | 3.632 ± 0.112 ns | 3.715 ± 0.115 ns | Parity |
| `recordValueLatency` *(Batch `count = 10`)* | 3.637 ± 0.189 ns | 3.735 ± 0.041 ns | Parity |

### Queries, Merge & Reset (lower is better)

*Query benchmarks run on 100,000 pre-recorded samples (100 ns – 5 ms); merge benchmarks run on 2,000 samples (1h ns range, 3 digits, 44,032 count slots).*

| Benchmark | Official Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Assessment |
| :--- | :--- | :--- | :--- |
| `getTotalCount` | 0.517 ± 0.010 ns | 0.518 ± 0.023 ns | Parity |
| `getMinValue` | 1.705 ± 0.064 ns | 1.521 ± 0.052 ns | Parity |
| `getMaxValue` | 1.339 ± 0.032 ns | 1.262 ± 0.013 ns | Parity |
| `getP50` | 1,237.76 ± 43.81 ns | 646.69 ± 55.44 ns | On par or faster on GraalVM* |
| `getP90` | 1,681.04 ± 52.94 ns | 859.94 ± 61.99 ns | On par or faster on GraalVM* |
| `getP99` | 3,418.36 ± 87.96 ns | 1,730.93 ± 80.20 ns | On par or faster on GraalVM* |
| `getP999` | 6,827.87 ± 160.95 ns | 3,533.37 ± 553.98 ns | On par or faster on GraalVM* |
| `getMean` | 87.12 ± 4.87 µs | **19.59 ± 17.51 µs** | **~4.4x faster** *(16.8–27.6 µs across iterations; direct `LongArray` scan vs iterator)* |
| `mergeSameLayout` | 38.58 ± 0.75 µs | **10.84 ± 0.30 µs** | **~3.6x faster** *(unconditional slot-by-slot sum)* |
| `mergeDifferentLayout` | 34.63 ± 2.82 µs | 32.54 ± 1.49 µs | Parity |
| `reset` | 2.158 ± 0.106 µs | 2.640 ± 0.074 µs | Parity |

*\*Both implementations execute the same linear scan for percentile queries; prior 11-fork arbitration on HotSpot (Temurin 25) showed strict parity (~692 ns on `getP50`). On GraalVM CE 25.0.2 in this run, `HdrHistogram-Kotlin` had roughly half the scan latency.*

### Why Direct Scans (`mean` & `mergeSameLayout`) Are Faster

1. **No `RecordedValuesIterator` overhead in `mean`**: The official Java `getMean()` drives a pre-allocated `RecordedValuesIterator`, updating a 12-field `HistogramIterationValue` state machine on every non-empty slot. `HdrHistogram-Kotlin` scans the flat `LongArray` directly via an inline accessor.
2. **Vectorizable `mergeSameLayout` loop**: `Histogram.add` performs an unconditional `counts[i] += other.countAtIndex(i)` without per-slot `normalizeIndex` indirection or a `count > 0` branch inside the loop (while `AtomicHistogram.add` skips zeros to avoid unnecessary atomic RMW instructions).
3. **Plain fields in non-thread-safe `Histogram`**: `Histogram` keeps `totalCount`, `maxValue`, and `minNonZeroValue` as plain fields and isolates atomics in `AtomicHistogram` / `Recorder`.

---

## 2. Memory Footprint & Zero-Allocation Verification

All figures below come directly from the JVM test suite using `com.sun.management.ThreadMXBean.getThreadAllocatedBytes()` after warmup (`2026-12-03`):

### Static Footprint (`JvmMemoryAllocationTest`)

| Configuration (1 µs unit, 3 digits) | `countsArrayLength` | Backing Array Size | Official `estimatedFootprintInBytes` | Kotlin `estimatedFootprintInBytes` |
| :--- | :--- | :--- | :--- | :--- |
| 10 s (`10,000,000`) | 15,360 `Long`s (identical) | 122,880 B (120 KB) | 123,392 B | 122,944 B |
| 1 hour (`3,600,000,000`) | 23,552 `Long`s (identical) | 188,416 B (184 KB) | 188,928 B | 188,480 B |
| 24 hours (`86,400,000,000`) | 28,672 `Long`s (identical) | 229,376 B (224 KB) | 229,888 B | 229,440 B |

The 448-byte difference in `estimatedFootprintInBytes` is solely the fixed object-overhead constant assumed by each library (`512 B` vs `64 B`); the backing array size is identical and never resizes after construction.

### Steady-State Heap Allocation (`ThreadMXBean`)

| Operation Tested | Test Class | Measured Allocation |
| :--- | :--- | :--- |
| `Histogram.recordValue` (1,000,000 calls) | `JvmMemoryAllocationTest` | **0 B (`0.0 B/op`)** *(Official Java: `0 B`)* |
| `Recorder.recordValue` + `getIntervalHistogram(recycle)` (50,000 cycles) | `JvmMemoryAllocationTest` | **0 B (`0.0 B/op`)** |
| `Histogram.reset` (10k vs 100k window delta) | `JvmMemoryAllocationTest` | `0 B` / `656 B` (**`0.0073 B/op`**) |
| `Histogram.add` same-layout (1k vs 10k window) | `AddOracleTest` | `40 B` then **`0 B`** (**`0.0 B/op`** steady state) |
| `Histogram.recordValueWithExpectedInterval` (two 10k windows) | `CoordinatedOmissionOracleTest` | **`0 B`** in both windows (**`0.0 B/op`**) |
| `Histogram.stdDeviation` (two 10k windows) | `StdDeviationOracleTest` | **`0 B`** in both windows (**`0.0 B/op`**) |
| Reused `PercentileIterator` & `RecordedValuesIterator` (1k vs 10k runs) | `IteratorOracleTest` | **`0.0 B/run`** |

---

## 3. KMP Cross-Platform Comparison (JVM vs WasmJS vs JS)

Executed on the same machine with GraalVM CE `25.0.2` (JVM) and Node.js `v24.15.0` (WasmJS & JS):

| Benchmark | JVM | WasmJS | JS |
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

For browser or Node.js workloads with high-frequency recording, **WasmJS** provides ~19x–36x higher recording throughput and ~17x–24x lower write latency than JS.

---

## Reproducing Locally

```bash
# JVM vs Official Java benchmarks
./gradlew :library:jvmBenchmarkBenchmark

# Multi-fork JMH run (example: 3 forks)
./gradlew :library:jvmBenchmarkBenchmarkJar
java -jar library/build/benchmarks/jvmBenchmark/jars/library-jvmBenchmark-jmh-0.0.9-JMH.jar -f 3 -wi 3 -i 5 -r 1s -w 1s

# WasmJS and JS benchmarks (requires Node.js)
./gradlew :library:wasmJsBenchmarkBenchmark
./gradlew :library:jsBenchmarkBenchmark

# Heap allocation and footprint tests
./gradlew :library:jvmTest --tests "test.JvmMemoryAllocationTest"
```

JSON snapshots for every run are written under `library/build/reports/benchmarks/main/<timestamp>/`.
