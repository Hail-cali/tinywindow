# Benchmark Results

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

## JVM Benchmarks (via JNI)

| Operation | Target | Notes |
|-----------|--------|-------|
| record() | < 5us (p99) | Includes JNI overhead (~200ns) |
| count() | < 10us (p99) | Includes JNI + string encoding |
| countAll() (3 windows) | < 20us (p99) | 3x count() calls |

## Interpreting results

The C microbenchmark excludes coroutine dispatch, JNI string conversion and
the cost of a multi-window decision. Measure these together in your service.
For memory comparisons use the same key cardinality, window lengths and
error target. The legacy and planned JVM factories allocate different widths.

## Methodology

- C benchmarks: `clock_gettime(CLOCK_MONOTONIC)`, 1M iterations, single-threaded
- JVM smoke test: `measureTime` for aggregate throughput, without percentile sampling
- Hardware: Apple M-series / Linux x86_64
