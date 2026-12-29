package io.tinywindow

import kotlinx.coroutines.runBlocking
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class SpringLifecycleTest {
    @Configuration(proxyBeanMethods = false)
    class Config {
        @Bean(destroyMethod = "close")
        fun impressionCap() = TinyWindow.frequencyCap(
            expectedPairs = 100,
            limits = mapOf(1.hours to 3, 24.hours to 10),
            maxCounterBytes = 1_048_576
        )
    }

    private class Impressions(private val admission: Admission) {
        suspend fun tryServe(user: String, campaign: String) = admission.tryRecord(user, campaign)
    }

    @Test
    fun serviceCanTestRejectionWithoutNativeState() = runBlocking {
        val service = Impressions(Admission { keys ->
            assertTrue(keys.contentEquals(arrayOf("user", "campaign")))
            false
        })
        assertFalse(service.tryServe("user", "campaign"))
    }

    @Test
    fun singletonClosesWithApplicationContext() {
        val cap = AnnotationConfigApplicationContext(Config::class.java, Impressions::class.java).use { context ->
            val bean = context.getBean(SuspendingFrequencyCap::class.java)
            assertSame(bean, context.getBean("impressionCap"))
            assertSame(bean, context.getBean(Admission::class.java))
            val service = context.getBean(Impressions::class.java)
            runBlocking {
                assertTrue(service.tryServe("user", "campaign"))
                assertEquals(1L, bean.count(1.hours, "user", "campaign"))
            }
            bean
        }
        assertFailsWith<IllegalStateException> { cap.memoryUsage() }
        assertFailsWith<IllegalStateException> { runBlocking { cap.tryRecord("user", "campaign") } }
    }
}
