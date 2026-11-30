package app.venkat.offkit.properties.reader

import androidx.compose.ui.geometry.Offset
import app.venkat.offkit.ui.reader.ZoomMath
import org.junit.Test
import java.util.SplittableRandom
import kotlin.math.abs

/**
 * Properties of [ZoomMath] over random gesture sequences (pinch, moving pinch, pan, double tap,
 * accessibility steps) on random viewports. The state is driven exactly as `ZoomableListState`
 * drives it.
 */
class ZoomMathPropertiesTest {
    private sealed interface Gesture
    private data class Pinch(val factor: Float, val from: Offset, val to: Offset) : Gesture
    private data class Pan(val delta: Offset) : Gesture
    private data class DoubleTap(val at: Offset) : Gesture
    private data class Step(val zoomIn: Boolean) : Gesture

    private data class Case(val width: Float, val height: Float, val min: Float, val max: Float, val gestures: List<Gesture>)

    private fun point(r: SplittableRandom, w: Float, h: Float) = Offset(r.float(0f, w), r.float(0f, h))

    private fun gen(r: SplittableRandom): Case {
        val w = r.float(50f, 3000f)
        val h = r.float(50f, 4000f)
        val min = if (r.chance(0.7)) 1f else r.float(1f, 2f)
        val max = if (r.chance(0.7)) 5f else min + r.float(0f, 6f)
        val gestures = List(r.nextInt(1, 40)) {
            when (r.nextInt(4)) {
                0 -> Pinch(r.pick(0f, 0.5f, 1f, 2f, 100f, r.float(0.01f, 20f)), point(r, w, h), if (r.chance(0.5)) Offset.Zero else point(r, w, h))
                1 -> Pan(Offset(r.float(-5000f, 5000f), r.float(-5000f, 5000f)))
                2 -> DoubleTap(point(r, w, h))
                else -> Step(r.nextBoolean())
            }
        }
        return Case(w, h, min, max, gestures)
    }

    private fun shrink(c: Case) = Prop.shrinkList(c.gestures).map { c.copy(gestures = it) }

    @Test
    fun scaleAndPanStayInBoundsForAnyGestureSequence() = Prop.forAll("zoom-bounds", 1_000, ::gen, ::shrink) { c ->
        var scale = c.min
        var offsetX = 0f
        for ((i, g) in c.gestures.withIndex()) {
            val step = when (g) {
                is Pinch -> ZoomMath.zoom(scale, offsetX, scale * g.factor, c.min, c.max, c.width, g.from, if (g.to == Offset.Zero) g.from else g.to)
                is Pan -> ZoomMath.pan(scale, offsetX, c.min, c.width, g.delta)
                is DoubleTap -> ZoomMath.zoom(scale, offsetX, ZoomMath.doubleTapTarget(scale, c.min, c.max), c.min, c.max, c.width, g.at, g.at)
                is Step -> {
                    val target = if (g.zoomIn) scale * ZoomMath.STEP_FACTOR else scale / ZoomMath.STEP_FACTOR
                    val centre = Offset(c.width / 2, c.height / 2)
                    ZoomMath.zoom(scale, offsetX, target, c.min, c.max, c.width, centre, centre)
                }
            }
            scale = step.scale
            offsetX = step.offsetX
            holds(scale in c.min..c.max) { "after gesture $i ($g) scale $scale outside [${c.min}, ${c.max}]" }
            holds(offsetX >= 0f && offsetX <= ZoomMath.maxOffsetX(scale, c.width) + 1e-3f) {
                "after gesture $i ($g) offsetX $offsetX outside [0, ${ZoomMath.maxOffsetX(scale, c.width)}]"
            }
            holds(scale > c.min || offsetX == 0f) { "not zoomed but panned: offsetX $offsetX" }
            holds(step.scrollDelta.isFinite()) { "scroll delta ${step.scrollDelta}" }
            holds(ZoomMath.listHeight(c.height.toInt(), scale) * scale >= c.height.toInt() - 1e-3f) {
                "list of height ${ZoomMath.listHeight(c.height.toInt(), scale)} at $scale does not fill ${c.height.toInt()}"
            }
        }
    }

    /** A pure zoom keeps the content point under the focus where it was, when no clamp applies. */
    @Test
    fun aPinchKeepsTheFocalPointUnderTheFingers() = Prop.forAll(
        "zoom-focal",
        2_000,
        gen = { r ->
            val w = r.float(100f, 3000f)
            val scale = r.float(1f, 5f)
            val offsetX = r.float(0f, ZoomMath.maxOffsetX(scale, w))
            listOf(w, scale, offsetX, r.float(1f, 5f), r.float(0f, w), r.float(0f, 3000f))
        },
    ) { (w, scale, offsetX, target, fx, fy) ->
        val focus = Offset(fx, fy)
        val before = ZoomMath.contentPoint(focus, scale, offsetX)
        val step = ZoomMath.zoom(scale, offsetX, target, 1f, 5f, w, focus, focus)
        val unclampedOffset = before.x * step.scale - focus.x
        if (unclampedOffset < 0f || unclampedOffset > ZoomMath.maxOffsetX(step.scale, w)) return@forAll
        val after = ZoomMath.contentPoint(focus, step.scale, step.offsetX)
        holds(abs(after.x - before.x) <= 1e-2f * maxOf(1f, abs(before.x))) { "x moved from ${before.x} to ${after.x}" }
        // Vertically: the list scrolls by scrollDelta, so the content point under the focus is y/newScale + delta.
        val y = focus.y / step.scale + step.scrollDelta
        holds(abs(y - before.y) <= 1e-2f * maxOf(1f, abs(before.y))) { "y moved from ${before.y} to $y" }
    }

    private operator fun <T> List<T>.component6(): T = this[5]
}
