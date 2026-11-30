package app.venkat.offkit.properties.core

import java.util.SplittableRandom

/**
 * Minimal property runner for the core and isolation properties. Every case gets its own seed
 * derived from the run seed, so a failure names both and can be replayed alone. The run seed is
 * fixed ([DEFAULT_SEED]) unless the env `OFFKIT_PROP_SEED` overrides it.
 */
internal object Prop {
    const val DEFAULT_SEED = 0x0FF_C0DEL
    val seed: Long = System.getenv("OFFKIT_PROP_SEED")?.trim()?.toLongOrNull() ?: DEFAULT_SEED

    /**
     * Runs [check] on [cases] inputs from [gen]. A case fails when [check] throws. The failing
     * input is shrunk greedily with [shrink] (each candidate that still fails replaces it, at most
     * 200 steps), then reported with the seed, the case index and the case seed.
     */
    fun <T> forAll(
        name: String,
        cases: Int = 500,
        gen: (SplittableRandom) -> T,
        shrink: (T) -> Sequence<T> = { emptySequence() },
        show: (T) -> String = { it.toString() },
        check: (T) -> Unit,
    ) {
        val master = SplittableRandom(seed)
        for (i in 0 until cases) {
            val caseSeed = master.nextLong()
            val input = gen(SplittableRandom(caseSeed))
            val first = failure(input, check) ?: continue
            var min = input
            var cause = first
            var steps = 0
            outer@ while (steps < 200) {
                for (c in shrink(min)) {
                    val f = failure(c, check)
                    if (f != null) { min = c; cause = f; steps++; continue@outer }
                }
                break
            }
            throw AssertionError(
                "property '$name' failed: OFFKIT_PROP_SEED=$seed case=$i caseSeed=$caseSeed\n" +
                    "minimal input (after $steps shrink steps): ${show(min)}\ncause: $cause",
                cause,
            )
        }
    }

    private fun <T> failure(input: T, check: (T) -> Unit): Throwable? =
        try { check(input); null } catch (e: Throwable) { e }

    /** Shrinks a list by dropping halves, then single elements. */
    fun <E> shrinkList(xs: List<E>): Sequence<List<E>> = sequence {
        if (xs.size > 1) { yield(xs.take(xs.size / 2)); yield(xs.drop(xs.size / 2)) }
        for (i in xs.indices) yield(xs.take(i) + xs.drop(i + 1))
    }

    /** Shrinks a string by dropping halves, then single code points. */
    fun shrinkString(s: String): Sequence<String> =
        shrinkList(s.codePoints().toArray().toList()).map { cps -> String(cps.toIntArray(), 0, cps.size) }
}

internal fun <E> SplittableRandom.pick(xs: List<E>): E = xs[nextInt(xs.size)]
internal fun SplittableRandom.chance(p: Double): Boolean = nextDouble() < p

/** Code points biased toward the troublesome ones: separators, controls, format, marks, astral. */
private val NASTY = intArrayOf(
    '/'.code, '\\'.code, ':'.code, '.'.code, ' '.code, 0, '\n'.code, '\t'.code, 0x200D, 0x202E, 0x2066, 0xFEFF, 0x00AD,
    0x0301, 0x0302, 0x0303, 0x034F, 0x3164, 0xFE0F, 0xE000, 0x1F600, 0x1F1FA, 0xE0041, 0x0378, 0xD800, 0xDC00, 0x3000, 0x4E2D,
)

/** A random string of 0..[maxLen] chars mixing ASCII, [NASTY] and arbitrary code points. */
internal fun SplittableRandom.nastyString(maxLen: Int): String {
    val n = nextInt(maxLen + 1)
    val sb = StringBuilder()
    while (sb.length < n) {
        when (nextInt(4)) {
            0 -> sb.append(('a' + nextInt(26)))
            1 -> sb.appendCodePoint(NASTY[nextInt(NASTY.size)])
            2 -> sb.append("..".takeIf { chance(0.5) } ?: ".pdf")
            else -> nextInt(0x110000).let { if (it in 0xD800..0xDFFF) sb.append(it.toChar()) else sb.appendCodePoint(it) }
        }
    }
    return sb.toString()
}
