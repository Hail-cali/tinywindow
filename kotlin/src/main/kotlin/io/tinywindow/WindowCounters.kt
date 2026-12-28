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

internal class WindowCounters(
    name: String,
    durations: List<Duration>,
    params: CmsParams
) : AutoCloseable {
    val windows: List<Duration> = Collections.unmodifiableList(durations.distinct())
    private val handles = LongArray(windows.size)
    private val guard: NativeGuard

    init {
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
        recordAt(key, elapsedMillis())
    }

    // The caller serializes admissions for this key. Pin all handles for one decision.
    fun tryRecord(key: String, limits: Map<Duration, Int>): Boolean = guard.withRef {
        val now = elapsedMillis()
        for (i in handles.indices) {
            val window = windows[i]
            val count = Native.tcmsCount(handles[i], key, window.inWholeMilliseconds, now)
            if (count >= limits.getValue(window)) return@withRef false
        }
        recordAt(key, now)
        true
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
        fun legacy(expectedItems: Long, errorRate: Double): CmsParams {
            validateSizing(expectedItems, errorRate)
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
