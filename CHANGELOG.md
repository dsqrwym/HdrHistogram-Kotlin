English | [中文](CHANGELOG.zh-CN.md) | [Español](CHANGELOG.es.md)

# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.0.9] - 2026-12-03

### Added
- **Read-only View & Core Utilities**:
  - `HistogramSnapshot` interface implemented by `Histogram` and `AtomicHistogram`.
  - `stdDeviation`, `copy()`, `copyInto(target)`, `equals()`, `hashCode()`, `toString()`, `estimatedFootprintInBytes`, `hasSameLayoutAs(other)`, `nextNonEquivalentValue(value)`, `valuesAreEquivalent(value1, value2)`, `highestRecordableValue`, and `requireRecordable(value)`.
- **Coordinated Omission Correction**:
  - At-recording correction via `recordValueWithExpectedInterval` on `Histogram`, `AtomicHistogram`, and `Recorder` (executed inside a single writer critical section on concurrent targets so samples are never split across intervals).
  - Post-hoc correction via `copyCorrectedForCoordinatedOmission`, `addWhileCorrectingForCoordinatedOmission`, and `copyIntoCorrectedForCoordinatedOmission`.
- **Iterators (`io.github.dsqrwym.hdrhistogram.iterators`)**:
  - All five official iterator types: `RecordedValuesIterator`, `AllValuesIterator`, `PercentileIterator`, `LinearIterator`, and `LogarithmicIterator`, backed by `AbstractHistogramIterator` (`reset()` for zero-allocation reuse) and `HistogramIterationValue`.
  - Convenience `Iterable` factories on `HistogramCoreAlg`: `recordedValues()`, `allValues()`, `percentiles()`, `linearBucketValues()`, and `logarithmicBucketValues()`.
- **`.hgrm` Percentile Distribution Output**:
  - `outputPercentileDistribution(...)` supporting both aligned plain-text `.hgrm` (with summary footer) and CSV output compatible with the official HdrHistogram Plotter.
- **Official V2 Binary & Base64 Serialization**:
  - Uncompressed V2 encoding/decoding (40-byte big-endian header + TLZE / ZigZag-LEB128-64b9B payload): `neededByteArrayCapacity`, `encodeIntoByteArray`, `encodeToByteArray`, and `decodeFromByteArray` on `Histogram` / `AtomicHistogram`.
  - Zlib-compressed V2 binary and Base64 encoding/decoding: `encodeIntoCompressedByteArray`, `encodeToCompressedByteArray`, `encodeToCompressedBase64`, `decodeFromCompressedByteArray`, and `decodeFromCompressedBase64`.
  - Zero-dependency cross-platform zlib layer: JVM and Android (`java.util.zip` using API 1-safe `ByteArray` methods), iOS (`platform.zlib`), Linux x64 (dynamic `dlopen`/`dlsym` probe for `libz.so.1`/`libz.so` without `-lz` link dependency, falling back to `PureKotlinZlib`), and JS / WasmJS (pure Kotlin RFC 1950/1951 `PureKotlinZlib`).
- **Verification**:
  - Added differential oracle tests against official Java `org.hdrhistogram:HdrHistogram:2.2.2` for merging, equality, copying, range boundaries, standard deviation, coordinated omission, iterators, `.hgrm` formatting, and uncompressed/compressed V2 & Base64 encoding, plus Linux zlib and `PureKotlinZlib` tests.

### Changed
- **Clean `commonMain` Dependencies**: Removed leaked `kotlinx-benchmark-runtime` and unused `buffer` dependencies from `commonMain`, leaving `commonMain` free of third-party runtime dependencies.
- **Official Semantics Alignment**:
  - Aligned `add`, `equals`, `hashCode`, `minNonZeroValue`, and `highestRecordableValue` bounds with official HdrHistogram semantics.
  - Clamped out-of-range percentile lookups to `[0.0, 100.0]` instead of throwing (explicitly rejecting `Double.NaN`).
  - Exposed `lowestDiscernibleValue`, `highestTrackableValue`, and `numberOfSignificantValueDigits` on `Recorder`.
- **Toolchain & Source Sets**: Updated Kotlin to `2.4.21` and split platform source sets into `jvmMain`, `androidMain`, `iosMain`, `linuxMain`, `jsMain`, and `wasmJsMain`.

### Fixed
- Ignored sub-unit values (`<= unitMagnitudeMask`) when tracking `minNonZeroValue` across `Histogram`, `AtomicHistogram`, and cross-layout merges.
- Validated recycled `Histogram` configuration in `Recorder.getIntervalHistogram(histogramToRecycle)` before resetting the recycled instance or flipping phases.

## [0.0.2] - 2026-09-29

### Added
- Double-buffered concurrent `Recorder` built on `WriterReaderPhaser` (wait-free writer path on concurrent targets; double-buffered single-thread implementation on JS/WasmJS) with interval histogram recycling.
- `linuxX64` cinterop CPU relax (`pause`/`yield`) support.

### Fixed
- Fixed Maven Central publishing failures caused by the `atomicfu` plugin and AGP `withJava` configuration.

## [0.0.1] - 2026-09-25

### Added
- Initial Kotlin Multiplatform MVP release featuring `HistogramCoreAlg`, single-threaded `Histogram`, and lock-free `AtomicHistogram` across JVM, Android, iOS, Linux x64, JS, and WasmJS.

[0.0.9]: https://github.com/dsqrwym/HdrHistogram-Kotlin/compare/0b657b3...v0.0.9
[0.0.2]: https://central.sonatype.com/artifact/io.github.dsqrwym/hdrhistogram-kotlin/0.0.2
[0.0.1]: https://github.com/dsqrwym/HdrHistogram-Kotlin/releases/tag/v0.0.1
