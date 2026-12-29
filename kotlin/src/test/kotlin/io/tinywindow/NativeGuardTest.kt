package io.tinywindow

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeGuardTest {
    @Test
    fun closeDefersDestructionUntilLastReferenceEvenOnFailure() {
        var destroyed = 0
        val guard = NativeGuard("test") { destroyed++ }
        assertFailsWith<IllegalArgumentException> {
            guard.withRef {
                guard.withRef { guard.close() }
                assertFailsWith<IllegalStateException> { guard.withRef {} }
                assertEquals(0, destroyed)
                throw IllegalArgumentException()
            }
        }
        guard.close()
        assertEquals(1, destroyed)
    }
}
