package io.tinywindow

/**
 * Request-facing view of a frequency cap. Call once per impression.
 * A false result consumes no quota. Cancellation may hide a completed write.
 */
fun interface Admission {
    suspend fun tryRecord(vararg keys: String): Boolean
}
