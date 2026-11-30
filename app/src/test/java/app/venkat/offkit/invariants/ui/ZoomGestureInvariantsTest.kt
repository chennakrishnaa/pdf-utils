package app.venkat.offkit.invariants.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import app.venkat.offkit.MainActivity
import app.venkat.offkit.OnboardingSeenRule
import app.venkat.offkit.ui.reader.ZoomableList
import app.venkat.offkit.ui.reader.ZoomableListState
import app.venkat.offkit.ui.reader.rememberZoomableListState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/**
 * I2-25 (isZooming is false at rest) and I2-29 (no NaN zoom target from a real pinch, A2), on the
 * real ZoomableList: a seeded random sequence of 60 gestures, including degenerate pinches (both
 * fingers down on the same point: zero span, then one moves; both lift together), double taps
 * whose zoom animation is interrupted at once by the next gesture, and pans. After every gesture
 * and idling: scale finite in [min, max], offsetX finite and >= 0, and isZooming false.
 * Randomized, not exhaustive: it backs the written arguments in the doc.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ZoomGestureInvariantsTest {
    @get:Rule(order = Int.MIN_VALUE)
    val onboardingSeen = OnboardingSeenRule()

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private lateinit var zoom: ZoomableListState
    private lateinit var list: LazyListState

    @Test
    fun i2_25_i2_29_randomGesturesKeepZoomFiniteAndSettle() {
        rule.runOnUiThread {
            rule.activity.setContent {
                zoom = rememberZoomableListState()
                list = rememberLazyListState()
                ZoomableList(zoom, list, Modifier.fillMaxSize().testTag("z")) {
                    items(40) { i -> Box(Modifier.fillMaxWidth().height(300.dp).testTag("i$i")) }
                }
            }
        }
        rule.waitForIdle()
        val node = rule.onNodeWithTag("z")
        val r = Random(2925)
        val log = ArrayList<String>()
        repeat(60) { step ->
            val kind = r.nextInt(6)
            log += "$step:$kind"
            node.performTouchInput {
                val c = Offset(width * (0.2f + 0.6f * r.nextFloat()), height * (0.2f + 0.6f * r.nextFloat()))
                when (kind) {
                    0 -> { // ordinary pinch, in or out
                        val a = 10f + 150f * r.nextFloat(); val b = 10f + 150f * r.nextFloat()
                        pinch(c - Offset(a, 0f), c - Offset(b, 0f), c + Offset(a, 0f), c + Offset(b, 0f))
                    }
                    1 -> { // zero-span pinch: both fingers on one point, then one moves away and back
                        down(0, c); down(1, c)
                        moveTo(1, c + Offset(0f, 0f)); moveTo(1, c + Offset(80f, 40f)); moveTo(1, c)
                        up(1); up(0)
                    }
                    2 -> { // two fingers on one point that move together (span stays 0), lifted together
                        down(0, c); down(1, c)
                        moveTo(0, c + Offset(30f, 30f)); moveTo(1, c + Offset(30f, 30f))
                        up(0); up(1)
                    }
                    3 -> doubleClick(c)
                    4 -> { // double tap, then a pinch before the animation ends (interrupts it)
                        doubleClick(c)
                        pinch(c - Offset(20f, 0f), c - Offset(60f, 0f), c + Offset(20f, 0f), c + Offset(60f, 0f))
                    }
                    else -> swipe(c, c + Offset(-200f * r.nextFloat(), -300f * r.nextFloat()))
                }
            }
            rule.waitForIdle()
            val s = zoom.scale
            assertTrue("$log: scale $s", s.isFinite() && s >= zoom.minScale && s <= zoom.maxScale)
            assertTrue("$log: offsetX ${zoom.offsetX}", zoom.offsetX.isFinite() && zoom.offsetX >= 0f)
            assertFalse("$log: isZooming at rest", zoom.isZooming)
        }
    }
}
