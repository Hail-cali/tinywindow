package io.tinywindow

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class TinyWindowTest {
    @Test
    fun configuredFactoryReturnsSuspendingCap() = runBlocking {
        TinyWindow.frequencyCap(expectedPairs = 100, window = 1.hours, limit = 1).use { cap ->
            assertTrue(cap.tryRecord("user", "campaign"))
            assertFalse(cap.tryRecord("user", "campaign"))
            assertEquals(1L, cap.count(1.hours, "user", "campaign"))
        }
    }

    @Test
    fun cancellationClosesScopedCap() = runBlocking {
        val ready = CompletableDeferred<SuspendingFrequencyCap>()
        val job = launch {
            TinyWindow.withFrequencyCap(100, mapOf(1.hours to 3)) { cap ->
                ready.complete(cap)
                awaitCancellation()
            }
        }
        val cap = ready.await()
        job.cancelAndJoin()
        assertFailsWith<IllegalStateException> { cap.memoryUsage() }
        Unit
    }
}
