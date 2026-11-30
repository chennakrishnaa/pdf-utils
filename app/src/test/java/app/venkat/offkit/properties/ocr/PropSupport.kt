package app.venkat.offkit.properties.ocr

import java.util.SplittableRandom

/**
 * A tiny property runner (B4): [forAll] draws [cases] inputs from a seeded [SplittableRandom],
 * checks [check] on each, and on the first failure shrinks the input greedily with [shrink] and
 * throws an [AssertionError] naming the property, the run seed, the case seed and the smallest
 * failing input found. Seed: [SEED], overridable with the environment variable `OFFKIT_PROP_SEED`.
 */
object Prop {
    val SEED: Long = System.getenv("OFFKIT_PROP_SEED")?.trim()?.toLongOrNull() ?: 0x0FFC17B4L

    fun <T> forAll(
        name: String,
        cases: Int = 500,
        gen: (SplittableRandom) -> T,
        shrink: (T) -> Sequence<T> = { emptySequence() },
        show: (T) -> String = { it.toString() },
        check: (T) -> Unit,
    ) {
        val master = SplittableRandom(SEED)
        for (i in 0 until cases) {
            val caseSeed = master.nextLong()
            val input = gen(SplittableRandom(caseSeed))
            val first = failure(input, check) ?: continue
            var smallest = input
            var why = first
            var steps = 0
            loop@ while (steps < 500) {
                for (c in shrink(smallest)) {
                    steps++
                    val f = failure(c, check) ?: continue
                    smallest = c
                    why = f
                    continue@loop
                }
                break
            }
            throw AssertionError(
                "property '$name' failed (seed=$SEED, case=$i, caseSeed=$caseSeed; rerun with OFFKIT_PROP_SEED=$SEED)\n" +
                    "minimal input: ${show(smallest).take(4000)}\n" +
                    "failure: ${why.javaClass.simpleName}: ${why.message}",
                why,
            )
        }
    }

    private fun <T> failure(input: T, check: (T) -> Unit): Throwable? =
        try {
            check(input)
            null
        } catch (t: Throwable) {
            if (t is VirtualMachineError && t !is StackOverflowError) throw t
            t
        }

    /** Shrinks of a list: without one chunk (halves first, then single elements). */
    fun <E> shrinkList(list: List<E>): Sequence<List<E>> = sequence {
        var size = list.size / 2
        while (size >= 1) {
            var from = 0
            while (from + size <= list.size) {
                yield(list.subList(0, from) + list.subList(from + size, list.size))
                from += size
            }
            size /= 2
        }
    }
}

fun SplittableRandom.chance(p: Double): Boolean = nextDouble() < p

fun <E> SplittableRandom.pick(list: List<E>): E = list[nextInt(list.size)]

fun SplittableRandom.between(lo: Int, hiInclusive: Int): Int = lo + nextInt(hiInclusive - lo + 1)

fun SplittableRandom.between(lo: Double, hi: Double): Double = lo + nextDouble() * (hi - lo)

/** Asserts [cond], with [msg] built lazily. */
inline fun ensure(cond: Boolean, msg: () -> String) {
    if (!cond) throw AssertionError(msg())
}
