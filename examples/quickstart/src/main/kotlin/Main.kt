import io.tinywindow.TinyWindow
import kotlin.time.Duration.Companion.hours

suspend fun main() {
    TinyWindow.withFrequencyCap(
        expectedPairs = 10_000,
        limits = mapOf(1.hours to 3, 24.hours to 10),
        maxCounterBytes = 8L * 1024 * 1024
    ) { cap ->
        repeat(4) { println(cap.tryRecord("user-7", "campaign-42")) }
        println(cap.count(1.hours, "user-7", "campaign-42"))
    }
}
