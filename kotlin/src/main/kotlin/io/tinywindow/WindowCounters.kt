package io.tinywindow

import java.util.Collections
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal fun Duration.checkedMillis(): Long {
    val ms = inWholeMilliseconds
    require(isFinite() && ms > 0 && ms.milliseconds == this) {
        "Duration must be a positive, finite number of whole milliseconds"
    }
    return ms
}

internal fun validateSizing(expectedItems: Long, errorRate: Double) {
    require(expectedItems > 0) { "Expected item count must be positive" }
    require(errorRate > 0 && errorRate < 1) { "errorRate must be between 0 and 1 (exclusive)" }
}

internal fun compositeKey(keys: Array<out String>): String = buildString {
    for (part in keys) append(part.length).append(':').append(part)
}

// All timestamps are process-local elapsed times, independent of wall clock changes.
private val origin = System.nanoTime()
internal fun elapsedMillis(): Long = 1L + (System.nanoTime() - origin) / 1_000_000L

// Serialize compound operations for the same key without retaining user keys.
internal class KeyLocks {
    private val locks = Array(256) { Any() }
    operator fun get(key: String): Any {
        val hash = key.hashCode()
        return locks[(hash xor (hash ushr 16)) and locks.lastIndex]
    }
}

internal class WindowCounters(
    name: String,
    expectedItems: Long,
    durations: List<Duration>,
    errorRate: Double,
    params: CmsParams
) : AutoCloseable {
    val windows: List<Duration> = Collections.unmodifiableList(durations.distinct())
    private val handles = LongArray(windows.size)
    private val locks = KeyLocks()
    private val guard: NativeGuard

    init {
        validateSizing(expectedItems, errorRate)
        require(windows.isNotEmpty()) { "Configure at least one window" }
        val configs = windows.map { SlotConfig.forWindow(it.checkedMillis()) }
        // Cleaner must only capture the pointers, never this instance.
        val pointers = handles
        guard = NativeGuard(name) { pointers.forEach { if (it != 0L) Native.tcmsDestroy(it) } }
        try {
            configs.forEachIndexed { i, config ->
                handles[i] = Native.tcmsCreate(
                    params.depth, params.width, config.numSlots, config.slotDurationMs
                )
                check(handles[i] != 0L) { "Failed to allocate Timing CMS for ${windows[i]}" }
            }
        } catch (failure: Throwable) {
            guard.close()
            throw failure
        }
    }

    private fun handle(window: Duration): Long {
        val index = windows.indexOf(window)
        require(index >= 0) { "Window $window not configured" }
        return handles[index]
    }

    private fun recordAt(key: String, now: Long) {
        for (ptr in handles) check(Native.tcmsRecord(ptr, key, now) == 0)
    }

    fun record(key: String) = guard.withRef {
        synchronized(locks[key]) { recordAt(key, elapsedMillis()) }
    }

    fun singleWindow(): Duration = windows.singleOrNull()
        ?: throw IllegalArgumentException("Specify a window when multiple windows are configured")

    fun tryRecord(key: String, window: Duration, limit: Long): Boolean = guard.withRef {
        require(limit in 1..65535L) { "limit must be in 1..65535 (16-bit slot counters)" }
        val ptr = handle(window)
        synchronized(locks[key]) {
            val now = elapsedMillis()
            val allowed = Native.tcmsCount(ptr, key, window.inWholeMilliseconds, now) < limit
            if (allowed) recordAt(key, now)
            allowed
        }
    }

    fun count(key: String, window: Duration): Long = guard.withRef {
        Native.tcmsCount(handle(window), key, window.inWholeMilliseconds, elapsedMillis())
    }

    fun countAll(key: String): Map<Duration, Long> = guard.withRef {
        val now = elapsedMillis()
        windows.indices.associate { i ->
            val window = windows[i]
            window to Native.tcmsCount(handles[i], key, window.inWholeMilliseconds, now)
        }
    }

    fun memoryUsage(): Long = guard.withRef { handles.sumOf(Native::tcmsMemoryUsage) }

    override fun close() = guard.close()
}

internal data class CmsParams(val depth: Int, val width: Int) {
    companion object {
        fun compute(expectedItems: Long, errorRate: Double): CmsParams {
            val d = Math.ceil(Math.log(1.0 / errorRate)).toInt().coerceIn(3, 10)
            val wTheory = (Math.E / errorRate).toLong()
            val wPractical = expectedItems / 10
            val w = maxOf(wTheory, wPractical, 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            return CmsParams(depth = d, width = w)
        }
    }
}

internal data class SlotConfig(val numSlots: Int, val slotDurationMs: Long) {
    companion object {
        fun forWindow(windowMs: Long): SlotConfig {
            require(windowMs > 0) { "Window must be at least one millisecond" }
            val targetSlots = when {
                windowMs <= 3_600_000L -> 12
                windowMs <= 86_400_000L -> 24
                else -> 28
            }
            val slotMs = 1 + (windowMs - 1) / targetSlots
            val slots = 1 + (windowMs - 1) / slotMs
            return SlotConfig(slots.toInt(), slotMs)
        }
    }
}
