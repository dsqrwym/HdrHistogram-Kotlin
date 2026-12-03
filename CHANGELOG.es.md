Español | [English](CHANGELOG.md) | [中文](CHANGELOG.zh-CN.md)

# Historial de cambios (Changelog)

Todos los cambios relevantes de este proyecto se documentan en este archivo.

El formato está basado en [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y este proyecto sigue [Versionado Semántico (SemVer 2.0.0)](https://semver.org/lang/es/).

## [0.0.9] - 2026-12-03

### Añadido (Added)
- **Vista de solo lectura y utilidades principales**:
  - Interfaz de solo lectura `HistogramSnapshot` implementada por `Histogram` y `AtomicHistogram`.
  - `stdDeviation`, `copy()`, `copyInto(target)`, `equals()`, `hashCode()`, `toString()`, `estimatedFootprintInBytes`, `hasSameLayoutAs(other)`, `nextNonEquivalentValue(value)`, `valuesAreEquivalent(value1, value2)`, `highestRecordableValue` y `requireRecordable(value)`.
- **Corrección de omisión coordinada**:
  - Corrección durante el registro mediante `recordValueWithExpectedInterval` en `Histogram`, `AtomicHistogram` y `Recorder` (ejecutada dentro de una única sección crítica de escritura en destinos concurrentes para que las muestras no se dividan entre intervalos).
  - Corrección a posteriori mediante `copyCorrectedForCoordinatedOmission`, `addWhileCorrectingForCoordinatedOmission` y `copyIntoCorrectedForCoordinatedOmission`.
- **Iteradores (`io.github.dsqrwym.hdrhistogram.iterators`)**:
  - Los cinco iteradores oficiales: `RecordedValuesIterator`, `AllValuesIterator`, `PercentileIterator`, `LinearIterator` y `LogarithmicIterator`, basados en `AbstractHistogramIterator` (con `reset()` para reutilización sin asignaciones) y `HistogramIterationValue`.
  - Métodos `Iterable` en `HistogramCoreAlg`: `recordedValues()`, `allValues()`, `percentiles()`, `linearBucketValues()` y `logarithmicBucketValues()`.
- **Exportación de distribución de percentiles `.hgrm`**:
  - `outputPercentileDistribution(...)` compatible con formato texto alineado `.hgrm` (con pie de resumen) y CSV para HdrHistogram Plotter.
- **Serialización binaria V2 y Base64 oficial**:
  - Codificación/decodificación V2 sin comprimir (cabecera big-endian de 40 bytes + carga TLZE / ZigZag-LEB128-64b9B): `neededByteArrayCapacity`, `encodeIntoByteArray`, `encodeToByteArray` y `decodeFromByteArray` en `Histogram` / `AtomicHistogram`.
  - Codificación/decodificación V2 comprimida con zlib y en Base64: `encodeIntoCompressedByteArray`, `encodeToCompressedByteArray`, `encodeToCompressedBase64`, `decodeFromCompressedByteArray` y `decodeFromCompressedBase64`.
  - Capa zlib multiplataforma sin dependencias externas: JVM y Android (`java.util.zip` usando sobrecargas `ByteArray` compatibles desde API 1), iOS (`platform.zlib`), Linux x64 (detección dinámica en tiempo de ejecución de `libz.so.1`/`libz.so` con `dlopen`/`dlsym` sin dependencia de enlace `-lz` y respaldo en `PureKotlinZlib`), y JS / WasmJS (`PureKotlinZlib` en Kotlin puro conforme a RFC 1950/1951).
- **Verificación**:
  - Pruebas diferenciales contra Java oficial `org.hdrhistogram:HdrHistogram:2.2.2` para fusión, igualdad, copia, límites de rango, desviación estándar, omisión coordinada, iteradores, formato `.hgrm` y codificación V2 sin comprimir, comprimida y Base64, además de pruebas de interoperabilidad zlib en Linux y de `PureKotlinZlib`.

### Cambiado (Changed)
- **Dependencias limpias en `commonMain`**: eliminadas las dependencias filtradas `kotlinx-benchmark-runtime` y `buffer` de `commonMain`, dejando `commonMain` libre de dependencias de terceros en tiempo de ejecución.
- **Alineación con la semántica oficial**:
  - Alineados `add`, `equals`, `hashCode`, `minNonZeroValue` y los límites de `highestRecordableValue` con la implementación oficial de HdrHistogram.
  - Recorte (clamp) de percentiles fuera de rango al intervalo `[0.0, 100.0]` en lugar de lanzar excepción (rechazando explícitamente `Double.NaN`).
  - Expuestas `lowestDiscernibleValue`, `highestTrackableValue` y `numberOfSignificantValueDigits` en `Recorder`.
- **Herramientas y conjuntos de fuentes**: Kotlin actualizado a `2.4.21` y fuentes separadas en `jvmMain`, `androidMain`, `iosMain`, `linuxMain`, `jsMain` y `wasmJsMain`.

### Corregido (Fixed)
- Ignorados los valores subunidad (`<= unitMagnitudeMask`) al rastrear `minNonZeroValue` en `Histogram`, `AtomicHistogram` y fusiones entre diseños distintos.
- Validación previa de la configuración del `Histogram` reciclado en `Recorder.getIntervalHistogram(histogramToRecycle)` antes de reiniciarlo o alternar fases.

## [0.0.2] - 2026-09-29

### Añadido (Added)
- `Recorder` concurrente de doble búfer basado en `WriterReaderPhaser` (ruta de escritura sin espera en destinos concurrentes; doble búfer monohilo en JS/WasmJS) con reciclaje de histogramas de intervalo.
- Soporte cinterop de `linuxX64` para relajación de CPU (`pause`/`yield`).

### Corregido (Fixed)
- Resuelto el fallo de publicación en Maven Central provocado por el plugin `atomicfu` y la configuración `withJava` de AGP.

## [0.0.1] - 2026-09-25

### Añadido (Added)
- Versión inicial MVP para Kotlin Multiplatform con `HistogramCoreAlg`, `Histogram` monohilo y `AtomicHistogram` sin bloqueos en JVM, Android, iOS, Linux x64, JS y WasmJS.

[0.0.9]: https://github.com/dsqrwym/HdrHistogram-Kotlin/compare/0b657b3...v0.0.9
[0.0.2]: https://central.sonatype.com/artifact/io.github.dsqrwym/hdrhistogram-kotlin/0.0.2
[0.0.1]: https://github.com/dsqrwym/HdrHistogram-Kotlin/releases/tag/v0.0.1
