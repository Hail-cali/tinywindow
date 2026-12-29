package io.tinywindow

import kotlinx.coroutines.*
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlin.time.Duration.Companion.hours

@org.junit.jupiter.api.Timeout(15)
class SuspendingFrequencyCapTest {
    private class ManualDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        val pending get() = tasks.size

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runNext() = tasks.removeFirst().run()
    }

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
    fun cancelledCallerOnSameDispatcherCannotReadOrConsumeQuota() = runBlocking(Dispatchers.Default) {
        TinyWindow.frequencyCap(100, 1.hours, 1).use { cap ->
            val caller = launch {
                cancel()
                assertFailsWith<CancellationException> { cap.tryRecord("user") }
                assertFailsWith<CancellationException> { cap.count(1.hours, "user") }
            }
            caller.join()
            assertEquals(0L, cap.count(1.hours, "user"))
            assertTrue(cap.tryRecord("user"))
        }
    }

    @Test
    fun cancellationOnReturnDoesNotUndoAdmission() = runBlocking {
        val caller = ManualDispatcher()
        val worker = ManualDispatcher()
        TinyWindow.frequencyCap(100, 1.hours, 1, dispatcher = worker).use { cap ->
            val request = launch(caller) {
                cap.tryRecord("user")
                fail("Cancelled caller received a result")
            }
            caller.runNext()
            worker.runNext() // JNI has finished, result is queued for the caller.
            request.cancel()
            caller.runNext()
            request.join()
            assertTrue(request.isCancelled)

            val count = async(start = CoroutineStart.UNDISPATCHED) { cap.count(1.hours, "user") }
            worker.runNext()
            assertEquals(1L, count.await())
        }
    }

    @Test
    fun cancelledDispatchDoesNotConsumeQuota() = runBlocking {
        // No stripe is held while waiting for dispatch.
        val dispatcher = ManualDispatcher()
        SuspendingFrequencyCap(100, 1.hours, 2, dispatcher = dispatcher).use { cap ->
            val first = async(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("a") }
            val waiter = launch(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("a") }
            val other = async(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("b") }
            assertEquals(3, dispatcher.pending)
            waiter.cancel()
            repeat(3) { dispatcher.runNext() }
            waiter.join()
            assertTrue(first.await())
            assertTrue(other.await())
            val next = async(start = CoroutineStart.UNDISPATCHED) { cap.tryRecord("a") }
            dispatcher.runNext()
            assertTrue(next.await())
        }
    }

    @Test
    fun closeBeforeDispatchRejectsQueuedAdmission() = runBlocking {
        val dispatcher = ManualDispatcher()
        val cap = SuspendingFrequencyCap(100, 1.hours, 1, dispatcher = dispatcher)
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            assertFailsWith<IllegalStateException> { cap.tryRecord("user") }
        }
        cap.close()
        dispatcher.runNext()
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
