package com.ps4smartcheat.app.e2e

import okio.Path.Companion.toPath
import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import kotlin.test.Test
import kotlin.test.assertEquals

class IosJourneyTest : SkiaJourneys((NSProcessInfo.processInfo.environment["SMARTCHEAT_SCREENSHOTS"] as? String)?.toPath()) {
    override fun onScreenThread() = NSThread.isMainThread

    /** The test occupies the main thread, where the view models run: serve its queue for a moment. */
    override fun letMainThreadWork() = NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.008))

    /** Temporary: how often does the list of the pointer scan stay behind, and with which error? */
    @Test fun repeatPointerScan() {
        var failures = 0
        repeat(40) { round ->
            try { pointerScanFindsChainThatFollowsMovingObject() } catch (e: Throwable) { failures++; println("ROUND $round FAILED: ${e.stackTraceToString().take(12_000)}") }
        }
        println("ROUNDS FAILED: $failures of 40")
        assertEquals(0, failures)
    }
}
