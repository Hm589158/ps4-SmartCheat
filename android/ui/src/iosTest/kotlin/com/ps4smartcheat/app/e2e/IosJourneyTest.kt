package com.ps4smartcheat.app.e2e

import okio.Path.Companion.toPath
import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate

class IosJourneyTest : SkiaJourneys((NSProcessInfo.processInfo.environment["SMARTCHEAT_SCREENSHOTS"] as? String)?.toPath()) {
    override fun onScreenThread() = NSThread.isMainThread

    /** The test occupies the main thread, where the view models run: serve its queue for a moment. */
    override fun letMainThreadWork() = NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.008))
}
