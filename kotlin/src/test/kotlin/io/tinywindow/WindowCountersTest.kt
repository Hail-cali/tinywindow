package io.tinywindow

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

class WindowCountersTest {
    @Test
    fun invalidSettingsFailBeforeAllocation() {
        for (window in listOf(Duration.ZERO, Duration.INFINITE, 10.microseconds, (-1).hours)) {
            assertFailsWith<IllegalArgumentException> { TinyWindow.frequencyCap(100, listOf(window)) }
        }
        assertFailsWith<IllegalArgumentException> { TinyWindow.rateLimiter(0, listOf(1.hours)) }
        assertFailsWith<IllegalArgumentException> { TinyWindow.frequencyCap(1, emptyList()) }
        assertFailsWith<IllegalArgumentException> { TinyWindow.frequencyCap(1, listOf(1.hours), Double.NaN) }
    }

    @Test
    fun snapshotsWindowsAndHandlesShortDurations() {
        val windows = mutableListOf(1.hours, 1.hours)
        TinyWindow.frequencyCap(100, windows).use { cap ->
            windows.clear()
            assertEquals(listOf(1.hours), cap.windows)
            cap.record("a:b", "c")
            assertEquals(0L, cap.count(1.hours, "a", "b:c"))
        }
        assertEquals(SlotConfig(5, 1), SlotConfig.forWindow(5.milliseconds.checkedMillis()))
    }

    @Test
    fun closeDefersCleanupUntilLastReference() {
        var destroyed = 0
        val guard = NativeGuard("test") { destroyed++ }
        guard.withRef {
            guard.close()
            assertEquals(0, destroyed)
            assertFailsWith<IllegalStateException> { guard.withRef {} }
        }
        guard.close()
        assertEquals(1, destroyed)
    }
}
