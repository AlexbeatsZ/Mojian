package com.meta.inklab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasFeedbackTest {
    private val clock = FeedbackClock()
    private val visible = mutableListOf<Boolean>()
    private val zoom = FloatingZoomFeedback(clock::now, clock::schedule, clock::cancel) { visible += it }
    private val messages = mutableListOf<String>()
    private val sync = SyncStatusFeedback(clock::schedule, clock::cancel) { text, _ -> messages += text }

    @Test fun continuousZoomNeverFadesOrSchedulesUntilRelease() {
        repeat(1200) {
            zoom.beginZoom()
            clock.advance(10)
        }
        assertTrue(clock.tasks.isEmpty())
        zoom.endZoom()
        zoom.endZoom()
        assertEquals(1, clock.tasks.size)
        clock.advance(3499)
        assertEquals(listOf(true), visible)
        clock.advance(1)
        assertEquals(listOf(true, false), visible)
    }

    @Test fun wheelBurstsShareOneTimerAndExtendTheDeadline() {
        repeat(250) {
            zoom.reveal()
            clock.advance(10)
        }
        assertEquals(1, clock.tasks.size)
        assertEquals(3500L, clock.tasks.single().first)
        clock.advance(1000)
        assertEquals(5990L, clock.tasks.single().first)
        clock.advance(2490)
        assertEquals(listOf(true, false), visible)
    }

    @Test fun pinchTakesOverExistingTimeoutAndPageChangeClearsIt() {
        zoom.reveal()
        zoom.beginZoom()
        clock.advance(4000)
        assertEquals(listOf(true), visible)
        zoom.endZoom()
        zoom.reset()
        assertTrue(clock.tasks.isEmpty())
        zoom.beginZoom()
        zoom.reset()
        zoom.endZoom()
        assertTrue(clock.tasks.isEmpty())
        assertEquals(listOf(true, false, true, false), visible)
    }

    @Test fun shortTransferNeverFlashesOverTheResult() {
        sync.transfer("upload")
        clock.advance(499)
        sync.result("failed", true)
        clock.advance(500)
        assertEquals(listOf("failed"), messages)
    }

    @Test fun longTransferShowsLatestProgressAndPauseCancelsPendingWork() {
        sync.transfer("upload")
        clock.advance(300)
        sync.transfer("receive")
        clock.advance(200)
        sync.result("done", true)
        sync.transfer("stale")
        sync.cancelPending()
        clock.advance(500)
        assertEquals(listOf("receive", "done"), messages)
    }
}
