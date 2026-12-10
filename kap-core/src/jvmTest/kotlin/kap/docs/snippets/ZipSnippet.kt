package kap.docs.snippets.zip

import kap.Kap
import kap.evalGraph
import kap.zip
import kotlinx.coroutines.runBlocking

/**
 * Two independent computations, one pair: the function decides how they meet.
 */
fun main() = runBlocking {
    val total = Kap { 1 }
        .zip(Kap { 2 }) { a, b -> a + b }
        .evalGraph()
    println(total)
}
