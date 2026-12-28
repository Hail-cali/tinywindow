import io.tinywindow.CounterPlan
import io.tinywindow.TinyWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.hours

fun main() = runBlocking(Dispatchers.Default) {
    val rules = mapOf(1.hours to 3, 24.hours to 10)
    val expected = 10_000L
    val plan = CounterPlan(expected, rules.keys.toList())
    println("trace,keys,counter_bytes,native_bytes,eligible,false_rejections,false_admissions")
    for (n in listOf(2500, 5000, 10000, 20000, 40000)) {
        repeat(5) { trace ->
            TinyWindow.frequencyCap(expected, rules).use { cap ->
                var blocked = 0
                var extra = 0
                repeat(4) { pass ->
                    repeat(n) { i ->
                        val ok = cap.tryRecord("trace-$trace-user-$i")
                        if (pass < 3 && !ok) blocked++
                        if (pass == 3 && ok) extra++
                    }
                }
                println("$trace,$n,${plan.counterBytes},${cap.memoryUsage()},${n * 3},$blocked,$extra")
            }
        }
    }
}
