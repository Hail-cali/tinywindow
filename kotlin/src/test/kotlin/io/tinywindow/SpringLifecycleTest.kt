package io.tinywindow

import kotlinx.coroutines.runBlocking
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import kotlin.test.Test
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

    @Test
    fun singletonClosesWithApplicationContext() {
        val cap = AnnotationConfigApplicationContext(Config::class.java).use { context ->
            val bean = context.getBean(SuspendingFrequencyCap::class.java)
            assertSame(bean, context.getBean("impressionCap"))
            runBlocking { assertTrue(bean.tryRecord("user", "campaign")) }
            bean
        }
        assertFailsWith<IllegalStateException> { cap.memoryUsage() }
        assertFailsWith<IllegalStateException> { runBlocking { cap.tryRecord("user", "campaign") } }
    }
}
