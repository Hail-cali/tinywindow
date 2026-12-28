package io.tinywindow

import kotlin.time.Duration

class RateLimiter internal constructor(
    expectedKeys: Long,
    windows: List<Duration>,
    errorRate: Double,
    params: CmsParams
) : AutoCloseable {
    internal constructor(expectedKeys: Long, windows: List<Duration>, errorRate: Double) :
        this(expectedKeys, windows, errorRate, CmsParams.compute(expectedKeys, errorRate))


    private val counters = WindowCounters("RateLimiter", expectedKeys, windows, errorRate, params)
    val windows: List<Duration> get() = counters.windows

    fun record(key: String) = counters.record(key)

    fun count(key: String, window: Duration): Long = counters.count(key, window)

    fun isLimited(key: String, window: Duration, limit: Long): Boolean = count(key, window) >= limit

    override fun close() = counters.close()
}
