# tinywindow

> Time-windowed probabilistic frequency counting for JVM
> C core + Kotlin/Python bindings | Apache 2.0

**"How many times did user ABC see campaign XYZ in the last 1h / 24h / 7d?"**
Estimate counts in process using native memory and time slots.

## Requirements

| Component | Version |
|-----------|---------|
| Java / Kotlin | JDK 17+ |
| Gradle | 8.x+ (wrapper included) |
| CMake | 3.20+ (for building from source) |
| Python | 3.10+ (optional, for Python bindings) |

### Supported Platforms

| OS | Architecture | Status |
|----|-------------|--------|
| Linux | amd64 (x86_64) | Supported |
| Linux | aarch64 (ARM64) | Supported |
| macOS | aarch64 (Apple Silicon) | Supported |
| macOS | amd64 (Intel) | Supported |
| Windows | amd64 | Planned |

Local builds include the host native library. CI assembles Linux amd64 and macOS aarch64 artifacts.
The correct library is detected at runtime via `os.name` + `os.arch`.

## Installation

For local JVM development add `includeBuild("/path/to/tinywindow/kotlin")`
to your application's `settings.gradle.kts`. Gradle substitutes the local
project for the dependency below.

### Gradle (Kotlin DSL)

```kotlin
dependencies {
    implementation("io.github.hail-cali:tinywindow:0.1.0-SNAPSHOT")
}
```

### Gradle (Groovy)

```groovy
dependencies {
    implementation 'io.github.hail-cali:tinywindow:0.1.0-SNAPSHOT'
}
```

## Quick Start

### 1. Frequency Capping

Configure the policy once and reuse it across requests.

```kotlin
import io.tinywindow.SuspendingFrequencyCap
import kotlin.time.Duration.Companion.hours

suspend fun example() {
    SuspendingFrequencyCap(expectedPairs = 100_000, window = 1.hours, limit = 3).use { cap ->
        repeat(4) { println(cap.tryRecord("user", "campaign")) }
        // true, true, true, false
    }
}
```

Use `limits = mapOf(1.hours to 3, 24.hours to 10)` for multiple rules.
A successful call consumes quota in every window. Limits apply within one
instance. See the [Spring example](examples/spring-boot-ad-server) for lifecycle,
cancellation and sizing guidance.

#### Existing synchronous API

Count per-user impressions across multiple time windows.

```kotlin
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.days

val cap = TinyWindow.frequencyCap(
    expectedPairs = 5_000_000,    // expected unique user-campaign pairs
    windows = listOf(1.hours, 24.hours, 7.days),
    errorRate = 0.01              // legacy sizing parameter
)

// Record an impression
cap.record("user:abc", "campaign:xyz")

// Query a single window
val hourlyCount = cap.count(1.hours, "user:abc", "campaign:xyz")

// Query all windows at once
val counts = cap.countAll("user:abc", "campaign:xyz")
// -> {1h: 2, 24h: 5, 7d: 12}

if (counts[1.hours]!! >= 3) skip()

// Free native memory when done
cap.close()
```

### 2. Rate Limiting

Count events per key within time windows.

```kotlin
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.hours

val limiter = TinyWindow.rateLimiter(
    expectedKeys = 1_000_000,
    windows = listOf(1.minutes, 1.hours)
)

limiter.record("ip:192.168.1.100")

if (limiter.isLimited("ip:192.168.1.100", 1.minutes, limit = 100)) {
    return HttpStatus.TOO_MANY_REQUESTS
}

limiter.close()
```

### 3. Click Deduplication

Detect duplicates within a time-to-live window.

```kotlin
val dedup = TinyWindow.dedup(
    expectedItems = 10_000_000,
    ttl = 1.hours,
    errorRate = 0.001     // 0.1% false positive tolerance
)

if (dedup.isDuplicate("click:abc123")) {
    // already seen within TTL — skip
} else {
    // first occurrence — process
}

dedup.close()
```

All three APIs implement `AutoCloseable` and work with Kotlin `use { }`:

```kotlin
TinyWindow.frequencyCap(...).use { cap ->
    cap.record("user:abc", "campaign:xyz")
    cap.countAll("user:abc", "campaign:xyz")
}
```

## Spring Boot Integration

[Configure a singleton and inject it into a suspending service](examples/spring-boot-ad-server/README.md).
Spring closes the bean on shutdown.

### Kubernetes Deployment

When deploying on K8s, set `-Djava.library.path` to load the native library directly
from the container image instead of extracting to `/tmp`:

```dockerfile
ENTRYPOINT ["java", "-Djava.library.path=/app/lib", "-jar", "/app/app.jar"]
```

This makes `readOnlyRootFilesystem: true` work without extra volume mounts.
See [examples/k8s-deployment](examples/k8s-deployment) for a complete Dockerfile and Pod YAML.

**Memory sizing**: tinywindow allocates off-heap memory via `malloc` (not JVM heap).
Set K8s memory limits to account for both JVM heap and native memory.
Check `CounterPlan(expectedKeys, windows).counterBytes` before allocating a
suspending cap. The legacy list factory uses a different sizing heuristic.
For 5M pairs, 1h/24h/7d and 0.01 it uses 320,000,000 counter bytes.

See [docs/USAGE.md](docs/USAGE.md) for rate limiter, dedup, sharding, Python examples.

## Why

Ad servers check per-user frequency on every bid request. The standard approach — Redis `INCR` + `EXPIRE` — adds **0.5-2ms** network latency per lookup. Multiply by 100 candidate ads at 500K QPS, and Redis becomes the bottleneck.

tinywindow eliminates the network hop entirely:

```
Redis GET per ad:  500-2000us  (network round-trip)
tinywindow:           ~100ns  (in-process, off-heap)
```

## How It Works

Standard Count-Min Sketch is a 2D counter array (`d` rows x `w` columns). tinywindow extends it into 3D by adding **circular time slots**:

```
Standard CMS:     d x w           (2D)
Timing CMS:       d x w x t      (3D, with time slots)

record("key")    -> increment counters in the active slot
count("key", 1h) -> sum counters across slots covering 1h, take min across rows
time passes      -> zero-fill expired slots, rotate circular pointer
```

Multiple windows (1h / 24h / 7d) run in parallel, each with its own slot granularity:
- **1h window**: 5-min slots x 12
- **24h window**: 1-hr slots x 24
- **7d window**: 6-hr slots x 28

See [docs/ALGORITHM.md](docs/ALGORITHM.md) for the full design.

## Comparison

| Solution | Time Decay | Freq Count | Multi-Window | JVM Native | Off-Heap |
|----------|:---------:|:----------:|:------------:|:----------:|:--------:|
| Redis INCR+EXPIRE | O | O | O (multi-key) | X (network) | - |
| Apache DataSketches CMS | X | O | X | O | X |
| Guava BloomFilter | X | X | X | O | X |
| **tinywindow** | **O** | **O** | **O** | **O (C+JNI)** | **O** |

## Architecture

```
User Code (Kotlin / Java / Python)
        |
        | JNI / cffi
        v
  tinywindow C core
  +-- TimingCMS    : time-slotted Count-Min Sketch (frequency counting)
  +-- SlidingBF    : time-slotted Bloom Filter (dedup / membership)
  +-- WindowManager: circular slot rotation and expiry
  +-- Memory       : cache-line aligned, single malloc, off-heap
```

## Build from Source

```bash
# C core
cd core && mkdir build && cd build
cmake -DCMAKE_BUILD_TYPE=Release .. && make && ctest

# Kotlin (builds C core automatically)
cd kotlin && ./gradlew test

# Python (requires C core installed)
cd python && pip install -e ".[dev]" && pytest
```

## Benchmark (Apple M-series, C core)

| Operation | Latency | Throughput |
|-----------|---------|------------|
| MurmurHash3_x86_128 | 89 ns | 11.2 M/s |
| TimingCMS `record` | 95 ns | 10.5 M/s |
| TimingCMS `count` | 112 ns | 8.9 M/s |
| SlidingBF `insert` | 58 ns | 17.1 M/s |
| SlidingBF `query` | 60 ns | 16.7 M/s |

Memory: **5.72 MB** for the benchmark array (1h window, d=5, w=50000, 12 slots).

See [docs/BENCHMARK.md](docs/BENCHMARK.md) for full results and methodology.

## Project Structure

```
tinywindow/
├── core/               C core library
│   ├── include/        public API (tinywindow.h)
│   ├── src/            hash, timing_cms, sliding_bf, window, memory
│   └── test/           unit tests + throughput benchmark
├── kotlin/             Kotlin/JVM bindings (JNI)
│   ├── src/main/       TinyWindow, FrequencyCap, RateLimiter, Dedup
│   └── src/test/       Kotlin tests + benchmark
├── python/             Python bindings (cffi)
├── benchmark/          vs Redis, vs DataSketches, Flink integration
├── docs/               ALGORITHM.md, BENCHMARK.md, USAGE.md
└── examples/           Spring Boot ad server, Flink rate limiter, K8s deployment
```

## Roadmap

- [x] **Phase 1** - C core: MurmurHash3, Timing CMS, Sliding BF, Window Manager
- [ ] **Phase 2** - Kotlin/JVM bindings: JNI bridge, Builder API, native packaging
- [ ] **Phase 3** - Benchmarks & showcase: vs Redis, vs DataSketches, Spring Boot example
- [ ] **Phase 4** - Ecosystem: Python bindings, Flink UDF example, CI/CD, Maven Central

## License

[Apache 2.0](LICENSE)
