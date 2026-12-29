# Usage Guide

## Installation

For local JVM development add `includeBuild("/path/to/tinywindow/kotlin")`
to your application's `settings.gradle.kts`. Gradle substitutes the local
project for the dependency below.

### Kotlin/JVM (Gradle)

```kotlin
dependencies {
    implementation("io.github.hail-cali:tinywindow:0.1.0-SNAPSHOT")
}
```

### Python

Install the C library first and make it visible to the dynamic loader.
From the repository root, in a Python virtual environment:

```sh
python -m pip install ./python
```

### C

```sh
cmake -S core -B core/build -DCMAKE_BUILD_TYPE=Release
cmake --build core/build --parallel
cmake --install core/build --prefix "$HOME/.local"
```

Use `LD_LIBRARY_PATH` on Linux or `DYLD_LIBRARY_PATH` on macOS to include
`$HOME/.local/lib` if it is outside the loader's search path.

## Quick Start

### Frequency capping

Run [the Kotlin example](../examples/quickstart/src/main/kotlin/Main.kt) for
atomic admission per key within one instance. For independent reads and writes
use [Java](../examples/quickstart/src/main/java/JavaDemo.java) or this Kotlin counter:

```kotlin
import io.tinywindow.CounterPlan
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours

fun main() {
    val plan = CounterPlan(10_000, listOf(1.hours, 24.hours))
    TinyWindow.frequencyCap(plan, maxCounterBytes = 8L * 1024 * 1024).use { cap ->
        cap.record("user", "campaign")
        println(cap.countAll("user", "campaign")) // {1h=1, 1d=1}
    }
}
```

### Coroutine dispatch and cancellation

- `TinyWindow.frequencyCap(..., limit = ...)` allocates synchronously. Create
  it at startup and close it after draining requests. `withFrequencyCap` runs
  allocation, the **entire block** and cleanup on the configured dispatcher.
- `tryRecord` and `count` default to `Dispatchers.Default`. Calls already on
  that dispatcher run directly. From another dispatcher, the cap uses
  [withContext](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/with-context.html)
  before taking any key lock. JNI occupies a worker until it returns, including
  time spent waiting for slot rotation. Keep it off UI and event-loop threads.
- To isolate native work, pass a dedicated dispatcher at startup. Close its
  executor after the cap. Bound outstanding requests in the service. Fixed
  counter memory does not bound the number of waiting coroutines.
- A cancelled waiter consumes no quota. Once a write starts, cancellation can
  discard the result on the way back. Treat that outcome as unknown and avoid
  automatic retries. Track cancellations separately from policy rejections.

### Rate limiting and deduplication

These synchronous helpers count requests and check recent membership.
`isLimited` observes a count. Calling it separately from `record` leaves a
race between requests. Use the coroutine cap for check-and-record admission.
Bloom filters can return false positives, especially when traffic is bursty.
Concurrent duplicate checks can both observe a first occurrence.

```kotlin
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

fun main() {
    TinyWindow.rateLimiter(1_000, listOf(1.minutes)).use { limiter ->
        limiter.record("client")
        println(limiter.isLimited("client", 1.minutes, limit = 100)) // false
    }
    TinyWindow.dedup(10_000, ttl = 1.hours).use { seen ->
        repeat(2) { println(seen.isDuplicate("click-1")) } // false, true
    }
}
```

### Python

```python
from tinywindow import TimingCMS

with TimingCMS(depth=5, width=50000, num_slots=12, slot_duration_ms=300000) as cms:
    cms.record("user:abc")
    count = cms.count("user:abc", window_ms=3600000)
    print(f"Count in last hour: {count}")
```

## Configuration Guide

### Choosing Parameters

For the suspending cap, size for peak distinct pairs in the longest window on
one replica. `errorRate` models the chance that an absent key has a nonzero
estimate under uniform independent hashing. Measure actual false rejections
with representative keys and volume.

### Memory Estimation

```kotlin
val plan = CounterPlan(100_000, listOf(1.hours, 24.hours))
println(plan.counterBytes)
```

Each window costs depth × width × slots × 2 bytes plus metadata.
Pass `maxCounterBytes` to reject excessive allocations at construction.
The legacy list factory uses a much narrower table (typically one column
per ten keys) and can substantially overestimate frequencies at capacity.

## Spring Boot Integration

See [singleton configuration and lifecycle](../examples/spring-boot-ad-server/README.md).

## Thread Safety

Synchronous calls enter JNI directly. Shared access protects slot lifetimes
while atomic operations update individual cells. Rotation and reset take
exclusive access. Stop all C callers before freeing a handle.

`SuspendingFrequencyCap.tryRecord` serializes the same key through a striped
coroutine mutex. A stripe collision can delay an unrelated key. Independent
count queries are estimates and do not reserve an impression.

## Resource Management

Always call `close()` or use `.use { }` to release native memory.
The JVM finalizer is **not** relied upon — explicit cleanup is required.
