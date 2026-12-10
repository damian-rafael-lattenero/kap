package kap

/** Maximum number of computations running at once. At least one. */
inline value class Concurrency(val value: Int) {
    init {
        require(value >= 1) { "concurrency must be >= 1, was $value" }
    }
}
