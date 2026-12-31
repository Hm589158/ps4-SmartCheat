package com.ps4smartcheat.app.e2e

import androidx.compose.ui.geometry.Size
import com.ps4smartcheat.platform.sleep
import okio.Path.Companion.toPath
import javax.swing.SwingUtilities

/** SMARTCHEAT_NARROW=1 runs the journeys as wide as the narrowest iPhone (320 points, first iPhone SE) to check the layout. */
private val narrow = System.getenv("SMARTCHEAT_NARROW") != null

class ComputerJourneyTest : SkiaJourneys(
    screenshots = "build/journeys/computer${if (narrow) "-narrow" else ""}".toPath(),
    phone = if (narrow) Size(640f, 1704f) else Size(786f, 1704f),
) {
    /** The screens are drawn on the AWT thread, for which the test's own thread waits. */
    private val testThread = Thread.currentThread()
    override fun onScreenThread() = Thread.currentThread() === testThread || SwingUtilities.isEventDispatchThread()

    /** The view models run on the AWT thread; the test's clock must not run ahead of them. */
    override fun letMainThreadWork() = sleep(8)
}
