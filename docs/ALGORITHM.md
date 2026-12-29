# Algorithm Design

## Admission path

The Kotlin cap switches to its configured dispatcher before locking. If the
caller already uses that dispatcher instance, it runs directly. The composite
key selects one of 256 coroutine mutexes. The mutex serializes check and
record for that key within the instance. Waiting for the worker or resuming
the caller holds no mutex.
Both paths check cancellation before entering JNI. An uncontended
[Mutex.lock](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.sync/-mutex/lock.html)
can succeed without checking cancellation.

`WindowCounters` pins the immutable rules and sketches together for one JNI call.
C hashes the key once, checks every limit at the same timestamp and records
only if all pass. Each sketch protects its own rotation. A concurrent reader
can see intermediate writes across windows. Replicas keep independent state.

## Timing Count-Min Sketch

### Standard Count-Min Sketch (CMS)

A CMS is a probabilistic data structure for frequency counting:
- `d` independent hash functions mapping items to `w` columns
- Each `record(item)` increments `d` counters
- `count(item)` returns the minimum across `d` rows
- Guarantee: estimate >= true count (never underestimates)
- Error bound: with probability `1-delta`, error < `epsilon * N`
  - `w = ceil(e/epsilon)`, `d = ceil(ln(1/delta))`

### Time Extension

Timing CMS adds a third dimension: **time slots**.

```
Standard CMS:     d x w          (2D counter array)
Timing CMS:       d x w x t     (3D counter array)
```

Each time slot covers a fixed duration (e.g., 5 minutes). When time advances:
1. Compute how many slots have elapsed
2. Zero-fill the newly active slot(s)
3. Advance the circular pointer

Querying over a window of duration `W`:
1. Determine how many slots `s` cover `W`
2. For each row: sum counters across `s` slots, starting from active
3. Return the minimum row sum (standard CMS min-of-rows)

### Kirsch-Mitzenmacher Optimization

Instead of `d` independent hash functions, we use 2 hashes and derive `d`:

```
h_i(x) = h1(x) + i * h2(x)
```

This reduces hashing work. The derived indices need not be independent,
so validate collision rates with representative keys. The standard CMS
bound above assumes unsaturated counters. Slot boundaries and 16-bit
saturation can cause time-window estimates to fall below the true count.

### Memory Layout

Counters are stored in a single contiguous, cache-line-aligned block:

```
counters[(slot * depth + row) * width + col]
```

Each slot occupies a contiguous range so rotation can clear it with one memset.
A query reads across slots. It stops a row once its sum cannot improve the
minimum and exits immediately on a zero row. Storage remains two bytes per cell.

## Sliding Bloom Filter

For deduplication, we use a time-slotted Bloom filter:
- Each slot has its own bit array
- Insert: set bits in the active slot
- Query: check if ALL hash bits are set in ANY slot within the window (union)
- Expiry: zero-fill stale slots on time advance

For `t` slots, `n = expected_items / t` assumes uniform traffic:
- `m = ceil(-n * ln(fp / t) / ln(2)^2)` bits per slot, at least 64
- `k = ceil((m / n) * ln(2))` using the unrounded bit estimate, clamped to 1–30

## Window Manager

A shared component that tracks time progression:
- Maintains a circular slot pointer and last-advance timestamp
- `advance(now)` consumes all elapsed time and returns at most one ring of slots to clear
- Callers are responsible for clearing stale data
- Idempotent: multiple calls with the same timestamp are no-ops
