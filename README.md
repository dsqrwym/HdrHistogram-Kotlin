English | [中文](README.zh-CN.md) | [Español](README.es.md)

# HdrHistogram-Kotlin

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg?logo=kotlin)](https://kotlinlang.org)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-orange.svg?logo=kotlin)](https://kotlinlang.org/docs/multiplatform.html)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](http://www.apache.org/licenses/LICENSE-2.0)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.dsqrwym/hdrhistogram-kotlin.svg)](https://central.sonatype.com/artifact/io.github.dsqrwym/hdrhistogram-kotlin)

**HdrHistogram-Kotlin** is a [Kotlin Multiplatform (KMP)](https://kotlinlang.org/docs/multiplatform.html) implementation of Gil Tene's [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram), tracking integer value distributions across high dynamic ranges with configurable relative precision (0–5 significant digits).

It brings the core HdrHistogram feature set to JVM, Android, iOS, Linux x64, WasmJS, and JS with zero third-party runtime dependencies in `commonMain`, matching the behavior and throughput of the official Java library.

---

## Table of Contents

- [Installation](#installation)
- [Quick Start](#quick-start)
  - [1. Single-Threaded Histogram (`Histogram`)](#1-single-threaded-histogram-histogram)
  - [2. Concurrent Interval Recording (`Recorder`)](#2-concurrent-interval-recording-recorder)
  - [3. Lock-Free Multi-Threaded Histogram (`AtomicHistogram`)](#3-lock-free-multi-threaded-histogram-atomichistogram)
  - [4. Coordinated Omission Correction](#4-coordinated-omission-correction)
  - [5. Iterators & `.hgrm` Export](#5-iterators--hgrm-export)
  - [6. V2 Binary & Base64 Serialization](#6-v2-binary--base64-serialization)
- [Core Features](#core-features)
- [API & Architecture](#api--architecture)
- [Supported Platforms](#supported-platforms)
- [Performance & Verification Summary](#performance--verification-summary)
- [Links & License](#links--license)

---

## Installation

Add the dependency in `build.gradle.kts`:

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

## Quick Start

### 1. Single-Threaded Histogram (`Histogram`)

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram

// Track values from 1 ns up to 1 hour with 3 significant digits (0.1% relative precision)
val histogram = Histogram(
    lowestDiscernibleValue = 1L,
    highestTrackableValue = 3_600_000_000_000L,
    numberOfSignificantValueDigits = 3,
)

histogram.recordValue(1_500L)
histogram.recordValue(25_000L)
histogram.recordValue(100_000L, count = 10L)

println("Count:  ${histogram.totalCount}")
println("Min:    ${histogram.minValue} ns (min non-zero: ${histogram.minNonZeroValue} ns)")
println("Max:    ${histogram.maxValue} ns")
println("Mean:   ${histogram.mean} ns, StdDev: ${histogram.stdDeviation} ns")
println("P50:    ${histogram.valueAtPercentile(50.0)} ns")
println("P99:    ${histogram.valueAtPercentile(99.0)} ns")
println("P99.9:  ${histogram.valueAtPercentile(99.9)} ns")

histogram.reset()
```

> **Range & Percentile Contracts:** Because counts are allocated in full buckets, the physical upper bound is `highestRecordableValue` (typically slightly above `highestTrackableValue`), matching Java/.NET/JS/Python/Rust. `countAtValue` returns `0` beyond `highestRecordableValue`. Out-of-range percentiles clamp to `[0.0, 100.0]`, and `Double.NaN` throws `IllegalArgumentException`.

### 2. Concurrent Interval Recording (`Recorder`)

`Recorder` does not require coroutines or any threading framework—call `recordValue` from any producer thread/coroutine and poll `getIntervalHistogram` periodically from a reporting loop:

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.Recorder

val recorder = Recorder(
    lowestDiscernibleValue = 1_000L,          // 1 µs
    highestTrackableValue = 60_000_000_000L,  // 60 s
    numberOfSignificantValueDigits = 3,
)

// Producer threads / workers
fun onRequestFinished(latencyNs: Long) {
    recorder.recordValue(latencyNs)
}

// Reporting loop (pass the previous Histogram back to reuse it with zero GC allocation)
var recycled: Histogram? = null
fun reportInterval() {
    recycled = recorder.getIntervalHistogram(recycled)
    println("Interval count=${recycled!!.totalCount}, p99=${recycled!!.valueAtPercentile(99.0)} ns")
}
```

> `histogramToRecycle` must match the `Recorder`'s configuration; mismatches throw `IllegalArgumentException` before resetting the histogram or flipping phases.

### 3. Lock-Free Multi-Threaded Histogram (`AtomicHistogram`)

```kotlin
import io.github.dsqrwym.hdrhistogram.AtomicHistogram

val atomicHistogram = AtomicHistogram(
    lowestDiscernibleValue = 1L,
    highestTrackableValue = 10_000_000L,
    numberOfSignificantValueDigits = 3,
)

// Safe to call concurrently from multiple threads
atomicHistogram.recordValue(12_345L)
```

> `AtomicHistogram` guarantees thread-safe concurrent writes, but queries (`valueAtPercentile`, `mean`, iteration) are **not** globally atomic across buckets while writers are active. Use `Recorder` whenever you need consistent interval snapshots under concurrent writes.

### 4. Coordinated Omission Correction

Use **either** at-recording correction **or** post-hoc correction (never both on the same samples):

```kotlin
// Option A: at recording time (available on Histogram, AtomicHistogram, and Recorder)
histogram.recordValueWithExpectedInterval(
    value = latencyNs,
    expectedIntervalBetweenValueSamples = 1_000_000L, // e.g., 1 ms expected cadence
)

// Option B: post-hoc correction on an uncorrected histogram
val corrected = rawHistogram.copyCorrectedForCoordinatedOmission(
    expectedIntervalBetweenValueSamples = 1_000_000L,
)
```

### 5. Iterators & `.hgrm` Export

All five iterators (`recordedValues`, `allValues`, `percentiles`, `linearBucketValues`, `logarithmicBucketValues`) reuse a single `HistogramIterationValue` instance across steps. Extract fields inside the loop or call `.copy()` if retaining items; for zero-GC repeated reporting, keep a concrete iterator (e.g., `PercentileIterator`) and call `.reset(histogram)`.

```kotlin
import io.github.dsqrwym.hdrhistogram.iterators.PercentileIterator

// Convenience Iterable (extract fields inside the loop; value object is reused in place)
for (step in histogram.linearBucketValues(valueUnitsPerBucket = 10_000L)) {
    println("<= ${step.valueIteratedTo}: +${step.countAddedInThisIterationStep}")
}

// Zero-allocation reusable iterator
val iterator = PercentileIterator(histogram, percentileTicksPerHalfDistance = 5)
while (iterator.hasNext()) {
    val v = iterator.next()
    println("p${v.percentileLevelIteratedTo} = ${v.valueIteratedTo}")
}

// Official .hgrm text or CSV format (compatible with HdrHistogram Plotter)
val hgrmText = histogram.outputPercentileDistribution(
    percentileTicksPerHalfDistance = 5,
    outputValueUnitScalingRatio = 1_000.0, // e.g. ns -> µs
    useCsvFormat = false,
)
```

### 6. V2 Binary & Base64 Serialization

Fully compatible with official Java `HdrHistogram` V2 formats (`encodeIntoByteBuffer`, `encodeIntoCompressedByteBuffer`, `decodeFromCompressedByteBuffer`):

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram

// Compressed V2 Base64 (compact, interoperable with Java toString/fromString tooling)
val encodedBase64: String = histogram.encodeToCompressedBase64()
val decodedFromBase64: Histogram = Histogram.decodeFromCompressedBase64(encodedBase64)

// Raw uncompressed or zlib-compressed V2 ByteArrays
val rawBytes: ByteArray = histogram.encodeToByteArray()
val compressedBytes: ByteArray = histogram.encodeToCompressedByteArray()
val restored: Histogram = Histogram.decodeFromCompressedByteArray(compressedBytes)
```

---

## Core Features

- **Constant Space, Allocation-Free Hot Paths**: Fixed backing array sized at construction; `recordValue`, `recordValueWithExpectedInterval`, `add`, `stdDeviation`, `reset`, recycled `Recorder` snapshots, and reused iterators allocate zero heap memory in steady state.
- **Branchless Bucket Addressing**: Uses `countLeadingZeroBits()` and bitmasks to map values to buckets without conditional branches.
- **Concurrency Models**:
  - `Recorder`: Double-buffered interval collector backed by `WriterReaderPhaser` (`AtomicHistogram` on concurrent targets, `Histogram` swap on single-threaded JS/WasmJS).
  - `AtomicHistogram`: Lock-free atomic writes backed by `AtomicLongArray`.
- **Official Analytics & Tooling Parity**:
  - Read-only `HistogramSnapshot` query surface (`totalCount`, `minValue`, `minNonZeroValue`, `maxValue`, `mean`, `stdDeviation`, `valueAtPercentile`, `countAtValue`, `countAtIndex`).
  - Coordinated omission correction both at recording time and post-hoc.
  - All five official iterators (`recordedValues`, `allValues`, `percentiles`, `linearBucketValues`, `logarithmicBucketValues`).
  - Official `.hgrm` plain-text and CSV percentile distribution output (`outputPercentileDistribution`).
  - Official V2 uncompressed & zlib-compressed binary and Base64 serialization, interoperable with Java `HdrHistogram`, backed by a built-in zero-dependency zlib layer (`PureKotlinZlib` + native platform bindings).
- **Clean Dependency Graph**: `commonMain` depends only on the Kotlin standard library (`kotlinx-atomicfu` is scoped to `concurrentMain`).

---

## API & Architecture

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
    Recorder ..> Histogram : returns interval
    Recorder ..> AtomicHistogram : concurrent buffer
```

- **`Histogram`**: Non-thread-safe histogram for single-threaded recording, offline analysis, and interval aggregation.
- **`AtomicHistogram`**: Lock-free histogram for concurrent multi-threaded writes.
- **`Recorder`**: Recommended for concurrent producers with periodic reporting; writers record into the active buffer while a single reader swaps intervals without stalling writers.
- **`HistogramSnapshot`**: Read-only contract shared by `Histogram` and `AtomicHistogram`.

---

## Supported Platforms

| Target | Runtime / Architecture | Concurrency & Compression Implementation |
| :--- | :--- | :--- |
| **JVM** | Java 11+ | `AtomicLongArray` + `Thread.onSpinWait()` + `WriterReaderPhaser`; `java.util.zip` |
| **Android** | Android 7.0+ (API 24+) | `AtomicLongArray` + `WriterReaderPhaser`; API 1-safe `java.util.zip` `ByteArray` APIs |
| **Linux x64** | Kotlin/Native | Atomics + `kmp_cpu_relax()` (`pause` cinterop) + `WriterReaderPhaser`; runtime `dlopen`/`dlsym` probe for `libz` with `PureKotlinZlib` fallback |
| **iOS** | `iosArm64`, `iosSimulatorArm64` | Atomics + `WriterReaderPhaser`; `platform.zlib` |
| **WasmJS** | Node.js / Browser | Single-threaded double-buffered `Recorder`; `PureKotlinZlib` |
| **JS** | Node.js / Browser | Single-threaded double-buffered `Recorder`; `PureKotlinZlib` |

---

## Performance & Verification Summary

Benchmarked on `2026-12-03` against official Java `org.hdrhistogram:HdrHistogram:2.2.2` (AMD Ryzen 5 7530U, GraalVM CE 25.0.2, Node.js v24.15.0). **Main finding: `HdrHistogram-Kotlin` delivers parity with the official Java library across recording, queries, resets, and cross-layout merges, zero steady-state heap allocation on hot paths, and strong WebAssembly performance.**

| Workload (JVM) | Official Java (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Summary |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` *(Official 1:1)* | 267.94M ± 68.11M ops/s | 290.43M ± 23.50M ops/s | Parity |
| `recordVarying` *(µs–ms tail)* | 258.05M ± 71.05M ops/s | 259.28M ± 40.67M ops/s | Parity |
| `rawRecordingLatency` *(Official 1:1)* | 3.510 ± 0.175 ns | 3.471 ± 0.431 ns | Parity |
| `getP99` | 3,418.36 ± 87.96 ns | 1,730.93 ± 80.20 ns | On par or faster |
| `getMean` | 87.12 ± 4.87 µs | 19.59 ± 17.51 µs | Faster (direct `LongArray` scan) |
| `mergeSameLayout` | 38.58 ± 0.75 µs | 10.84 ± 0.30 µs | Faster (direct slot sum) |
| `reset` | 2.158 ± 0.106 µs | 2.640 ± 0.074 µs | Parity |

- **Zero Allocation**: `ThreadMXBean` tests confirm `0 B/op` steady-state heap allocation for `Histogram.recordValue`, recycled `Recorder.getIntervalHistogram`, `Histogram.add` (same layout), `recordValueWithExpectedInterval`, `stdDeviation`, and reused iterators.
- **KMP Cross-Platform**: WasmJS reaches `104.42M ops/s` (`9.13 ns`) on `rawRecordingSpeed` / `rawRecordingLatency`, vs `5.48M ops/s` (`185.15 ns`) on plain JS.
- **Test Suite (`2026-12-03`)**: `jvmTest` (`192`), `jsNodeTest` (`133`), `wasmJsNodeTest` (`129`), `testAndroidHostTest` (`129`) all passing locally (including 10 differential oracle suites against Java `HdrHistogram 2.2.2`); `linuxX64Test` and `iosSimulatorArm64Test` run in CI.

See **[BENCHMARKS.md](BENCHMARKS.md)** for full tables and reproduction commands, and **[CHANGELOG.md](CHANGELOG.md)** for release history.

```bash
# Run local tests (on Windows/Linux/macOS; Native targets run on matching hosts/CI)
./gradlew :library:jvmTest :library:jsNodeTest :library:wasmJsNodeTest :library:testAndroidHostTest
```

---

## Links & License

- [Changelog](CHANGELOG.md) | [Benchmark Report](BENCHMARKS.md)
- Licensed under the [Apache License 2.0](LICENSE).
- Algorithms and data structures originate from [Gil Tene](https://github.com/giltene)'s [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram).
