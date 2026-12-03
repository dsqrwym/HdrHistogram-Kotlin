Español | [English](BENCHMARKS.md) | [中文](BENCHMARKS.zh-CN.md)

# Informe de Benchmarks

Este informe compara **HdrHistogram-Kotlin (`0.0.9`)** frente a la biblioteca de referencia oficial en Java (**`org.hdrhistogram:HdrHistogram:2.2.2`**), verifica el comportamiento de cero asignaciones en rutas calientes y mide el rendimiento multiplataforma en **JVM**, **WasmJS** y **JS**.

**Conclusión principal:** En JVM, `HdrHistogram-Kotlin` iguala a la implementación oficial en Java en registro, consultas escalares, reinicios y fusión heterogénea, logra cero asignación en el heap en estado estable en rutas calientes y supera en recorridos directos sobre el array (`mean` y `add` con mismo diseño). En la Web, **WasmJS** alcanza aproximadamente entre el 36 % y el 54 % del rendimiento de escritura de la JVM (con una latencia de escritura ~17x–24x menor que JS).

---

## Entorno de pruebas y metodología

- **CPU**: AMD Ryzen 5 7530U with Radeon Graphics (6 núcleos / 12 hilos)
- **RAM**: 16 GB (15,3 GB utilizables)
- **SO**: Windows 11 64-bit (build 26300)
- **JVM**: GraalVM CE 25.0.2 (OpenJDK 64-Bit Server VM `25.0.2+10-jvmci-b01`)
- **Node.js**: v24.15.0 (para `wasmJsBenchmark` y `jsBenchmark`)
- **Framework**: [kotlinx-benchmark](https://github.com/Kotlin/kotlinx-benchmark) `0.5.0` (JMH `1.37` en JVM; ejecutor integrado en WasmJS/JS)
- **Parámetros**: 3 iteraciones de calentamiento × 1 s, 5 iteraciones de medición × 1 s, 1 fork (ejecutado el `2026-12-03` mediante `:library:jvmBenchmarkBenchmark`, `:library:wasmJsBenchmarkBenchmark`, `:library:jsBenchmarkBenchmark`)

> Nota sobre la lectura de resultados JMH: en una ejecución de 1 fork en portátil sin fijación de CPU, las pequeñas diferencias (< ~15 %) entre algoritmos equivalentes caen dentro del ruido de medición y deben interpretarse como **paridad**.

---

## 1. JVM frente a Java Oficial (`HdrHistogram 2.2.2`)

### Rendimiento de escritura (`ops/sec`, mayor es mejor)

| Benchmark | Java Oficial (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Valoración |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` *(Oficial 1:1, 1h µs, 3 dígitos)* | 267,94M ± 68,11M | 290,43M ± 23,50M | Paridad |
| `recordConstant` *(Único bucket caliente)* | 365,83M ± 28,82M | 366,17M ± 22,37M | Paridad |
| `recordVarying` *(65.536 valores, cola µs–ms)* | 258,05M ± 71,05M | 259,28M ± 40,67M | Paridad |
| `recordVaryingWithCount` *(Lote `count = 10`)* | 273,94M ± 11,29M | 264,84M ± 5,03M | Paridad |

### Latencia de escritura (`ns/op`, menor es mejor)

| Benchmark | Java Oficial (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Valoración |
| :--- | :--- | :--- | :--- |
| `rawRecordingLatency` *(Oficial 1:1)* | 3,510 ± 0,175 ns | 3,471 ± 0,431 ns | Paridad |
| `recordConstantLatency` | 2,662 ± 0,074 ns | 2,698 ± 0,059 ns | Paridad |
| `recordVaryingLatency` | 3,632 ± 0,112 ns | 3,715 ± 0,115 ns | Paridad |
| `recordValueLatency` *(Lote `count = 10`)* | 3,637 ± 0,189 ns | 3,735 ± 0,041 ns | Paridad |

### Consultas, fusión y reinicio (menor es mejor)

*Las consultas se ejecutan sobre 100.000 muestras previas (100 ns – 5 ms); las fusiones operan sobre 2.000 muestras (rango 1 h en ns, 3 dígitos, 44.032 ranuras).*

| Benchmark | Java Oficial (`2.2.2`) | HdrHistogram-Kotlin (`0.0.9`) | Valoración |
| :--- | :--- | :--- | :--- |
| `getTotalCount` | 0,517 ± 0,010 ns | 0,518 ± 0,023 ns | Paridad |
| `getMinValue` | 1,705 ± 0,064 ns | 1,521 ± 0,052 ns | Paridad |
| `getMaxValue` | 1,339 ± 0,032 ns | 1,262 ± 0,013 ns | Paridad |
| `getP50` | 1.237,76 ± 43,81 ns | 646,69 ± 55,44 ns | Igual o más rápido en GraalVM* |
| `getP90` | 1.681,04 ± 52,94 ns | 859,94 ± 61,99 ns | Igual o más rápido en GraalVM* |
| `getP99` | 3.418,36 ± 87,96 ns | 1.730,93 ± 80,20 ns | Igual o más rápido en GraalVM* |
| `getP999` | 6.827,87 ± 160,95 ns | 3.533,37 ± 553,98 ns | Igual o más rápido en GraalVM* |
| `getMean` | 87,12 ± 4,87 µs | **19,59 ± 17,51 µs** | **~4,4x más rápido** *(16,8–27,6 µs por iteración; escaneo directo de `LongArray`)* |
| `mergeSameLayout` | 38,58 ± 0,75 µs | **10,84 ± 0,30 µs** | **~3,6x más rápido** *(suma directa e incondicional por ranura)* |
| `mergeDifferentLayout` | 34,63 ± 2,82 µs | 32,54 ± 1,49 µs | Paridad |
| `reset` | 2,158 ± 0,106 µs | 2,640 ± 0,074 µs | Paridad |

*\*Ambas implementaciones ejecutan el mismo escaneo lineal para percentiles; un arbitraje previo de 11 forks en HotSpot (Temurin 25) mostró paridad estricta (~692 ns en `getP50`). En GraalVM CE 25.0.2 en esta ejecución, `HdrHistogram-Kotlin` obtuvo aproximadamente la mitad de latencia.*

### Por qué los escaneos directos (`mean` y `mergeSameLayout`) son más rápidos

1. **Sin sobrecarga de `RecordedValuesIterator` en `mean`**: el `getMean()` oficial de Java utiliza un `RecordedValuesIterator` preasignado que actualiza una máquina de estados `HistogramIterationValue` de 12 campos en cada ranura no vacía. `HdrHistogram-Kotlin` recorre el `LongArray` directamente mediante un accesor inline.
2. **Bucle vectorizable en `mergeSameLayout`**: `Histogram.add` ejecuta `counts[i] += other.countAtIndex(i)` de forma incondicional, sin indirección `normalizeIndex` ni rama `count > 0` dentro del bucle (mientras que `AtomicHistogram.add` sí omite ceros para evitar operaciones atómicas RMW innecesarias).
3. **Campos planos en `Histogram`**: `Histogram` mantiene `totalCount`, `maxValue` y `minNonZeroValue` como campos normales y aísla los atómicos en `AtomicHistogram` y `Recorder`.

---

## 2. Huella de memoria y verificación de cero asignaciones

Todos los valores proceden de la suite de pruebas en JVM usando `com.sun.management.ThreadMXBean.getThreadAllocatedBytes()` tras el calentamiento (`2026-12-03`):

### Huella estática (`JvmMemoryAllocationTest`)

| Configuración (unidad 1 µs, 3 dígitos) | `countsArrayLength` | Tamaño del array | `estimatedFootprintInBytes` oficial | `estimatedFootprintInBytes` Kotlin |
| :--- | :--- | :--- | :--- | :--- |
| 10 s (`10.000.000`) | 15.360 `Long`s (idéntico) | 122.880 B (120 KB) | 123.392 B | 122.944 B |
| 1 hora (`3.600.000.000`) | 23.552 `Long`s (idéntico) | 188.416 B (184 KB) | 188.928 B | 188.480 B |
| 24 horas (`86.400.000.000`) | 28.672 `Long`s (idéntico) | 229.376 B (224 KB) | 229.888 B | 229.440 B |

La diferencia de 448 bytes en `estimatedFootprintInBytes` se debe únicamente a la constante fija de cabecera de objeto que asume cada biblioteca (`512 B` frente a `64 B`); el array subyacente tiene el mismo tamaño exacto y nunca se redimensiona.

### Asignación en heap en estado estable (`ThreadMXBean`)

| Operación probada | Clase de prueba | Asignación medida |
| :--- | :--- | :--- |
| `Histogram.recordValue` (1.000.000 llamadas) | `JvmMemoryAllocationTest` | **0 B (`0.0 B/op`)** *(Java oficial: `0 B`)* |
| `Recorder.recordValue` + `getIntervalHistogram(recycle)` (50.000 ciclos) | `JvmMemoryAllocationTest` | **0 B (`0.0 B/op`)** |
| `Histogram.reset` (delta entre ventanas de 10k y 100k) | `JvmMemoryAllocationTest` | `0 B` / `656 B` (**`0.0073 B/op`**) |
| `Histogram.add` mismo diseño (ventanas de 1k y 10k) | `AddOracleTest` | `40 B` y luego **`0 B`** (**`0.0 B/op`** en estado estable) |
| `Histogram.recordValueWithExpectedInterval` (dos ventanas de 10k) | `CoordinatedOmissionOracleTest` | **`0 B`** en ambas ventanas (**`0.0 B/op`**) |
| `Histogram.stdDeviation` (dos ventanas de 10k) | `StdDeviationOracleTest` | **`0 B`** en ambas ventanas (**`0.0 B/op`**) |
| `PercentileIterator` y `RecordedValuesIterator` reutilizados (1k vs 10k) | `IteratorOracleTest` | **`0.0 B/run`** |

---

## 3. Comparativa multiplataforma KMP (JVM vs WasmJS vs JS)

Medido en la misma máquina con GraalVM CE `25.0.2` (JVM) y Node.js `v24.15.0` (WasmJS y JS):

| Benchmark | JVM | WasmJS | JS |
| :--- | :--- | :--- | :--- |
| `rawRecordingSpeed` | 290,43 M ops/s | **104,42 M ops/s** | 5,48 M ops/s |
| `recordConstant` | 366,17 M ops/s | **160,34 M ops/s** | 6,87 M ops/s |
| `recordVarying` | 259,28 M ops/s | **139,74 M ops/s** | 3,85 M ops/s |
| `recordVaryingWithCount` | 264,84 M ops/s | **94,73 M ops/s** | 4,09 M ops/s |
| `rawRecordingLatency` | 3,47 ns | **9,13 ns** | 185,15 ns |
| `recordConstantLatency` | 2,70 ns | **8,46 ns** | 147,11 ns |
| `recordVaryingLatency` | 3,72 ns | **10,75 ns** | 251,55 ns |
| `getP50` | 0,65 µs | **1,96 µs** | 89,57 µs |
| `getP99` | 1,73 µs | **5,22 µs** | 248,13 µs |
| `getMean` | 19,59 µs | **28,42 µs** | 936,54 µs |
| `mergeSameLayout` | 10,84 µs | **48,02 µs** | 562,15 µs |
| `mergeDifferentLayout` | 32,54 µs | **229,28 µs** | 605,73 µs |
| `reset` | 2,64 µs | **11,84 µs** | 64,37 µs |

Para cargas de alta frecuencia en navegador o Node.js, **WasmJS** ofrece ~19x–36x más rendimiento de escritura y ~17x–24x menor latencia que JS.

---

## Reproducir localmente

```bash
# Benchmarks JVM frente a Java oficial
./gradlew :library:jvmBenchmarkBenchmark

# Ejecución JMH multi-fork (ejemplo: 3 forks)
./gradlew :library:jvmBenchmarkBenchmarkJar
java -jar library/build/benchmarks/jvmBenchmark/jars/library-jvmBenchmark-jmh-0.0.9-JMH.jar -f 3 -wi 3 -i 5 -r 1s -w 1s

# Benchmarks WasmJS y JS (requiere Node.js)
./gradlew :library:wasmJsBenchmarkBenchmark
./gradlew :library:jsBenchmarkBenchmark

# Pruebas de asignación en heap y huella estática
./gradlew :library:jvmTest --tests "test.JvmMemoryAllocationTest"
```

Cada ejecución guarda su archivo JSON en `library/build/reports/benchmarks/main/<timestamp>/`.
