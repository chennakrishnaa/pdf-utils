package app.venkat.offkit.properties.engine

import java.util.SplittableRandom

/**
 * Minimal property runner. Case `i` is generated from `SplittableRandom(caseSeed(i))`, so a failure
 * is replayed with `OFFKIT_PROP_SEED=<seed>` and the case index from the message. Fixed default seed.
 */
internal object Prop {
    val seed: Long = System.getenv("OFFKIT_PROP_SEED")?.trim()?.toLongOrNull() ?: 0x0FF_C17L

    fun caseSeed(i: Int): Long = seed * 0x9E3779B97F4A7C15uL.toLong() + i

    /**
     * Checks [check] on [cases] inputs from [gen]. On failure, greedily shrinks with [shrink] (each
     * candidate must still fail) and throws an AssertionError naming the seed, the case, and the
     * minimal input as printed by [show].
     */
    fun <T> forAll(
        name: String,
        cases: Int,
        gen: (SplittableRandom) -> T,
        shrink: (T) -> Sequence<T> = { emptySequence() },
        show: (T) -> String = { it.toString() },
        check: (T) -> Unit,
    ) {
        for (i in 0 until cases) {
            val input = gen(SplittableRandom(caseSeed(i)))
            val first = failure(check, input) ?: continue
            var cur = input
            var err = first
            var steps = 0
            outer@ while (steps < 500) {
                for (c in shrink(cur)) {
                    val e = failure(check, c) ?: continue
                    cur = c; err = e; steps++
                    continue@outer
                }
                break
            }
            throw AssertionError(
                "property '$name' falsified: OFFKIT_PROP_SEED=$seed case=$i shrinks=$steps\n" +
                    "minimal input: ${show(cur).take(4000)}\ncause: $err",
                err,
            )
        }
    }

    private fun <T> failure(check: (T) -> Unit, t: T): Throwable? =
        try { check(t); null } catch (e: AssertionError) { e } catch (e: Exception) { e }

    /** Shrinks a list: drop halves, then single elements. */
    fun <E> shrinkList(l: List<E>): Sequence<List<E>> = sequence {
        if (l.size > 1) { yield(l.subList(0, l.size / 2)); yield(l.subList(l.size / 2, l.size)) }
        for (i in l.indices) yield(l.subList(0, i) + l.subList(i + 1, l.size))
    }

    /** Shrinks bytes: drop halves and chunks. */
    fun shrinkBytes(b: ByteArray): Sequence<ByteArray> = sequence {
        var chunk = maxOf(1, b.size / 2)
        while (chunk >= 1) {
            var at = 0
            while (at < b.size) { yield(b.copyOfRange(0, at) + b.copyOfRange(minOf(b.size, at + chunk), b.size)); at += chunk }
            chunk /= 2
        }
    }

    fun SplittableRandom.pick(vararg xs: String): String = xs[nextInt(xs.size)]
    fun <E> SplittableRandom.pick(xs: List<E>): E = xs[nextInt(xs.size)]
    fun SplittableRandom.chance(p: Double): Boolean = nextDouble() < p
    fun SplittableRandom.bytes(n: Int): ByteArray = ByteArray(n).also { nextBytes(it) }

    fun hexDump(b: ByteArray, max: Int = 400): String =
        String(b.copyOf(minOf(max, b.size)), Charsets.ISO_8859_1).map { if (it in ' '..'~') it.toString() else "\\x%02x".format(it.code) }.joinToString("") +
            if (b.size > max) "...(${b.size} bytes)" else ""
}
