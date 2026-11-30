package app.venkat.offkit.properties.reader

import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.feature.reader.ItemRect
import app.venkat.offkit.feature.reader.ReaderLimits
import app.venkat.offkit.feature.reader.ReaderPlanner
import app.venkat.offkit.feature.reader.ReaderViewport
import app.venkat.offkit.feature.reader.RenderKind
import app.venkat.offkit.feature.reader.VisiblePage
import org.junit.Test
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow

/** Properties of [ReaderPlanner] over random page sizes, item widths, viewports and zooms. */
class ReaderPlannerPropertiesTest {
    /** Page sizes as `PdfReader.sanePageDims` lets through ([1, 2,880,000] pt), log-uniform, with extremes. */
    private fun dims(r: SplittableRandom): PageDims {
        fun side() = when (r.nextInt(6)) {
            0 -> 1f
            1 -> 2_880_000f
            else -> 10.0.pow(r.nextDouble(0.0, 6.46)).toFloat()
        }
        return PageDims(side(), side())
    }

    private fun width(r: SplittableRandom) = r.pick(1, 2, 320, 1080, 1440, 2544, ReaderPlanner.MAX_ITEM_WIDTH_PX, r.nextInt(1, ReaderPlanner.MAX_ITEM_WIDTH_PX + 1))

    /** RDR-1: any page fits a bounded item, inside it, with its aspect ratio kept. */
    @Test
    fun everyPageGetsABoundedItemThatContainsItsRect() = Prop.forAll("planner-item", 5_000, { r -> dims(r) to width(r) }) { (d, w) ->
        val h = ReaderPlanner.itemHeightPx(d, w)
        holds(h in 1..ReaderPlanner.MAX_ITEM_HEIGHT_PX) { "item height $h" }
        val pr = ReaderPlanner.pageRect(d, w)
        val all = listOf(pr.left, pr.top, pr.right, pr.bottom)
        holds(all.all { it.isFinite() }) { "rect $pr" }
        holds(pr.left >= 0f && pr.right <= w + 1e-3f && pr.top == 0f && pr.bottom <= h + 1f) { "rect $pr outside item ${w}x$h" }
        val fit = ReaderPlanner.fitScale(d, w)
        holds(fit.isFinite() && fit > 0f) { "fit $fit" }
        if (pr.width >= 4f && pr.height >= 4f) {
            val want = d.widthPt.toDouble() / d.heightPt
            val got = pr.width.toDouble() / pr.height
            holds(abs(got / want - 1) <= 2.0 / min(pr.width, pr.height) + 1e-3) { "aspect $got, page $want, rect $pr" }
        }
        val base = ReaderPlanner.basePlan(0, d, w, ReaderLimits())
        holds(base.request.width.toLong() * base.request.height <= ReaderLimits().basePagePixels) { "base ${base.request}" }
        holds(base.request.width <= ceil(pr.width.toDouble()).toInt().coerceAtLeast(1)) { "base ${base.request} wider than $pr" }
    }

    /**
     * RDR-2: at zoom 1, any visible part of a page small enough for one detail render is shown at
     * least [ReaderPlanner.ZOOM1_MIN_SHARPNESS] as sharp as the screen needs (by the base or a detail).
     * At any zoom, a detail render covers the visible part of the page and fits its pixel budget.
     */
    @Test
    fun visibleTextIsSharpAndDetailCoversTheVisibleRect() = Prop.forAll(
        "planner-detail",
        3_000,
        { r ->
            val d = dims(r)
            val w = width(r)
            val h = ReaderPlanner.itemHeightPx(d, w)
            val x0 = r.float(0f, w.toFloat()); val y0 = r.float(0f, h.toFloat())
            val zoom = if (r.chance(0.4)) 1f else r.float(1f, 5f)
            listOf(d, w, ItemRect(x0, y0, r.float(x0, w.toFloat()), r.float(y0, h.toFloat())), zoom)
        },
    ) { (d, w, visible, zoom) ->
        d as PageDims; w as Int; visible as ItemRect; zoom as Float
        val limits = ReaderLimits()
        val pr = ReaderPlanner.pageRect(d, w)
        val onPage = ItemRect(
            visible.left.coerceIn(pr.left, pr.right), visible.top.coerceIn(pr.top, pr.bottom),
            visible.right.coerceIn(pr.left, pr.right), visible.bottom.coerceIn(pr.top, pr.bottom),
        )
        val detail = ReaderPlanner.detailPlan(0, d, w, zoom, visible, limits)
        val fit = ReaderPlanner.fitScale(d, w)
        val base = ReaderPlanner.baseRequest(0, d, w, limits.basePagePixels).scale
        if (detail != null) {
            holds(detail.kind == RenderKind.DETAIL && detail.bytes <= limits.detailPixels * 4) { "detail ${detail.request}" }
            holds(detail.covers.contains(onPage, slack = 0.5f)) { "detail covers ${detail.covers}, visible $onPage" }
        }
        val need = min(fit * zoom, RenderLimits.MAX_SCALE)
        val area = onPage.width.toDouble() * onPage.height * (need / fit).toDouble().pow(2)
        if (zoom == 1f && !onPage.isEmpty && area <= limits.detailPixels * 0.9) {
            val best = maxOf(base, detail?.request?.scale ?: 0f)
            holds(best >= need * ReaderPlanner.ZOOM1_MIN_SHARPNESS * 0.999f) { "sharpness ${best / need} at zoom 1 (base $base, detail ${detail?.request})" }
        }
    }

    private fun viewport(r: SplittableRandom): Pair<List<PageDims>, ReaderViewport> {
        val pages = List(r.nextInt(1, 30)) { if (r.chance(0.6)) PageDims(612f, 792f) else dims(r) }
        val w = width(r)
        val first = r.nextInt(pages.size)
        val visible = (first until min(pages.size, first + r.nextInt(1, 4))).map { i ->
            val h = ReaderPlanner.itemHeightPx(pages[i], w).toFloat()
            VisiblePage(i, ItemRect(0f, r.float(0f, h / 2), w.toFloat(), r.float(h / 2, h)))
        } + if (r.chance(0.2)) listOf(VisiblePage(pages.size + r.nextInt(3), ItemRect(0f, 0f, 10f, 10f))) else emptyList()
        return pages to ReaderViewport(w, if (r.chance(0.5)) 1f else r.float(1f, 5f), visible)
    }

    /**
     * For any document and viewport: every visible page's base is planned first; neighbours are
     * at most [ReaderLimits.neighbours] away and are added only within the base cache budget; no
     * render is planned twice; the plan is a function of its inputs (same input, and the visible
     * list in any order, give the same set).
     */
    @Test
    fun thePlanCoversTheVisiblePagesWithinBudgetAndIsStable() = Prop.forAll("planner-plan", 1_500, ::viewport) { (pages, vp) ->
        val limits = ReaderLimits(baseCacheBytes = 48L * 1024 * 1024)
        val plan = ReaderPlanner.plan(pages, vp, limits)
        val visible = vp.visible.filter { it.index in pages.indices }.map { it.index }.toSet()
        val bases = plan.filter { it.kind == RenderKind.BASE }
        holds(bases.take(visible.size).map { it.page }.toSet() == visible) { "first bases ${bases.map { it.page }}, visible $visible" }
        holds(plan.map { it.kind to it.page }.toSet().size == plan.size) { "duplicate in $plan" }
        val neighbours = bases.drop(visible.size)
        holds(neighbours.all { n -> visible.any { abs(it - n.page) <= limits.neighbours } }) { "far neighbour in ${neighbours.map { it.page }}" }
        holds(neighbours.isEmpty() || bases.sumOf { it.bytes } <= limits.baseCacheBytes) { "neighbours over budget: ${bases.sumOf { it.bytes }}" }
        holds(plan.all { it.page in pages.indices }) { "invalid page in plan" }
        holds(ReaderPlanner.plan(pages, vp, limits) == plan) { "not deterministic" }
        val shuffled = ReaderPlanner.plan(pages, vp.copy(visible = vp.visible.reversed()), limits)
        holds(shuffled.toSet() == plan.toSet()) { "visible order changed the plan" }
        val current = ReaderPlanner.currentPage(vp.visible)
        holds(current == null || current in vp.visible.map { it.index }) { "current page $current" }
    }
}
