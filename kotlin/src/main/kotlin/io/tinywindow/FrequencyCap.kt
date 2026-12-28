package io.tinywindow

import kotlin.time.Duration
import kotlin.time.toKotlinDuration

class FrequencyCap private constructor(private val counters: WindowCounters) : AutoCloseable {
    internal constructor(expectedPairs: Long, windows: List<Duration>, errorRate: Double) :
        this(WindowCounters("FrequencyCap", windows, CmsParams.legacy(expectedPairs, errorRate)))

    internal constructor(plan: CounterPlan) :
        this(WindowCounters("FrequencyCap", plan.windows, plan.params))

    val windows: List<Duration> get() = counters.windows

    fun record(vararg keys: String) = counters.record(compositeKey(keys))

    fun count(window: Duration, vararg keys: String): Long = counters.count(compositeKey(keys), window)

    fun count(window: java.time.Duration, vararg keys: String): Long =
        counters.count(compositeKey(keys), window.toKotlinDuration())

    fun countAll(vararg keys: String): Map<Duration, Long> = counters.countAll(compositeKey(keys))

    fun memoryUsage(): Long = counters.memoryUsage()

    override fun close() = counters.close()
}
