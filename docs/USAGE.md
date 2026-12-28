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

```bash
pip install tinywindow
```

### C

```bash
cd core
mkdir build && cd build
cmake ..
make
sudo make install
```

## Quick Start

### Frequency Capping (Kotlin)

```kotlin
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.days

// Create a frequency cap with multiple windows
val cap = TinyWindow.frequencyCap(
    expectedPairs = 5_000_000,       // expected user x campaign pairs
    windows = listOf(1.hours, 24.hours, 7.days),
    errorRate = 0.01                  // 1% error tolerance
)

// Record an ad impression
cap.record("user:abc", "campaign:xyz")

// Check frequency before serving an ad
val counts = cap.countAll("user:abc", "campaign:xyz")
// → {1h: 2, 24h: 5, 7d: 12}

if (counts[1.hours]!! >= 3) {
    // Skip this ad — frequency cap reached
}

// Always close to free native memory
cap.close()
// Or use .use { } block for automatic cleanup
```

### Rate Limiting (Kotlin)

```kotlin
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.hours

TinyWindow.rateLimiter(
    expectedKeys = 1_000_000,
    windows = listOf(1.minutes, 1.hours),
    errorRate = 0.01
).use { limiter ->
    limiter.record(ipAddress)
    if (limiter.isLimited(ipAddress, 1.minutes, limit = 100)) {
        throttle()
    }
}
```

### Deduplication (Kotlin)

```kotlin
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours

TinyWindow.dedup(
    expectedItems = 10_000_000,
    ttl = 24.hours,
    errorRate = 0.001
).use { dedup ->
    if (dedup.isDuplicate("click:abc123")) {
        flagAsFraud()
    } else {
        processClick()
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
