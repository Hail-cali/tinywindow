package io.tinywindow

import kotlinx.coroutines.*
import kotlin.test.*
import kotlin.time.Duration.Companion.hours

class SuspendingFrequencyCapTest {
    @Test
    fun replicasAndReplacementsHaveIndependentHistory() = runBlocking {
        suspend fun exhaust(cap: SuspendingFrequencyCap) {
            repeat(3) { assertTrue(cap.tryRecord("user", "campaign")) }
            assertFalse(cap.tryRecord("user", "campaign"))
        }

        TinyWindow.withFrequencyCap(100, 1.hours, 3) { stable ->
            exhaust(stable)
            repeat(2) { // Original peer and its replacement
                TinyWindow.withFrequencyCap(100, 1.hours, 3) { peer -> exhaust(peer) }
                assertFalse(stable.tryRecord("user", "campaign"))
            }
        }
    }

    @Test
    fun singleRuleClosesOnCancellation() = runBlocking {
        val ready = CompletableDeferred<SuspendingFrequencyCap>()
        val worker = launch {
            TinyWindow.withFrequencyCap(100, 1.hours, 1) { cap ->
                assertTrue(cap.tryRecord("user"))
                assertFalse(cap.tryRecord("user"))
                ready.complete(cap)
                awaitCancellation()
            }
        }
        val cap = ready.await()
        worker.cancelAndJoin()
        assertFailsWith<IllegalStateException> { cap.count(1.hours, "user") }
        Unit
    }

    @Test
    fun parallelAdmissionsRespectEveryWindow() = runBlocking {
        val rules = mutableMapOf(1.hours to 10, 24.hours to 3)
        SuspendingFrequencyCap(100, rules).use { cap ->
            rules.clear()
            val accepted = List(1000) {
                async(Dispatchers.Default) { cap.tryRecord("user", "ad") }
            }.awaitAll()
            assertEquals(3, accepted.count { it })
            assertEquals(3L, cap.count(1.hours, "user", "ad"))
            assertEquals(3L, cap.count(24.hours, "user", "ad"))
            assertTrue(cap.tryRecord("another", "ad"))
        }
    }

    @Test
    fun cancelledDispatchDoesNotConsumeQuota() = runBlocking {
        // No stripe is held while waiting for dispatch.
        val queued = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        val dispatcher = java.util.concurrent.Executor { queued.add(it) }.asCoroutineDispatcher()
        SuspendingFrequencyCap(100, 1.hours, 2, dispatcher = dispatcher).use { cap ->
            val first = async(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("a") }
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("a") }
            val other = async(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("b") }
            assertEquals(3, queued.size)
            waiter.cancel()
            repeat(3) { queued.remove().run() }
            waiter.join()
            assertTrue(first.await())
            assertTrue(other.await())
            val next = async(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("a") }
            queued.remove().run()
            assertTrue(next.await())
        }
    }

    @Test
    fun closeBeforeDispatchRejectsQueuedAdmission() = runBlocking {
        val queued = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        val dispatcher = java.util.concurrent.Executor { queued.add(it) }.asCoroutineDispatcher()
        val cap = SuspendingFrequencyCap(100, 1.hours, 1, dispatcher = dispatcher)
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            assertFailsWith<IllegalStateException> { cap.tryRecord("user") }
        }
        cap.close()
        queued.remove().run()
        request.join()
    }

    @Test
    fun invalidLimitsAndExcessMemoryFailAtStartup() {
        assertFailsWith<IllegalArgumentException> { SuspendingFrequencyCap(100, 1.hours, 0) }
        assertFailsWith<IllegalArgumentException> {
            SuspendingFrequencyCap(100_000, 1.hours, 3, maxCounterBytes = 1024)
        }
    }
}
