Español | [English](README.md) | [中文](README.zh-CN.md)

# HdrHistogram-Kotlin

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg?logo=kotlin)](https://kotlinlang.org)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-orange.svg?logo=kotlin)](https://kotlinlang.org/docs/multiplatform.html)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](http://www.apache.org/licenses/LICENSE-2.0)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.dsqrwym/hdrhistogram-kotlin.svg)](https://central.sonatype.com/artifact/io.github.dsqrwym/hdrhistogram-kotlin)

**HdrHistogram-Kotlin** es una implementación en [Kotlin Multiplatform (KMP)](https://kotlinlang.org/docs/multiplatform.html) de [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram) de Gil Tene para registrar y analizar distribuciones de valores enteros en amplios rangos dinámicos con precisión relativa configurable (0–5 dígitos significativos).

Cubre JVM, Android, iOS, Linux x64, WasmJS y JS sin dependencias externas en tiempo de ejecución dentro de `commonMain`, manteniendo paridad funcional y de rendimiento frente a la biblioteca oficial en Java.

---

## Contenido

- [Instalación](#instalación)
- [Guía rápida](#guía-rápida)
  - [1. Histograma monohilo (`Histogram`)](#1-histograma-monohilo-histogram)
  - [2. Registro concurrente por intervalos (`Recorder`)](#2-registro-concurrente-por-intervalos-recorder)
  - [3. Histograma atómico sin bloqueos (`AtomicHistogram`)](#3-histograma-atómico-sin-bloqueos-atomichistogram)
  - [4. Corrección de omisión coordinada](#4-corrección-de-omisión-coordinada)
  - [5. Iteradores y exportación `.hgrm`](#5-iteradores-y-exportación-hgrm)
  - [6. Serialización binaria V2 y Base64](#6-serialización-binaria-v2-y-base64)
- [Características principales](#características-principales)
- [Arquitectura y API](#arquitectura-y-api)
- [Plataformas compatibles](#plataformas-compatibles)
- [Resumen de rendimiento y verificación](#resumen-de-rendimiento-y-verificación)
- [Enlaces y licencia](#enlaces-y-licencia)

---

## Instalación

Añade la dependencia en tu `build.gradle.kts`:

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

## Guía rápida

### 1. Histograma monohilo (`Histogram`)

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram

// Valores desde 1 ns hasta 1 hora con 3 dígitos significativos (precisión relativa <= 0,1 %)
val histogram = Histogram(
    lowestDiscernibleValue = 1L,
    highestTrackableValue = 3_600_000_000_000L,
    numberOfSignificantValueDigits = 3,
)

histogram.recordValue(1_500L)
histogram.recordValue(25_000L)
histogram.recordValue(100_000L, count = 10L)

println("Total:  ${histogram.totalCount}")
println("Mín:    ${histogram.minValue} ns (mín no nulo: ${histogram.minNonZeroValue} ns)")
println("Máx:    ${histogram.maxValue} ns")
println("Media:  ${histogram.mean} ns, DesvEst: ${histogram.stdDeviation} ns")
println("P50:    ${histogram.valueAtPercentile(50.0)} ns")
println("P99:    ${histogram.valueAtPercentile(99.0)} ns")
println("P99.9:  ${histogram.valueAtPercentile(99.9)} ns")

histogram.reset()
```

> **Contratos de rango y percentiles:** Dado que los conteos se asignan por buckets completos, el límite físico superior es `highestRecordableValue` (normalmente algo mayor que `highestTrackableValue`), igual que en Java/.NET/JS/Python/Rust. `countAtValue` devuelve `0` por encima de `highestRecordableValue`. Los percentiles fuera de `[0.0, 100.0]` se recortan al límite más cercano, y `Double.NaN` lanza `IllegalArgumentException`.

### 2. Registro concurrente por intervalos (`Recorder`)

`Recorder` no depende de corrutinas ni de ningún framework externo:

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram
import io.github.dsqrwym.hdrhistogram.Recorder

val recorder = Recorder(
    lowestDiscernibleValue = 1_000L,          // 1 µs
    highestTrackableValue = 60_000_000_000L,  // 60 s
    numberOfSignificantValueDigits = 3,
)

// Hilos / corrutinas productoras
fun onRequestFinished(latencyNs: Long) {
    recorder.recordValue(latencyNs)
}

// Bucle de reporte periódico (devolver el Histogram previo evita nuevas asignaciones)
var recycled: Histogram? = null
fun reportInterval() {
    recycled = recorder.getIntervalHistogram(recycled)
    println("Muestras=${recycled!!.totalCount}, p99=${recycled!!.valueAtPercentile(99.0)} ns")
}
```

> `histogramToRecycle` debe coincidir exactamente con la configuración del `Recorder`; si no coincide, se lanza `IllegalArgumentException` antes de reiniciar el histograma o alternar fases.

### 3. Histograma atómico sin bloqueos (`AtomicHistogram`)

```kotlin
import io.github.dsqrwym.hdrhistogram.AtomicHistogram

val atomicHistogram = AtomicHistogram(
    lowestDiscernibleValue = 1L,
    highestTrackableValue = 10_000_000L,
    numberOfSignificantValueDigits = 3,
)

// Seguro para escrituras concurrentes desde múltiples hilos
atomicHistogram.recordValue(12_345L)
```

> `AtomicHistogram` garantiza escrituras concurrentes seguras, pero las lecturas (`valueAtPercentile`, `mean`, iteración) **no** son una instantánea atómica global si hay escritores activos. Para lecturas periódicas consistentes bajo escritura concurrente, utiliza `Recorder`.

### 4. Corrección de omisión coordinada

Utiliza **solo uno** de los dos enfoques sobre el mismo conjunto de muestras:

```kotlin
// Opción A: corrección al registrar (disponible en Histogram, AtomicHistogram y Recorder)
histogram.recordValueWithExpectedInterval(
    value = latencyNs,
    expectedIntervalBetweenValueSamples = 1_000_000L, // p. ej. intervalo esperado de 1 ms
)

// Opción B: corrección a posteriori sobre un histograma sin corregir
val corrected = rawHistogram.copyCorrectedForCoordinatedOmission(
    expectedIntervalBetweenValueSamples = 1_000_000L,
)
```

### 5. Iteradores y exportación `.hgrm`

Los cinco iteradores (`recordedValues`, `allValues`, `percentiles`, `linearBucketValues`, `logarithmicBucketValues`) reutilizan una única instancia de `HistogramIterationValue` en cada paso. Extrae los campos dentro del bucle o llama a `.copy()`; para iterar sin asignaciones en bucles repetidos, conserva un iterador concreto (p. ej. `PercentileIterator`) y llama a `.reset(histogram)`.

```kotlin
import io.github.dsqrwym.hdrhistogram.iterators.PercentileIterator

for (step in histogram.linearBucketValues(valueUnitsPerBucket = 10_000L)) {
    println("<= ${step.valueIteratedTo}: +${step.countAddedInThisIterationStep}")
}

val iterator = PercentileIterator(histogram, percentileTicksPerHalfDistance = 5)
while (iterator.hasNext()) {
    val v = iterator.next()
    println("p${v.percentileLevelIteratedTo} = ${v.valueIteratedTo}")
}

// Formato oficial .hgrm en texto plano o CSV (compatible con HdrHistogram Plotter)
val hgrmText = histogram.outputPercentileDistribution(
    percentileTicksPerHalfDistance = 5,
    outputValueUnitScalingRatio = 1_000.0, // p. ej. ns -> µs
    useCsvFormat = false,
)
```

### 6. Serialización binaria V2 y Base64

Compatible con los formatos V2 de la biblioteca oficial Java `HdrHistogram`:

```kotlin
import io.github.dsqrwym.hdrhistogram.Histogram

// V2 comprimido con zlib en Base64
val encodedBase64: String = histogram.encodeToCompressedBase64()
val decodedFromBase64: Histogram = Histogram.decodeFromCompressedBase64(encodedBase64)

// ByteArray V2 sin comprimir o comprimido con zlib
val rawBytes: ByteArray = histogram.encodeToByteArray()
val compressedBytes: ByteArray = histogram.encodeToCompressedByteArray()
val restored: Histogram = Histogram.decodeFromCompressedByteArray(compressedBytes)
```

---

## Características principales

- **Espacio constante y cero asignaciones en rutas calientes**: el array de conteos se dimensiona una sola vez al construir el histograma; `recordValue`, `recordValueWithExpectedInterval`, `add`, `stdDeviation`, `reset`, las instantáneas recicladas de `Recorder` y los iteradores reutilizados no asignan memoria en el heap en estado estable.
- **Indexación sin saltos condicionales**: utiliza `countLeadingZeroBits()` y máscaras de bits para calcular índices de buckets directamente.
- **Modelos de concurrencia**:
  - `Recorder`: colector de doble búfer basado en `WriterReaderPhaser` (`AtomicHistogram` en destinos concurrentes e intercambio de `Histogram` en JS/WasmJS monohilo).
  - `AtomicHistogram`: escrituras atómicas sin bloqueos sobre `AtomicLongArray`.
- **Paridad con las utilidades oficiales**:
  - Contrato de solo lectura `HistogramSnapshot` (`totalCount`, `minValue`, `minNonZeroValue`, `maxValue`, `mean`, `stdDeviation`, `valueAtPercentile`, `countAtValue`, `countAtIndex`).
  - Corrección de omisión coordinada tanto durante el registro como a posteriori.
  - Los cinco iteradores oficiales (`recordedValues`, `allValues`, `percentiles`, `linearBucketValues`, `logarithmicBucketValues`).
  - Salida `.hgrm` en texto plano y CSV compatible con HdrHistogram Plotter (`outputPercentileDistribution`).
  - Serialización binaria V2 sin comprimir, comprimida con zlib y en Base64 interoperable con Java `HdrHistogram`, con soporte zlib sin dependencias externas (`PureKotlinZlib` + enlaces nativos por plataforma).
- **Dependencias limpias**: `commonMain` solo depende de la biblioteca estándar de Kotlin (`kotlinx-atomicfu` se limita a `concurrentMain`).

---

## Arquitectura y API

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
    Recorder ..> Histogram : devuelve intervalo
    Recorder ..> AtomicHistogram : búfer concurrente
```

- **`Histogram`**: No seguro para hilos; indicado para registro monohilo, análisis offline y agregación de intervalos.
- **`AtomicHistogram`**: Escritura concurrente sin bloqueos mediante operaciones atómicas.
- **`Recorder`**: Recomendado para productores concurrentes con reportes periódicos; los escritores registran en el búfer activo mientras el lector extrae instantáneas sin detener escrituras.
- **`HistogramSnapshot`**: Contrato de lectura compartido por `Histogram` y `AtomicHistogram`.

---

## Plataformas compatibles

| Destino | Entorno / Arquitectura | Implementación de concurrencia y compresión |
| :--- | :--- | :--- |
| **JVM** | Java 11+ | `AtomicLongArray` + `Thread.onSpinWait()` + `WriterReaderPhaser`; `java.util.zip` |
| **Android** | Android 7.0+ (API 24+) | `AtomicLongArray` + `WriterReaderPhaser`; APIs `ByteArray` de `java.util.zip` compatibles desde API 1 |
| **Linux x64** | Kotlin/Native | Atómicos + `kmp_cpu_relax()` (cinterop `pause`) + `WriterReaderPhaser`; detección dinámica en tiempo de ejecución de `libz` mediante `dlopen`/`dlsym` con respaldo en `PureKotlinZlib` |
| **iOS** | `iosArm64`, `iosSimulatorArm64` | Atómicos + `WriterReaderPhaser`; `platform.zlib` |
| **WasmJS** | Node.js / Navegador | `Recorder` monohilo con doble búfer; `PureKotlinZlib` |
| **JS** | Node.js / Navegador | `Recorder` monohilo con doble búfer; `PureKotlinZlib` |

---

## Resumen de rendimiento y verificación

Medido el `2026-12-03` frente a la biblioteca oficial en Java `org.hdrhistogram:HdrHistogram:2.2.2` (AMD Ryzen 5 7530U, GraalVM CE 25.0.2, Node.js v24.15.0). **Conclusión principal: en JVM iguala a la biblioteca oficial en registro, consultas, reinicios y fusión heterogénea, con cero asignación en heap en rutas calientes, y supera ampliamente a JS cuando se ejecuta en WasmJS.**

| Escenario (JVM) | Java Oficial (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Resultado |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` *(Oficial 1:1)* | 267,94M ± 68,11M ops/s | 290,43M ± 23,50M ops/s | Paridad |
| `recordVarying` *(cola µs–ms)* | 258,05M ± 71,05M ops/s | 259,28M ± 40,67M ops/s | Paridad |
| `rawRecordingLatency` *(Oficial 1:1)* | 3,510 ± 0,175 ns | 3,471 ± 0,431 ns | Paridad |
| `getP99` | 3.418,36 ± 87,96 ns | 1.730,93 ± 80,20 ns | Igual o más rápido |
| `getMean` | 87,12 ± 4,87 µs | 19,59 ± 17,51 µs | Más rápido (recorrido directo de `LongArray`) |
| `mergeSameLayout` | 38,58 ± 0,75 µs | 10,84 ± 0,30 µs | Más rápido (suma directa por ranura) |
| `reset` | 2,158 ± 0,106 µs | 2,640 ± 0,074 µs | Paridad |

- **Cero GC**: las pruebas con `ThreadMXBean` confirman `0 B/op` en estado estable para `Histogram.recordValue`, `Recorder.getIntervalHistogram` reciclado, `Histogram.add` (mismo diseño), `recordValueWithExpectedInterval`, `stdDeviation` e iteradores reutilizados.
- **KMP Multiplataforma**: WasmJS alcanza `104,42M ops/s` (`9,13 ns`) en `rawRecordingSpeed` / `rawRecordingLatency`, frente a `5,48M ops/s` (`185,15 ns`) en JS.
- **Suite de pruebas (`2026-12-03`)**: `jvmTest` (192), `jsNodeTest` (133), `wasmJsNodeTest` (129) y `testAndroidHostTest` (129) pasan localmente (incluyendo 10 suites diferenciales contra Java `HdrHistogram 2.2.2`); `linuxX64Test` y `iosSimulatorArm64Test` se ejecutan en CI.

Consulta **[BENCHMARKS.es.md](BENCHMARKS.es.md)** para ver las tablas completas y comandos de reproducción, y **[CHANGELOG.es.md](CHANGELOG.es.md)** para el historial de versiones.

```bash
# Ejecutar pruebas unitarias locales (los destinos nativos se validan en su host correspondiente / CI)
./gradlew :library:jvmTest :library:jsNodeTest :library:wasmJsNodeTest :library:testAndroidHostTest
```

---

## Enlaces y licencia

- [Historial de cambios (CHANGELOG)](CHANGELOG.es.md) | [Informe de Benchmarks](BENCHMARKS.es.md)
- Publicado bajo la licencia [Apache License 2.0](LICENSE).
- Los algoritmos y estructuras de datos proceden de [HdrHistogram](https://github.com/HdrHistogram/HdrHistogram) de [Gil Tene](https://github.com/giltene).
