package io.tinywindow

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class CounterPlanTest {
    @Test
    fun budgetUsesEveryDistinctWindowBeforeAllocation() {
        val plan = CounterPlan(100, listOf(1.hours, 1.hours, 24.hours))
        assertEquals(2L * 5 * 1000 * 36, plan.counterBytes)
        assertFailsWith<IllegalArgumentException> { plan.checkBudget(plan.counterBytes - 1) }
        plan.checkBudget(plan.counterBytes)
        assertFailsWith<IllegalArgumentException> { CounterPlan(Long.MAX_VALUE, listOf(1.hours)) }
    }

    @Test
    fun unseenKeysAreUsuallyZeroAtExpectedCapacity() {
        val plan = CounterPlan(10_000, listOf(1.hours))
        WindowCounters("test", plan.windows, plan.params).use { c ->
            repeat(10_000) { c.record("user:$it") }
            val collisions = (10_000 until 20_000).count { c.count("user:$it", 1.hours) > 0 }
            assertTrue(collisions < 200, "Unexpected collisions: $collisions")
        }
    }
}
