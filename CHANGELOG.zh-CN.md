中文 | [English](CHANGELOG.md) | [Español](CHANGELOG.es.md)

# 版本更新记录 (Changelog)

本项目所有值得关注的变更都将记录在此文件中。

格式基于 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循[语义化版本规范 (SemVer 2.0.0)](https://semver.org/lang/zh-CN/)。

## [0.0.9] - 2026-12-03

### 新增 (Added)
- **只读视图与核心工具方法**：
  - 新增只读查询接口 `HistogramSnapshot`，由 `Histogram` 与 `AtomicHistogram` 实现。
  - 新增 `stdDeviation`、`copy()`、`copyInto(target)`、`equals()`、`hashCode()`、`toString()`、`estimatedFootprintInBytes`、`hasSameLayoutAs(other)`、`nextNonEquivalentValue(value)`、`valuesAreEquivalent(value1, value2)`、`highestRecordableValue` 与 `requireRecordable(value)`。
- **协调遗漏校正 (Coordinated Omission)**：
  - 录制期校正：`Histogram`、`AtomicHistogram` 与 `Recorder` 均新增 `recordValueWithExpectedInterval`（并发平台上在单次写者临界区内执行，确保原值与补点不会被拆分到两个区间）。
  - 事后校正：新增 `copyCorrectedForCoordinatedOmission`、`addWhileCorrectingForCoordinatedOmission` 与 `copyIntoCorrectedForCoordinatedOmission`。
- **完整迭代器体系 (`io.github.dsqrwym.hdrhistogram.iterators`)**：
  - 实现全部 5 种官方迭代器：`RecordedValuesIterator`、`AllValuesIterator`、`PercentileIterator`、`LinearIterator` 与 `LogarithmicIterator`，底层由 `AbstractHistogramIterator`（支持 `reset()` 零分配复用）与 `HistogramIterationValue` 驱动。
  - 在 `HistogramCoreAlg` 上提供便捷 `Iterable` 入口：`recordedValues()`、`allValues()`、`percentiles()`、`linearBucketValues()` 与 `logarithmicBucketValues()`。
- **`.hgrm` 百分位分布导出**：
  - 新增 `outputPercentileDistribution(...)`，支持对齐文本格式（含统计摘要页脚）与 CSV 格式，可直接导入官方 HdrHistogram Plotter 绘图。
- **官方 V2 二进制与 Base64 编解码**：
  - 无压缩 V2 编解码（40 字节大端头 + TLZE / ZigZag-LEB128-64b9B 载荷）：`neededByteArrayCapacity`、`encodeIntoByteArray`、`encodeToByteArray`，以及 `Histogram` / `AtomicHistogram` 上的 `decodeFromByteArray`。
  - zlib 压缩 V2 二进制与 Base64 编解码：`encodeIntoCompressedByteArray`、`encodeToCompressedByteArray`、`encodeToCompressedBase64`、`decodeFromCompressedByteArray` 与 `decodeFromCompressedBase64`。
  - 零第三方依赖的跨平台 zlib 实现：JVM 与 Android 使用 `java.util.zip`（采用兼容 Android API 1 的 `ByteArray` 重载）；iOS 使用 `platform.zlib`；Linux x64 通过 `dlopen`/`dlsym` 运行期动态探测 `libz.so.1`/`libz.so`（不引入 `-lz` 链接依赖），找不到时自动回退至 `PureKotlinZlib`；JS 与 WasmJS 使用纯 Kotlin RFC 1950/1951 实现 `PureKotlinZlib`。
- **全面测试与官方对拍验证**：
  - 新增针对官方 Java 库 `org.hdrhistogram:HdrHistogram:2.2.2` 的 10 组差分对拍测试（合并、相等性、复制、范围边界、标准差、协调遗漏、迭代器、`.hgrm` 输出、V2 无压缩与 V2 zlib 压缩/Base64），以及 Linux zlib 互通测试与 `PureKotlinZlib` 单元测试。

### 变更 (Changed)
- **清理 `commonMain` 依赖**：移除 `0.0.2` 中泄露到 `commonMain` 的 `kotlinx-benchmark-runtime` 与未使用的 `buffer` 依赖，使 `commonMain` 保持零第三方运行时依赖。
- **对齐官方语义**：
  - 对齐 `add`、`equals`、`hashCode`、`minNonZeroValue` 以及 `highestRecordableValue` 物理可记录上界语义。
  - `valueAtPercentile` 对超出 `[0.0, 100.0]` 的输入改为 clamp 到最近边界，仅对 `Double.NaN` 显式抛异常。
  - 在 `Recorder` 上暴露 `lowestDiscernibleValue`、`highestTrackableValue` 与 `numberOfSignificantValueDigits` 属性。
- **工具链与 Source Set 重构**：将 Kotlin 升级至 `2.4.21`，并将平台源码集细分为 `jvmMain`、`androidMain`、`iosMain`、`linuxMain`、`jsMain` 与 `wasmJsMain`。

### 修复 (Fixed)
- 修复 `minNonZeroValue` 错误统计落入 0 号桶的子单位数值（`<= unitMagnitudeMask`）的问题（覆盖 `Histogram`、`AtomicHistogram` 及跨布局 `add`）。
- 在 `Recorder.getIntervalHistogram(histogramToRecycle)` 重置回收容器或翻转相位之前，先行校验配置一致性。

## [0.0.2] - 2026-09-29

### 新增 (Added)
- 新增基于 `WriterReaderPhaser` 的双缓冲并发 `Recorder`（并发平台写路径无等待；JS/WasmJS 平台采用单线程双缓冲）及区间直方图容器复用。
- 新增 `linuxX64` cinterop CPU relax（`pause`/`yield`）支持。

### 修复 (Fixed)
- 修复 `atomicfu` 插件与 AGP `withJava` 导致的 Maven Central 发布失败问题。

## [0.0.1] - 2026-09-25

### 新增 (Added)
- 首个 Kotlin Multiplatform MVP 版本，提供 `HistogramCoreAlg`、单线程 `Histogram` 与无锁 `AtomicHistogram`，覆盖 JVM、Android、iOS、Linux x64、JS 与 WasmJS。

[0.0.9]: https://github.com/dsqrwym/HdrHistogram-Kotlin/compare/0b657b3...v0.0.9
[0.0.2]: https://central.sonatype.com/artifact/io.github.dsqrwym/hdrhistogram-kotlin/0.0.2
[0.0.1]: https://github.com/dsqrwym/HdrHistogram-Kotlin/releases/tag/v0.0.1
