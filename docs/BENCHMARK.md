# Frequency cap experiments

**Question.** What does local approximate counting save, what errors does it
introduce, and how much does coroutine scheduling matter? These experiments
measure an admission decision, including key handling, checks and any writes.

## 1. Local estimates vs shared exact state

![One caller admission](../benchmark/results/admission.png)

| Backend | Decisions/s | p50 (µs) | p99 (µs) | Wrong rejections / eligible |
|---|---:|---:|---:|---:|
| tinywindow, Kotlin suspend API | 1,913,701 | 0.541 | 1.125 | 2 / 12,288 |
| Redis, one Lua invocation | 51,698 | 18.750 | 33.083 | 0 / 12,288 |

One closed-loop caller on `Dispatchers.Default` visited 4,096 keys in order
four times. Rules were three admissions per hour and ten per day. No window
expired, so the first three passes were eligible and the fourth was blocked.
Every measured round produced the same two disagreements. Replaying the same
keys does not give independent accuracy samples.

- tinywindow used 10,000 expected pairs and the default 0.01 sizing parameter.
  Calls to `tryRecord` included JNI, the striped mutex and coroutine context handling.
- Redis used a persistent TCP loopback connection with Jedis 5.2.0. One
  `EVALSHA` per decision pruned a sorted set, checked both windows using server
  time, then inserted a unique event and refreshed expiry on success.
  Connection setup, script loading, native allocation and cleanup were untimed.
- This measures two deployment choices with different semantics. Redis keeps
  exact per-event state accessible to other clients. The local sketch uses a
  fixed allocation and loses history on restart. A single outstanding request
  does not measure Redis saturation, pipelining or remote network latency.

## 2. Fixed memory vs decision errors

![Accuracy as distinct keys grow](../benchmark/results/capacity.png)

The same two limits and 10,000-key plan allocated 7,091,280 bytes of counters
at every load. The SDK reported 7,091,824 native bytes including metadata,
excluding the JVM and allocator overhead. Each of five deterministic key sets
per size used a fresh instance and four passes. False rejection rate is the
fraction denied among the first three passes. False admissions count accepted
requests on the fourth pass.

| Distinct keys | Median false rejection | Range | False admissions |
|---:|---:|---:|---:|
| 2,500 | 0.000% | 0.000–0.000% | 0 |
| 5,000 | 0.033% | 0.007–0.053% | 0 |
| 10,000 | 0.413% | 0.370–0.427% | 0 |
| 20,000 | 4.490% | 4.455–4.582% | 0 |
| 40,000 | 24.465% | 24.400–24.563% | 0 |

Size for peak distinct keys per replica, then replay representative traffic.
The sizing parameter estimates absent-key collisions, not the rejection rate.
These runs do not test early expiry at slot boundaries, restarts or routing
across replicas. Zero extra admissions here is not a strict quota guarantee.

## 3. Coroutine scheduling

![Lock placement across workloads](../benchmark/results/dispatch.png)

Eight closed-loop callers each issued 2,048 requests against one instance.
Both limits were 65,535 so every operation exercised the write path. We checked
all acceptance results and the final count for the single key. The caller
dispatcher was either a single-thread executor or `Dispatchers.Default`.
Both variants ran the native calls on `Dispatchers.Default`.

The baseline acquires the stripe before `withContext`. It holds the mutex while
waiting for dispatch and for the result to resume on the caller. The
[experimental patch](../benchmark/dispatch.patch) acquires the mutex inside
`withContext` and releases it before returning. Both variants retain
`suspend`, cancellation checks and the same 256 mutexes.

| Caller / distinct keys | Baseline decisions/s | Candidate decisions/s | Baseline p99 (µs) | Candidate p99 (µs) |
|---|---:|---:|---:|---:|
| Single thread / 1 | 148,870 | 857,221 | 66.250 | 33.375 |
| Single thread / 1,024 | 377,059 | 393,421 | 61.542 | 51.250 |
| Default pool / 1 | 990,426 | 1,110,886 | 19.792 | 19.625 |
| Default pool / 1,024 | 1,600,162 | 1,617,613 | 16.375 | 13.333 |

The largest gain occurred when one caller thread repeatedly switched dispatchers
under single-key contention. In the distributed-key pool case the candidate's
fork p99 ranged from 6.833 to 148.458 µs. Its median alone is weak evidence of
a tail-latency improvement. Moving the mutex also changes queue order and how
many calls reach the worker pool. This experiment is not a Spring load test.

## Independent rerun

A [second run](../benchmark/results/m4-repeat.csv) with five new JVMs per
variant yielded 1,938,906 decisions/s at 1.250 µs p99 for tinywindow and
51,933 decisions/s at 33.125 µs p99 for Redis. The two disagreements repeated.
Capacity measurements were identical. In the single-thread, single-key case,
dispatch-first reached 843,452 decisions/s against 149,070 for lock-first.
With distributed keys on the default pool, throughput differed by less than
0.1% and candidate p99 was slightly higher (32.000 vs 31.666 µs).
The charts show the first run only.

## Method and reproduction

- SDK revision `5080297`, Apple M4 (10 logical CPUs), macOS 26.6 arm64,
  Temurin 17.0.20.1, 512 MiB fixed JVM heap, Kotlin 1.9.24, coroutines 1.8.1.
  Redis 7.2.7 ran on the same host with persistence disabled.
- Five fresh JVMs per scheduling variant, alternating launch order. Backend
  replay ran in the baseline JVMs after the scheduling tests, alternating
  Redis and tinywindow order. Two warm-up rounds preceded five measured rounds
  per case. Each round started with empty state.
- `System.nanoTime()` measured individual calls. Each round's throughput uses
  elapsed wall time for the whole loop, including coroutine launch and join in
  the concurrent cases. Latencies use sorted zero-based index `floor(n × p)`.
  For each metric, take the median across rounds in each JVM, then the median
  of those five values. Whiskers show their range, not confidence intervals.
- The [timing CSV](../benchmark/results/m4.csv) includes warm-ups (rounds −2,
  −1). The [capacity CSV](../benchmark/results/capacity.csv) uses five key sets
  in one JVM. Neither experiment measures open-loop queue growth or long-term
  GC behavior.

From the repository root with JDK 17, CMake, Make, a C compiler, Git, patch,
Python 3 and `redis-server` on PATH, set `JAVA_HOME` and run:

```sh
REVISION=5080297 bash benchmark/run.sh > benchmark/results/m4.csv
./kotlin/gradlew -q -p benchmark capacity | grep -E '^(trace,|[0-9]+,)' > benchmark/results/capacity.csv
python3 -m pip install matplotlib==3.11.2
python3 benchmark/plot.py
```

The [runner](../benchmark/run.sh) builds two temporary copies, starts an
isolated Redis process on a loopback port and stops it on exit. Capacity uses
the current checkout. Use the original SDK revision for an exact reproduction.
See [admission](../benchmark/src/main/kotlin/Admission.kt) and
[capacity](../benchmark/src/main/kotlin/Capacity.kt) workloads.

## C Core Benchmarks

Run with: `cd core && mkdir build && cd build && cmake -DCMAKE_BUILD_TYPE=Release .. && make && ./bench_throughput`

### Apple M-series (ARM64)

Historical C measurements. Rerun on your target hardware after changes to slot layout and locking.

| Operation | Latency | Throughput |
|-----------|---------|------------|
| MurmurHash3_x86_128 (per key) | ~76 ns | 13.2 M/s |
| TimingCMS `record` | ~90 ns | 11.1 M/s |
| TimingCMS `count` (12 slots) | ~116 ns | 8.6 M/s |
| SlidingBF `insert` | ~61 ns | 16.5 M/s |
| SlidingBF `query` | ~58 ns | 17.4 M/s |

Configuration: depth=5, width=50000, 12 slots x 5min (1h window).

### Memory Usage

| Configuration | Memory |
|--------------|--------|
| TimingCMS (d=5, w=50000, 12 slots) | 5.72 MiB |
| SlidingBF (1M items, fp=0.01, 12 slots) | ~1.76 MiB |
| 3-window CMS (d=5, w=50000, 12+24+28 slots) | 30.52 MiB of counters |
