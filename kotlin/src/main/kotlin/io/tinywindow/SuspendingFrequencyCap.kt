package io.tinywindow

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration

/**
 * One shared instance per policy. All limits apply to each accepted impression.
 * Counts are approximate, local to this process and lost on restart.
 *
 * Waiting for a key is cancellable. A started JNI write cannot be rolled back,
 * even if cancellation prevents delivery of the result. Do not retry blindly.
 */
class SuspendingFrequencyCap(
    expectedPairs: Long,
    limits: Map<Duration, Int>,
    errorRate: Double = 0.01,
    maxCounterBytes: Long = Long.MAX_VALUE,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) : Admission, AutoCloseable {
    constructor(
        expectedPairs: Long,
        window: Duration,
        limit: Int,
        errorRate: Double = 0.01,
        maxCounterBytes: Long = Long.MAX_VALUE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default
    ) : this(expectedPairs, mapOf(window to limit), errorRate, maxCounterBytes, dispatcher)

    private val counters: WindowCounters
    // Bounded even for millions of keys. Colliding stripes share a queue, never a count.
    private val stripes = Array(256) { Mutex() }

    init {
        val policy = limits.toMap()
        require(policy.values.all { it in 1..65535 }) { "Limits must be in 1..65535" }
        val plan = CounterPlan(expectedPairs, policy.keys.toList(), errorRate)
        plan.checkBudget(maxCounterBytes)
        counters = WindowCounters("SuspendingFrequencyCap", plan.windows, plan.params, policy)
    }

    /** Record in every window if all configured limits allow it. */
    override suspend fun tryRecord(vararg keys: String): Boolean {
        require(keys.isNotEmpty()) { "Provide at least one key" }
        val key = compositeKey(keys)
        val hash = key.hashCode()
        val stripe = stripes[(hash xor (hash ushr 16)) and stripes.lastIndex]
        return onDispatcher {
            stripe.withLock {
                currentCoroutineContext().ensureActive()
                counters.tryRecord(key)
            }
        }
    }

    /** Read an estimate without consuming a permit. */
    suspend fun count(window: Duration, vararg keys: String): Long {
        require(keys.isNotEmpty()) { "Provide at least one key" }
        val key = compositeKey(keys)
        return onDispatcher {
            currentCoroutineContext().ensureActive()
            counters.count(key, window)
        }
    }

    // Skip the child scope only on the configured dispatcher. Both paths check
    // cancellation immediately before JNI, including after an uncontended lock.
    private suspend inline fun <T> onDispatcher(crossinline action: suspend () -> T): T {
        if (currentCoroutineContext()[ContinuationInterceptor] === dispatcher) return action()
        return withContext(dispatcher) { action() }
    }

    fun memoryUsage(): Long = counters.memoryUsage()

    override fun close() = counters.close()
}
