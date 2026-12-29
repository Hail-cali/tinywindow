package io.tinywindow

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.toKotlinDuration

object TinyWindow {
    /** Create once at startup. The returned cap exposes suspend tryRecord and count. */
    fun frequencyCap(
        expectedPairs: Long,
        window: Duration,
        limit: Int,
        errorRate: Double = 0.01,
        maxCounterBytes: Long = Long.MAX_VALUE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default
    ): SuspendingFrequencyCap =
        SuspendingFrequencyCap(expectedPairs, window, limit, errorRate, maxCounterBytes, dispatcher)

    /** Each admission must satisfy every configured limit. */
    fun frequencyCap(
        expectedPairs: Long,
        limits: Map<Duration, Int>,
        errorRate: Double = 0.01,
        maxCounterBytes: Long = Long.MAX_VALUE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default
    ): SuspendingFrequencyCap =
        SuspendingFrequencyCap(expectedPairs, limits, errorRate, maxCounterBytes, dispatcher)

    /** Scope a single limit to the lifetime of a suspending workload. */
    suspend fun <T> withFrequencyCap(
        expectedPairs: Long,
        window: Duration,
        limit: Int,
        errorRate: Double = 0.01,
        maxCounterBytes: Long = Long.MAX_VALUE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        block: suspend (SuspendingFrequencyCap) -> T
    ): T = withFrequencyCap(
        expectedPairs, mapOf(window to limit), errorRate, maxCounterBytes, dispatcher, block
    )

    /**
     * Own a cap for a suspending workload, including allocation and cleanup on [dispatcher].
     * Scope the whole workload here. Creating a cap per request resets the history.
     */
    suspend fun <T> withFrequencyCap(
        expectedPairs: Long,
        limits: Map<Duration, Int>,
        errorRate: Double = 0.01,
        maxCounterBytes: Long = Long.MAX_VALUE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
        block: suspend (SuspendingFrequencyCap) -> T
    ): T = withContext(dispatcher) {
        frequencyCap(expectedPairs, limits, errorRate, maxCounterBytes, dispatcher).use { block(it) }
    }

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

    /** Existing synchronous counting API. */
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
