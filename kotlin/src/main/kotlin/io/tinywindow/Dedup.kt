package io.tinywindow

import kotlin.time.Duration

class Dedup internal constructor(
    expectedItems: Long,
    val ttl: Duration,
    errorRate: Double
) : AutoCloseable {

    // Register cleanup before allocating. The Cleaner must never retain Dedup.
    private class BloomHandle : () -> Unit {
        var pointer = 0L
        override fun invoke() {
            if (pointer != 0L) Native.sbfDestroy(pointer)
        }
    }

    private val resource = BloomHandle()
    private val guard = NativeGuard("Dedup", resource)
    private val handle get() = resource.pointer

    init {
        validateSizing(expectedItems, errorRate)
        val slots = SlotConfig.forWindow(ttl.checkedMillis())
        guard.withRef {
            resource.pointer = Native.sbfCreate(
                expectedItems, errorRate, slots.numSlots, slots.slotDurationMs
            )
            check(handle != 0L) { "Failed to allocate Sliding Bloom Filter" }
        }
    }

    fun mightContain(vararg keys: String): Boolean = guard.withRef {
        val key = compositeKey(keys)
        Native.sbfMightContain(handle, key, ttl.inWholeMilliseconds, elapsedMillis())
    }

    fun record(vararg keys: String) = guard.withRef {
        val key = compositeKey(keys)
        Native.sbfInsert(handle, key, elapsedMillis()).also { check(it == 0) }
    }

    fun isDuplicate(vararg keys: String): Boolean = guard.withRef {
        val key = compositeKey(keys)
        val now = elapsedMillis()
        val seen = Native.sbfMightContain(handle, key, ttl.inWholeMilliseconds, now)
        check(Native.sbfInsert(handle, key, now) == 0)
        seen
    }

    fun memoryUsage(): Long = guard.withRef {
        Native.sbfMemoryUsage(handle)
    }

    override fun close() = guard.close()
}
