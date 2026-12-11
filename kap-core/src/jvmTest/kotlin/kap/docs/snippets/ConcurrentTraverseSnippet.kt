package kap.docs.snippets.concurrency

import kap.Concurrency
import kap.Kap
import kap.evalGraph
import kap.traverse
import kotlinx.coroutines.runBlocking

/**
 * The same traverse, with a bound: the policy is the argument, not the code.
 */
fun main() = runBlocking {
    val doubled = listOf(1, 2, 3)
        .traverse(Concurrency(2)) { n -> Kap { n * 2 } }
        .evalGraph()
    println(doubled.joinToString())
}
