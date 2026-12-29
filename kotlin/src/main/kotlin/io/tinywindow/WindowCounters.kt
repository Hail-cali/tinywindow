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
    params: CmsParams,
    limits: Map<Duration, Int>? = null
) : AutoCloseable {
    val windows: List<Duration> = Collections.unmodifiableList(durations.distinct())

    private class Resources(size: Int) : () -> Unit {
        val handles = LongArray(size)
        var rules = 0L

        override fun invoke() {
            if (rules != 0L) Native.destroyRules(rules)
            handles.forEach { if (it != 0L) Native.tcmsDestroy(it) }
        }
    }

    private val resources = Resources(windows.size)
    private val handles = resources.handles
    private val guard: NativeGuard

    init {
        require(windows.isNotEmpty()) { "Configure at least one window" }
        val configs = windows.map { SlotConfig.forWindow(it.checkedMillis()) }
        guard = NativeGuard(name, resources)
        try {
            configs.forEachIndexed { i, config ->
                handles[i] = Native.tcmsCreate(
                    params.depth, params.width, config.numSlots, config.slotDurationMs
                )
                check(handles[i] != 0L) { "Failed to allocate Timing CMS for ${windows[i]}" }
            }
            if (limits != null) {
                resources.rules = Native.createRules(
                    handles,
                    LongArray(windows.size) { windows[it].inWholeMilliseconds },
                    IntArray(windows.size) { limits.getValue(windows[it]) }
                )
                check(resources.rules != 0L) { "Failed to allocate admission rules" }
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

    fun record(key: String) = guard.withRef {
        val now = elapsedMillis()
        for (ptr in handles) check(Native.tcmsRecord(ptr, key, now) == 0)
    }

    // The caller serializes admissions for this key.
    fun tryRecord(key: String): Boolean = guard.withRef {
        check(resources.rules != 0L) { "No admission rules configured" }
        Native.tryRecord(resources.rules, key, elapsedMillis())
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

    fun memoryUsage(): Long = guard.withRef {
        val policyBytes = if (resources.rules == 0L) 0L else Native.rulesMemoryUsage(resources.rules)
        handles.sumOf(Native::tcmsMemoryUsage) + policyBytes
    }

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
