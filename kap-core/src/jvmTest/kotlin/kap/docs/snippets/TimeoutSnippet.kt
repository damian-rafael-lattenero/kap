package kap.docs.snippets.timeout

import kap.Kap
import kap.Timeout
import kap.evalGraph
import kap.timeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A budget answers with a default instead of throwing: the fast computation
 * keeps its value, the slow one falls back.
 */
fun main() = runBlocking {
    val answered = Kap { 7 }
        .timeout(Timeout(1.seconds), -1)
        .evalGraph()
    val fellBack = Kap {
        delay(10.seconds)
        7
    }.timeout(Timeout(50.milliseconds), -1)
        .evalGraph()
    println(answered)
    println(fellBack)
}
