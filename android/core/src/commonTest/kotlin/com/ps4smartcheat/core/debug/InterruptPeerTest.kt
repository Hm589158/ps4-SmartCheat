package com.ps4smartcheat.core.debug

import com.ps4smartcheat.platform.ServerSocket
import com.ps4smartcheat.platform.sleep
import com.ps4smartcheat.platform.use
import com.ps4smartcheat.testing.assertEquals
import com.ps4smartcheat.testing.assertTrue
import kotlin.test.Test
import com.ps4smartcheat.platform.InetAddress
import com.ps4smartcheat.platform.Socket
import com.ps4smartcheat.platform.thread

/** The interrupt channel only accepts the PS4 (the command connection's peer). */
class InterruptPeerTest {
    @Test fun connectionsFromOtherHostsAreClosed() {
        val ps4 = InetAddress.getByName("127.0.0.1")
        val stranger = InetAddress.getByName("127.0.0.2") // another host on the network (Linux loopback range)
        if (runCatching { ServerSocket(0, stranger).close() }.isFailure) return // macOS has only 127.0.0.1
        val listener = InterruptListener.openExactly(0)
        val foreign = Socket().apply { bind(stranger); connect(ps4, listener.port, 2000) }
        thread {
            sleep(300)
            Socket().apply { bind(ps4); connect(ps4, listener.port, 2000) }
        }
        listener.use { l ->
            val channel = l.accept(5000, peer = ps4)
            assertEquals(1, l.rejected)
            channel.close()
        }
        // The stranger's socket was closed by the app.
        assertTrue(foreign.inputStream.read() == -1)
        foreign.close()
    }
}
