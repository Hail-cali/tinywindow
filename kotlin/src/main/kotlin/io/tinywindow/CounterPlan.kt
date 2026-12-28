package io.tinywindow

import java.util.Collections
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.pow
import kotlin.time.Duration

/**
 * Immutable sizing for one counter instance. No native allocation until a factory is called.
 * [expectedKeys] is the peak distinct population of the longest window on this instance.
 * [errorRate] targets the probability of a nonzero estimate for an absent key under
 * uniform independent hashing. It is a sizing heuristic, not a relative count bound.
 */
class CounterPlan(
    val expectedKeys: Long,
    windows: List<Duration>,
    val errorRate: Double = 0.01
) {
    val windows: List<Duration> = Collections.unmodifiableList(windows.distinct())
    internal val params: CmsParams

    /** Counter arrays only. Allow extra space for native metadata and JVM allocations. */
    val counterBytes: Long

    init {
        validateSizing(expectedKeys, errorRate)
        require(this.windows.isNotEmpty()) { "Configure at least one window" }
        val slots = this.windows.sumOf { SlotConfig.forWindow(it.checkedMillis()).numSlots.toLong() }
        val depth = ceil(-ln(errorRate)).toInt().coerceIn(3, 10)
        // Solve (1 - exp(-keys / width)) ^ depth = errorRate.
        val width = ceil(-expectedKeys.toDouble() / ln1p(-errorRate.pow(1.0 / depth)))
        require(width <= Int.MAX_VALUE) { "Counter width exceeds JNI limits" }
        params = CmsParams(depth, width.toInt().coerceAtLeast(1000))
        counterBytes = Math.multiplyExact(2L * depth * params.width, slots)
    }

    internal fun checkBudget(maxCounterBytes: Long) {
        require(counterBytes <= maxCounterBytes) {
            "Need $counterBytes counter bytes, budget is $maxCounterBytes"
        }
    }
}
