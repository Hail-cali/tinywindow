package io.tinywindow

import kotlin.time.Duration
import kotlin.time.toKotlinDuration

object TinyWindow {

    /** Synchronous counter with explicit capacity planning. */
    @JvmStatic
    @JvmOverloads
    fun frequencyCap(plan: CounterPlan, maxCounterBytes: Long = Long.MAX_VALUE): FrequencyCap {
        plan.checkBudget(maxCounterBytes)
        return FrequencyCap(plan)
    }

    @JvmStatic
    @JvmOverloads
    fun frequencyCap(
        expectedPairs: Long,
        window: java.time.Duration,
        maxCounterBytes: Long = Long.MAX_VALUE
    ): FrequencyCap = frequencyCap(CounterPlan(expectedPairs, listOf(window.toKotlinDuration())), maxCounterBytes)

    fun frequencyCap(
        expectedPairs: Long,
        windows: List<Duration>,
        errorRate: Double = 0.01
    ): FrequencyCap {
        return FrequencyCap(expectedPairs, windows, errorRate)
    }

    fun rateLimiter(
        expectedKeys: Long,
        windows: List<Duration>,
        errorRate: Double = 0.01
    ): RateLimiter {
        return RateLimiter(expectedKeys, windows, errorRate)
    }

    fun dedup(
        expectedItems: Long,
        ttl: Duration,
        errorRate: Double = 0.001
    ): Dedup {
        return Dedup(expectedItems, ttl, errorRate)
    }
}
