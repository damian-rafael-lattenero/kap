package kap.docs.snippets.settled

import kap.Kap
import kap.evalGraph
import kap.settled
import kotlinx.coroutines.runBlocking

/**
 * settled() turns "threw or answered" into one value: a Result the caller
 * inspects — cancellation still propagates.
 */
fun main() = runBlocking {
    val failed = Kap { throw IllegalStateException("boom") }.settled().evalGraph()
    println(failed.isFailure)
    println(Kap { 5 }.settled().evalGraph().getOrNull())
}
