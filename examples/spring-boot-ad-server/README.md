# Spring Boot impression cap

Register one bean per policy. Spring owns its native handles. Use the SDK from
a suspending controller or service and keep the instance alive between requests.

```kotlin
import io.tinywindow.Admission
import io.tinywindow.TinyWindow
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Service
import kotlin.time.Duration.Companion.hours

@Configuration(proxyBeanMethods = false)
class AdConfiguration {
    @Bean(destroyMethod = "close")
    fun impressionCap() = TinyWindow.frequencyCap(
        expectedPairs = 100_000,
        limits = mapOf(1.hours to 3, 24.hours to 10),
        maxCounterBytes = 96L * 1024 * 1024
    )
}

@Service
class Impressions(private val cap: Admission) {
    suspend fun tryServe(user: String, campaign: String): Boolean =
        cap.tryRecord(user, campaign)
}
```

Call this once per admission. Calling it for every candidate consumes quota
for candidates that may never be served. The service only needs `Admission`.
Test rejection with `Impressions(Admission { false })` without loading JNI.
Keep the concrete `SuspendingFrequencyCap` bean for `count`, `memoryUsage`
and shutdown.

- The default dispatcher is `Dispatchers.Default`. Supply a dispatcher to isolate
  native work when needed. The caller owns any dedicated executor.
- Waiting for a stripe suspends the coroutine. A native write already in progress
  can finish after cancellation. Blind retries may count an admission twice.
- The configured budget covers counter arrays. Leave room for the JVM, native
  metadata and other beans. Track `cap.memoryUsage()`, rejection rates and
  latency during rotation. Stress-test with realistic traffic skew.
- Each replica and restart has independent state. Route a given key consistently
  or use shared storage when limits must hold across replicas.
- Windows use whole slots. Boundary expiry can differ by a slot and collisions
  may reject new users. This is an approximate policy.

The [context test](../../kotlin/src/test/kotlin/io/tinywindow/SpringLifecycleTest.kt)
checks singleton identity, admission and shutdown. Spring is a test dependency only.
