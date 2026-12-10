package kap.docs.snippets.race

import kap.Kap
import kap.evalGraph
import kap.race
import kotlinx.coroutines.runBlocking

/**
 * The first SUCCESS wins: an early failure never beats a later success.
 */
fun main() = runBlocking {
    val winner = race(
        Kap { throw IllegalStateException("downstream is down") },
        Kap { 2 },
    ).evalGraph()
    println(winner)
}
