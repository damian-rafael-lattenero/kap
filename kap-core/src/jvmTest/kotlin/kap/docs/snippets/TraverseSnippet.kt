package kap.docs.snippets.traverse

import kap.Kap
import kap.evalGraph
import kap.traverse
import kotlinx.coroutines.runBlocking

/**
 * Every element in the same shape: a list of Kap becomes one Kap of a list.
 */
fun main() = runBlocking {
    val doubled = listOf(1, 2, 3)
        .traverse { n -> Kap { n * 2 } }
        .evalGraph()
    println(doubled.joinToString())
}
