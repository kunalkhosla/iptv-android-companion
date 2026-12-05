package com.khouch.tv.ui.common

import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
class KeepVisibleScrollTest {

    // 1080p TV at density 2: 978px viewport, margins 48dp / 32dp.
    private val container = 978f
    private val top = 96f
    private val bottom = 64f
    private fun dist(offset: Float, size: Float) =
        keepVisibleScrollDistance(offset, size, container, top, bottom)

    /**
     * Compose re-evaluates the spec every animation frame and stops when it
     * returns 0. Simulate that with partial progress per frame and return
     * where the child ends up (its offset).
     */
    private fun settle(start: Float, size: Float, progress: Float = 0.35f): Float {
        var offset = start
        repeat(500) {
            val d = dist(offset, size)
            if (abs(d) < 0.5f) return offset
            offset -= d * progress
        }
        error("did not converge")
    }

    @Test fun visiblePlayButtonDoesNotScroll() {
        // Detail Play at ~440px, 96px tall: well inside the band.
        assertEquals(0f, dist(440f, 96f), 0f)
        // Edges of the band are still "visible".
        assertEquals(0f, dist(top, 96f), 0f)
        assertEquals(0f, dist(container - bottom - 96f, 96f), 0f)
    }

    @Test fun belowScrollsDownToTheBottomMargin() {
        // Cast card below the fold: its bottom lands bottomMargin above the
        // viewport bottom, so the 1.1x focus scale isn't clipped.
        assertEquals(container - bottom - 300f, settle(1100f, 300f), 0.5f)
        // Partly clipped at the bottom: same target.
        assertEquals(container - bottom - 300f, settle(800f, 300f), 0.5f)
        // Fully visible but inside the bottom margin: nudged up to it.
        assertEquals(container - bottom - 300f, settle(container - 300f - 10f, 300f), 0.5f)
    }

    @Test fun aboveScrollsUpToTheTopMargin() {
        // UP to a rail whose header sits just above the focused row: the
        // top margin keeps the header (and scale overflow) on screen.
        assertEquals(top, settle(-300f, 200f), 0.5f)
        assertEquals(top, settle(20f, 200f), 0.5f)
    }

    @Test fun tallerThanTheBandAlignsTop() {
        assertEquals(top, settle(-300f, 900f), 0.5f)
        assertEquals(top, settle(500f, 900f), 0.5f)
    }

    @Test fun marginsAreParameters() {
        assertEquals(0f, keepVisibleScrollDistance(10f, 100f, 978f, 0f, 0f), 0f)
        assertEquals(10f - 50f, keepVisibleScrollDistance(10f, 100f, 978f, 50f, 0f), 0f)
        assertEquals(900f + 100f - (978f - 40f), keepVisibleScrollDistance(900f, 100f, 978f, 0f, 40f), 0f)
        // Negative margins are treated as 0.
        assertEquals(0f, keepVisibleScrollDistance(0f, 100f, 978f, -5f, -5f), 0f)
    }

    @Test fun specDelegatesAnimationAndUsesMargins() {
        val anim = spring<Float>()
        val fallback = object : BringIntoViewSpec {
            @Suppress("OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec = anim
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
                offset - 0.3f * containerSize // TV pivot stand-in
        }
        val spec = KeepVisibleBringIntoViewSpec(fallback, top, bottom)
        @Suppress("DEPRECATION")
        assertSame(anim, spec.scrollAnimationSpec)
        // The pivot would scroll a visible Play; keep-visible doesn't.
        assertTrue(fallback.calculateScrollDistance(440f, 96f, container) > 100f)
        assertEquals(0f, spec.calculateScrollDistance(440f, 96f, container), 0f)
        assertEquals(dist(1100f, 300f), spec.calculateScrollDistance(1100f, 300f, container), 0f)
    }

    /**
     * Per-frame loop with real scroll limits: the child sits at
     * [childTop] in content px, the scroll position is clamped to
     * [0, maxScroll], and (like Compose) the animation is cancelled when a
     * frame's scroll isn't consumed. Returns (final scroll, frames, landed)
     * where landed = the spec itself reached 0.
     */
    private fun run(childTop: Float, size: Float, startScroll: Float, maxScroll: Float): Triple<Float, Int, Boolean> {
        var scroll = startScroll
        repeat(500) { frame ->
            val d = dist(childTop - scroll, size)
            if (abs(d) < 0.5f) return Triple(scroll, frame, true)
            val next = (scroll + d * 0.35f).coerceIn(0f, maxScroll)
            if (abs(next - scroll) < 0.01f) return Triple(scroll, frame, false) // not consumed → cancelled
            scroll = next
        }
        error("oscillated / did not stop")
    }

    @Test fun unreachableTopMarginStopsAtTheListStartWithoutOscillating() {
        // Hero = first item (content top 0), 500px tall, list scrolled 300.
        // Asking for the hero itself wants its top 96px down: past the list
        // start. It stops at scroll 0, but only by being cancelled.
        val (scroll, frames, landed) = run(0f, 500f, 300f, 5000f)
        assertEquals(0f, scroll, 0.01f)
        assertTrue(frames < 100)
        assertEquals(false, landed)
    }

    @Test fun heroRevealRectLandsExactlyAtTheListStart() {
        val (top, bottom) = heroRevealSpan(500f, this.top)
        assertEquals(this.top, top, 0f)
        assertEquals(500f, bottom, 0f)
        // The requested span's target is "hero top at the viewport top", i.e.
        // scroll 0: reached and settled by the spec itself, not cancelled.
        val (scroll, _, landed) = run(top, bottom - top, 300f, 5000f)
        assertEquals(0f, scroll, 0.5f)
        assertTrue(landed)
    }

    @Test fun heroRevealSpanClampsForTinyHeroes() {
        assertEquals(0f to 0f, heroRevealSpan(0f, 96f))
        assertEquals(49f to 50f, heroRevealSpan(50f, 96f))
    }

    @Test fun bottomMarginUnreachableAtTheEndStops() {
        // Last rail flush with the content end: the bottom margin can't be
        // reached; it scrolls to the end and stops.
        val max = 2000f
        val (scroll, frames, _) = run(max + container - 300f, 300f, 1500f, max)
        assertEquals(max, scroll, 0.5f)
        assertTrue(frames < 100)
    }
}
