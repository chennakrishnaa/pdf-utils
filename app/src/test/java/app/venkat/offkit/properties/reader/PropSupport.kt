package app.venkat.offkit.properties.reader

import java.util.SplittableRandom

/**
 * Tiny property-test runner for the reader's property tests (no new dependencies).
 *
 * [forAll] draws [cases] inputs from [gen], each from its own seeded [SplittableRandom] split
 * off a master seed, and runs [check] on each. On the first failure it tries the [shrink]
 * candidates (greedily, while they still fail) and throws an [AssertionError] naming the seed,
 * the case number and the smallest failing input found. The master seed is [DEFAULT_SEED] unless
 * the environment variable `OFFKIT_PROP_SEED` is set (a decimal long).
 */
object Prop {
    const val DEFAULT_SEED = 0x0FF_C17L

    val seed: Long = System.getenv("OFFKIT_PROP_SEED")?.trim()?.toLongOrNull() ?: DEFAULT_SEED

    fun <T> forAll(
        name: String,
        cases: Int = 500,
        gen: (SplittableRandom) -> T,
        shrink: (T) -> Sequence<T> = { emptySequence() },
        check: (T) -> Unit,
    ) {
        val master = SplittableRandom(seed xor name.hashCode().toLong())
        for (case in 0 until cases) {
            val input = gen(master.split())
            val failure = failureOf(check, input) ?: continue
            var smallest = input
            var why = failure
            var steps = 0
            var improved = true
            while (improved && steps < 2_000) {
                improved = false
                for (candidate in shrink(smallest)) {
                    steps++
                    val f = failureOf(check, candidate) ?: continue
                    smallest = candidate
                    why = f
                    improved = true
                    break
                }
            }
            throw AssertionError(
                "Property '$name' failed (seed=$seed, case=$case of $cases, shrink steps=$steps)\n" +
                    "  minimal input: ${show(smallest)}\n  original input: ${show(input)}\n  failure: ${why.message}",
                why,
            )
        }
    }

    private fun <T> failureOf(check: (T) -> Unit, input: T): Throwable? =
        try {
            check(input); null
        } catch (e: AssertionError) {
            e
        } catch (e: RuntimeException) {
            e
        }

    private fun show(v: Any?): String = v.toString().let { if (it.length > 600) it.take(600) + "…(${it.length} chars)" else it }

    /** Shrinks a list by dropping halves, then single elements. */
    fun <E> shrinkList(list: List<E>): Sequence<List<E>> = sequence {
        if (list.size > 1) { yield(list.subList(0, list.size / 2)); yield(list.subList(list.size / 2, list.size)) }
        for (i in list.indices) yield(list.filterIndexed { j, _ -> j != i })
    }

    /** Shrinks a string by dropping halves, then single characters. */
    fun shrinkString(s: String): Sequence<String> = shrinkList(s.toList()).map { it.joinToString("") }
}

fun SplittableRandom.float(from: Float, until: Float): Float = (from + nextDouble() * (until - from)).toFloat()
fun <E> SplittableRandom.pick(vararg items: E): E = items[nextInt(items.size)]
fun SplittableRandom.chance(p: Double): Boolean = nextDouble() < p

/** Throws an [AssertionError] with [message] unless [condition]. */
fun holds(condition: Boolean, message: () -> String) {
    if (!condition) throw AssertionError(message())
}
