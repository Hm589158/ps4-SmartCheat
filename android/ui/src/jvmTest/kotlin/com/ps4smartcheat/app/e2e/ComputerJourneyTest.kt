package com.ps4smartcheat.app.e2e

import com.ps4smartcheat.platform.sleep
import okio.Path.Companion.toPath

class ComputerJourneyTest : SkiaJourneys(screenshots = "build/journeys/computer".toPath()) {
    /** The view models run on the AWT thread; the test's clock must not run ahead of them. */
    override fun letMainThreadWork() = sleep(8)
}
