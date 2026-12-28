package io.tinywindow

import kotlin.time.Duration

class FrequencyCap internal constructor(
    expectedPairs: Long,
    windows: List<Duration>,
    errorRate: Double
) : AutoCloseable {
    private val counters = WindowCounters("FrequencyCap", windows, CmsParams.legacy(expectedPairs, errorRate))
    val windows: List<Duration> get() = counters.windows

    fun record(vararg keys: String) = counters.record(compositeKey(keys))

    fun count(window: Duration, vararg keys: String): Long = counters.count(compositeKey(keys), window)

    fun countAll(vararg keys: String): Map<Duration, Long> = counters.countAll(compositeKey(keys))

    fun memoryUsage(): Long = counters.memoryUsage()

    override fun close() = counters.close()
}
