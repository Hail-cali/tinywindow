package io.tinywindow

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
) : AutoCloseable {
    constructor(
        expectedPairs: Long,
        window: Duration,
        limit: Int,
        errorRate: Double = 0.01,
        maxCounterBytes: Long = Long.MAX_VALUE,
        dispatcher: CoroutineDispatcher = Dispatchers.Default
    ) : this(expectedPairs, mapOf(window to limit), errorRate, maxCounterBytes, dispatcher)

    private val policy = limits.toMap()
    private val counters: WindowCounters
    // Bounded even for millions of keys. Colliding stripes share a queue, never a count.
    private val stripes = Array(256) { Mutex() }

    init {
        require(policy.values.all { it in 1..65535 }) { "Limits must be in 1..65535" }
        val plan = CounterPlan(expectedPairs, policy.keys.toList(), errorRate)
        plan.checkBudget(maxCounterBytes)
        counters = WindowCounters("SuspendingFrequencyCap", plan.windows, plan.params)
    }

    /** Record in every window if all configured limits allow it. */
    suspend fun tryRecord(vararg keys: String): Boolean {
        require(keys.isNotEmpty()) { "Provide at least one key" }
        val key = compositeKey(keys)
        val hash = key.hashCode()
        val stripe = stripes[(hash xor (hash ushr 16)) and stripes.lastIndex]
        return withContext(dispatcher) {
            stripe.withLock {
                ensureActive()
                counters.tryRecord(key, policy)
            }
        }
    }

    /** Read an estimate without consuming a permit. */
    suspend fun count(window: Duration, vararg keys: String): Long {
        require(keys.isNotEmpty()) { "Provide at least one key" }
        val key = compositeKey(keys)
        return withContext(dispatcher) { counters.count(key, window) }
    }

    fun memoryUsage(): Long = counters.memoryUsage()

    override fun close() = counters.close()
}
