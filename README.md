<h1 align="center">
  <a href="docs/assets/icon.svg"><img src="docs/assets/banner.svg" width="708" alt="tinywindow — Small state. Fast decisions."></a>
</h1>

**tinywindow prioritizes low decision latency and predictable memory use for
ad frequency capping.** It estimates how often a user has seen a campaign
locally, without a network round trip per impression.

| Design choice | Benefit | Trade-off |
|---|---|---|
| In-process state | No remote lookup | Replicas count independently. Restarts clear history. |
| Fixed-size native counters | No JVM object per user–campaign pair | Hash collisions can block eligible impressions as traffic grows. |
| Time slots | Expire a whole bucket at once | Older events can expire early, allowing extra impressions. |

Use it for **soft limits** such as reducing repeat ads. Keep an authoritative
record for billing, strict quotas or contractual limits across replicas.

## <img src="docs/assets/icon.svg" width="28" alt=""> Performance and accuracy

One caller replayed 16,384 requests against the Kotlin suspend API and a local
Redis server running one atomic Lua script per request. On Apple M4, tinywindow
handled **1.91M decisions/s** at **1.125 µs p99**. Redis handled **51.7k
decisions/s** at **33.083 µs p99**.

![Throughput and p99 latency for tinywindow and Redis across five JVM forks](benchmark/results/admission.png)

**Accuracy cost.** tinywindow rejected 2 of 12,288 eligible impressions. Redis
matched every decision. The two systems offer different guarantees. This short
run measured steady traffic without expiry, batching or failover.

**Capacity matters.** We sized the counters for 10,000 keys (6.76 MiB).
Increasing active keys from 10,000 to 20,000 without resizing raised the
median false rejection rate from 0.413% to 4.490% on this workload.
Size for peak distinct pairs per replica. See [routing, restarts and pod memory](examples/k8s-deployment).

![False rejection rate at 2,500 to 40,000 active keys](benchmark/results/capacity.png)

[Methods and limitations](docs/BENCHMARK.md) · [Timing data](benchmark/results/m4.csv) · [Accuracy data](benchmark/results/capacity.csv)

## Run the example

From the repository root, with JDK 17, CMake 3.20+, Make and a C compiler on Linux or macOS:

```sh
./kotlin/gradlew -p examples/quickstart run javaDemo
```

The [example app](examples/quickstart) builds the host JNI library automatically.
Kotlin accepts three impressions, rejects the fourth and prints a count of 3.
Java records one impression in its own counter and prints 1.

## Kotlin coroutines

Give each policy one instance and reuse it across requests. This example limits
each user and campaign pair to three impressions per hour and ten per day.

```kotlin
import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours

suspend fun main() {
    TinyWindow.withFrequencyCap(
        expectedPairs = 10_000,
        limits = mapOf(1.hours to 3, 24.hours to 10),
        maxCounterBytes = 8L * 1024 * 1024
    ) { cap ->
        repeat(4) { println(cap.tryRecord("user-7", "campaign-42")) }
        println(cap.count(1.hours, "user-7", "campaign-42"))
    }
}
```

**Call `tryRecord` once per admission.** It checks all limits and records in
every window on success. A rejected call consumes no quota. `count` only reads.
`withFrequencyCap` closes the instance when the workload exits, including cancellation.

For one rule, use `TinyWindow.withFrequencyCap(10_000, 1.hours, 3) { cap -> … }`
or create a long-lived cap with
`TinyWindow.frequencyCap(expectedPairs = 10_000, window = 1.hours, limit = 3)`.
Close it on shutdown. In Spring, [inject a singleton bean](examples/spring-boot-ad-server/README.md).
Creating a cap per request discards the history.

Inject `Admission` into services that only call `tryRecord`. The application
owns the cap and closes it. See [dispatcher choice and cancellation](docs/USAGE.md#coroutine-dispatch-and-cancellation).

<details>
<summary>Coroutine scheduling experiment</summary>

With eight coroutines on one caller thread targeting one key, dispatching
before taking the mutex raised throughput from 149k to 857k decisions/s.
With 1,024 keys on the default pool the difference was only 1%.
The SDK now dispatches first. These [historical measurements](docs/BENCHMARK.md)
predate the single-call JNI implementation.

![Coroutine lock order comparison for one and 1,024 keys on two dispatchers](benchmark/results/dispatch.png)

</details>

## Java

Use the synchronous API to record and query impressions. Separate reads and
writes do not reserve quota atomically.

```java
import io.tinywindow.TinyWindow;
import java.time.Duration;

public class JavaDemo {
    public static void main(String[] args) {
        var hour = Duration.ofHours(1);
        try (var cap = TinyWindow.frequencyCap(10_000, hour)) {
            cap.record("user-7", "campaign-42");
            System.out.println(cap.count(hour, "user-7", "campaign-42"));
        }
    }
}
```

## Add to a Gradle project

For a source checkout, add the SDK as a composite build in your app's `settings.gradle.kts`:

```kotlin
includeBuild("/path/to/tinywindow/kotlin")
```

In `build.gradle.kts` use the local project's coordinates:

```kotlin
repositories { mavenCentral() }
dependencies { implementation("io.github.hail-cali:tinywindow:0.1.0-SNAPSHOT") }
```

The included build supplies the snapshot. Local JARs contain the host library.
CI builds Linux amd64 and macOS arm64 natives. For read-only containers,
[provide the matching JNI library](examples/k8s-deployment/README.md) on
`java.library.path`.

## Operational limits

- **Accuracy.** Hash collisions can inflate counts. Whole slots can expire
  impressions early. A one-hour policy uses twelve five-minute slots. Each
  counter saturates at 65,535 per slot. Use limits from 1 through 65,535.
- **Capacity.** Size `expectedPairs` for peak distinct pairs in the longest
  window per instance. The example reserves about 6.8 MiB for counter arrays.
  `maxCounterBytes` checks these arrays before allocation. Budget separately for
  native metadata, the JVM and other instances. See [memory planning](docs/USAGE.md#memory-estimation).
- **Scope.** Replicas have independent state. Restarting clears it. Use consistent
  routing when a key must reach the same instance.
- **Concurrency.** Waiting for a key suspends the coroutine. Native work runs
  synchronously on the configured dispatcher. Cancellation after a write can
  drop the result, so an automatic retry may count twice.

## More examples and tests

[Counting, rate limiting, deduplication and Python](docs/USAGE.md) ·
[Algorithms](docs/ALGORITHM.md) · [Benchmarks](docs/BENCHMARK.md)

Run from the repository root:

```sh
./kotlin/gradlew -p kotlin test jar
cmake -S core -B core/build -DCMAKE_BUILD_TYPE=Release
cmake --build core/build --parallel
ctest --test-dir core/build --output-on-failure
```

[Apache 2.0 license](LICENSE)
