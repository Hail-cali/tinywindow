package io.tinywindow

import kotlin.time.Duration

class FrequencyCap internal constructor(
    expectedPairs: Long,
    windows: List<Duration>,
    errorRate: Double,
    params: CmsParams
) : AutoCloseable {
    internal constructor(expectedPairs: Long, windows: List<Duration>, errorRate: Double) :
        this(expectedPairs, windows, errorRate, CmsParams.compute(expectedPairs, errorRate))


    private val counters = WindowCounters("FrequencyCap", expectedPairs, windows, errorRate, params)
    val windows: List<Duration> get() = counters.windows

    fun record(vararg keys: String) = counters.record(compositeKey(keys))

    fun count(window: Duration, vararg keys: String): Long = counters.count(compositeKey(keys), window)

    fun countAll(vararg keys: String): Map<Duration, Long> = counters.countAll(compositeKey(keys))

    fun memoryUsage(): Long = counters.memoryUsage()

    override fun close() = counters.close()
}
