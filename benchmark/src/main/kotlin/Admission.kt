import io.tinywindow.TinyWindow
import kotlinx.coroutines.*
import redis.clients.jedis.Jedis
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.hours

private val users = Array(10_000) { "user-$it" }
private val rules = mapOf(1.hours to 3, 24.hours to 10)

// One network request. Store accepted event timestamps with unique IDs.
private const val script = """
local key = KEYS[1]
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
redis.call('ZREMRANGEBYSCORE', key, '-inf', now - 86400000)
if redis.call('ZCARD', key) >= 10 or
   redis.call('ZCOUNT', key, '(' .. (now - 3600000), '+inf') >= 3 then
    return 0
end
redis.call('ZADD', key, now, ARGV[1])
redis.call('PEXPIRE', key, 86400000)
return 1
"""

private fun report(label: String, ns: LongArray, elapsed: Long, accepted: Int, mismatches: Int) {
    ns.sort()
    val rate = ns.size * 1_000_000_000L / elapsed
    println("$label,${ns.size},$accepted,$mismatches,$rate,${ns[ns.size/2]},${ns[ns.size*99/100]}")
}

private suspend fun replay(label: String, admit: suspend (String, Int) -> Boolean) {
    val ns = LongArray(4096 * 4)
    var accepted = 0
    var mismatches = 0
    val start = System.nanoTime()
    for (i in ns.indices) {
        val user = users[i % 4096]
        val t = System.nanoTime()
        val ok = admit(user, i)
        ns[i] = System.nanoTime() - t
        if (ok) accepted++
        if (ok != (i < 3 * 4096)) mismatches++
    }
    report(label, ns, System.nanoTime() - start, accepted, mismatches)
}

private suspend fun backend(fork: Int, port: Int) {
    Jedis("127.0.0.1", port).use { jedis ->
        val sha = jedis.scriptLoad(script)
        repeat(7) { round ->
            val prefix = "tw-bench:${UUID.randomUUID()}:"
            val label = "$fork,${round-2},replay"
            val keys = Array(4096) { prefix + users[it] }
            try {
                for (i in 0..1) {
                    if ((i + round + fork) % 2 == 0) {
                        TinyWindow.frequencyCap(10_000, rules).use { cap ->
                            replay("$label,tinywindow") { user, _ -> cap.tryRecord(user) }
                        }
                    } else {
                        replay("$label,redis") { user, id ->
                            jedis.evalsha(sha, 1, prefix + user, id.toString()) == 1L
                        }
                    }
                }
            } finally {
                keys.asList().chunked(256).forEach { jedis.unlink(*it.toTypedArray()) }
            }
        }
    }
}

private suspend fun contention(label: String, caller: CoroutineDispatcher, hot: Boolean) {
    val ns = LongArray(8 * 2048)
    TinyWindow.frequencyCap(10_000, mapOf(1.hours to 65535, 24.hours to 65535)).use { cap ->
        val start = System.nanoTime()
        val accepted = coroutineScope {
            List(8) { worker ->
                async(caller) {
                    var count = 0
                    repeat(2048) { i ->
                        val user = users[if (hot) 0 else (i + worker * 127) % 1024]
                        val t = System.nanoTime()
                        val ok = cap.tryRecord(user)
                        ns[worker * 2048 + i] = System.nanoTime() - t
                        if (ok) count++
                    }
                    count
                }
            }.awaitAll().sum()
        }
        val elapsed = System.nanoTime() - start
        check(accepted == ns.size)
        if (hot) check(cap.count(1.hours, users[0]) == accepted.toLong())
        report(label, ns, elapsed, accepted, 0)
    }
}

fun main(args: Array<String>) = runBlocking {
    val fork = args[0].toInt()
    val variant = args[1]
    Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { loop ->
        repeat(7) { round ->
            for ((name, caller) in listOf("pool" to Dispatchers.Default, "loop" to loop)) {
                for (hot in listOf(false, true)) {
                    val keys = if (hot) "hot" else "spread"
                    contention("$fork,${round-2},$name-$keys,$variant", caller, hot)
                }
            }
        }
    }
    if (variant == "current") withContext(Dispatchers.Default) { backend(fork, args[2].toInt()) }
}
