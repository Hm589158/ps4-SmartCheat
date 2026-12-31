@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.ps4smartcheat.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import okio.IOException
import platform.posix.AF_INET
import platform.posix.AF_INET6
import platform.posix.EAGAIN
import platform.posix.ECONNREFUSED
import platform.posix.EHOSTDOWN
import platform.posix.EHOSTUNREACH
import platform.posix.EINPROGRESS
import platform.posix.EINTR
import platform.posix.ENETUNREACH
import platform.posix.ETIMEDOUT
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.IPPROTO_TCP
import platform.posix.O_NONBLOCK
import platform.posix.POLLIN
import platform.posix.POLLOUT
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_ERROR
import platform.posix.SO_RCVBUF
import platform.posix.SO_REUSEADDR
import platform.posix.SO_SNDBUF
import platform.posix.TCP_NODELAY
import platform.posix.addrinfo
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.getsockopt
import platform.posix.memset
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.sockaddr
import platform.posix.socklen_tVar
import platform.posix.strerror
import kotlin.concurrent.Volatile
import kotlin.experimental.ExperimentalNativeApi

actual open class SocketException actual constructor(message: String) : IOException(message)
actual class ConnectException actual constructor(message: String) : SocketException(message)
actual class NoRouteToHostException actual constructor(message: String) : SocketException(message)
actual open class SocketTimeoutException actual constructor(message: String) : IOException(message)
actual class UnknownHostException actual constructor(message: String) : IOException(message)

internal val darwin = Platform.osFamily != OsFamily.LINUX

/** How long a wait can go on before it looks whether the socket was closed by another thread. */
private const val SLICE_MS = 100
private const val SOCKADDR_MAX = 128

private fun message(code: Int): String = strerror(code)?.toKString() ?: "error $code"

private fun failure(code: Int, what: String): IOException = when (code) {
    ECONNREFUSED -> ConnectException("Connection refused")
    EHOSTUNREACH, ENETUNREACH, EHOSTDOWN -> NoRouteToHostException(message(code))
    ETIMEDOUT -> SocketTimeoutException("$what timed out")
    else -> SocketException("$what: ${message(code)}")
}

/** `sockaddr_in` / `sockaddr_in6` bytes. The first two bytes are a 16-bit family on Linux, length + family on Darwin. */
private fun socketAddress(address: InetAddress?, port: Int): ByteArray {
    val v6 = address != null && !address.isIPv4
    val out = ByteArray(if (v6) 28 else 16)
    val family = if (v6) AF_INET6 else AF_INET
    if (darwin) { out[0] = out.size.toByte(); out[1] = family.toByte() } else out[0] = family.toByte()
    out[2] = (port shr 8).toByte()
    out[3] = port.toByte()
    address?.address?.copyInto(out, if (v6) 8 else 4)
    return out
}

private fun CPointer<ByteVar>.toAddress(): Pair<InetAddress, Int>? {
    val family = (if (darwin) this[1].toInt() else this[0].toInt()) and 0xFF
    val b = readBytes(28)
    val port = ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    return when (family) {
        AF_INET -> InetAddress(b.copyOfRange(4, 8)) to port
        AF_INET6 -> InetAddress(b.copyOfRange(8, 24)) to port
        else -> null
    }
}

internal actual fun resolve(host: String): List<InetAddress> = memScoped {
    val hints = alloc<addrinfo>()
    memset(hints.ptr, 0, sizeOf<addrinfo>().convert())
    hints.ai_socktype = SOCK_STREAM.convert()
    val result = allocPointerTo<addrinfo>()
    if (getaddrinfo(host, null, hints.ptr, result.ptr) != 0) throw UnknownHostException(host)
    val out = ArrayList<InetAddress>()
    var p = result.value
    while (p != null) {
        val a = p.pointed
        a.ai_addr?.reinterpret<ByteVar>()?.takeIf { a.ai_family == AF_INET || a.ai_family == AF_INET6 }?.toAddress()?.let { out += it.first }
        p = a.ai_next
    }
    freeaddrinfo(result.value)
    out
}

/**
 * A non-blocking descriptor with blocking operations on top. The descriptor is closed only when no thread uses it any
 * more, so its number is never reused under a running call.
 */
private class Descriptor(val fd: Int) {
    private val users = AtomicInteger(1) // 1 = open; every running call adds one
    private val closing = AtomicBoolean(false)
    val closed: Boolean get() = closing.get()

    init {
        fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) or O_NONBLOCK)
    }

    inline fun <T> use(block: (Int) -> T): T {
        users.incrementAndGet()
        try {
            if (closed) throw SocketException("Socket closed")
            return block(fd)
        } finally { release() }
    }

    private fun release() { if (users.decrementAndGet() == 0) platform.posix.close(fd) }

    fun close() {
        if (closing.getAndSet(true)) return
        shutdown(fd, SHUT_RDWR) // wakes a thread that waits on a connected socket
        release()
    }

    /** Waits until [events] is possible; false after [timeoutMs] (0 = no limit). */
    fun await(events: Int, timeoutMs: Int): Boolean = memScoped {
        val p = alloc<pollfd>()
        val deadline = if (timeoutMs > 0) nanoTime() + timeoutMs * 1_000_000L else Long.MAX_VALUE
        while (true) {
            if (closed) throw SocketException("Socket closed")
            val left = if (timeoutMs > 0) ((deadline - nanoTime() + 999_999) / 1_000_000) else SLICE_MS.toLong()
            if (left <= 0) return@memScoped false
            p.fd = fd
            p.events = events.convert()
            p.revents = 0
            val r = poll(p.ptr, 1u, left.coerceAtMost(SLICE_MS.toLong()).toInt())
            if (r > 0) return@memScoped true
            if (r < 0 && errno != EINTR) throw failure(errno, "poll")
        }
        @Suppress("UNREACHABLE_CODE")
        false
    }

    fun option(level: Int, name: Int, value: Int) = memScoped {
        val v = alloc<IntVar>().apply { this.value = value }
        setsockopt(fd, level, name, v.ptr, sizeOf<IntVar>().convert())
        Unit
    }

    fun name(peer: Boolean): Pair<InetAddress, Int>? = memScoped {
        val b = allocArray<ByteVar>(SOCKADDR_MAX)
        val n = alloc<socklen_tVar>().apply { value = SOCKADDR_MAX.convert() }
        val a = b.reinterpret<sockaddr>()
        val r = if (peer) platform.posix.getpeername(fd, a, n.ptr) else platform.posix.getsockname(fd, a, n.ptr)
        if (r != 0) null else b.toAddress()
    }
}

private fun openDescriptor(v6: Boolean): Descriptor {
    val fd = platform.posix.socket(if (v6) AF_INET6 else AF_INET, SOCK_STREAM.convert(), 0)
    if (fd < 0) throw failure(errno, "socket")
    return Descriptor(fd).also { quietSigpipe(it.fd) }
}

/** Keeps a write to a closed connection from ending the process with SIGPIPE: per socket on Darwin… */
internal expect fun quietSigpipe(fd: Int)
/** …and per send on Linux. */
internal expect val sendFlags: Int

actual class Socket private constructor(private var d: Descriptor?) : Closeable {
    actual constructor() : this(null)

    @Volatile private var closedBeforeConnect = false
    private var receiveBuffer = 0
    private var sendBuffer = 0
    private var source: InetAddress? = null
    actual var tcpNoDelay: Boolean = false
        set(value) { field = value; d?.option(IPPROTO_TCP, TCP_NODELAY, if (value) 1 else 0) }
    @Volatile actual var soTimeout: Int = 0
    @Volatile private var connected = d != null
    private var local: InetAddress? = d?.name(false)?.first
    private var remote: InetAddress? = d?.name(true)?.first
    actual val isConnected: Boolean get() = connected
    actual val isClosed: Boolean get() = closedBeforeConnect || d?.closed == true
    actual val localAddress: InetAddress? get() = local
    actual val remoteAddress: InetAddress? get() = remote

    actual fun bufferSizes(receive: Int, send: Int) { receiveBuffer = receive; sendBuffer = send }

    actual fun bind(address: InetAddress) { source = address }

    actual fun connect(address: InetAddress, port: Int, timeoutMs: Int) {
        if (isClosed) throw SocketException("Socket closed")
        check(d == null) { "already connected" }
        val x = openDescriptor(!address.isIPv4)
        d = x
        if (closedBeforeConnect) { x.close(); throw SocketException("Socket closed") }
        if (receiveBuffer > 0) x.option(SOL_SOCKET, SO_RCVBUF, receiveBuffer)
        if (sendBuffer > 0) x.option(SOL_SOCKET, SO_SNDBUF, sendBuffer)
        x.option(IPPROTO_TCP, TCP_NODELAY, if (tcpNoDelay) 1 else 0)
        try {
            x.use { fd ->
                source?.let { s ->
                    val a = socketAddress(s, 0)
                    if (a.usePinned { platform.posix.bind(fd, it.addressOf(0).reinterpret(), a.size.convert()) } != 0) throw failure(errno, "bind")
                }
                val a = socketAddress(address, port)
                val r = a.usePinned { platform.posix.connect(fd, it.addressOf(0).reinterpret(), a.size.convert()) }
                if (r != 0) {
                    if (errno != EINPROGRESS && errno != EINTR) throw failure(errno, "connect")
                    if (!x.await(POLLOUT, timeoutMs)) throw SocketTimeoutException("connect timed out")
                    val code = memScoped {
                        val v = alloc<IntVar>()
                        val n = alloc<socklen_tVar>().apply { value = sizeOf<IntVar>().convert() }
                        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, v.ptr, n.ptr) != 0) errno else v.value
                    }
                    if (code != 0) throw failure(code, "connect")
                }
            }
        } catch (e: Throwable) {
            x.close()
            throw e
        }
        local = x.name(false)?.first
        remote = x.name(true)?.first ?: address
        connected = true
    }

    private fun open(): Descriptor = d?.takeIf { isConnected || it.closed } ?: throw SocketException(if (isClosed) "Socket closed" else "Socket is not connected")

    actual val inputStream: InputStream = object : InputStream() {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            require(offset >= 0 && length > 0 && offset + length <= buffer.size) { "range outside the buffer" }
            val x = open()
            return x.use { fd ->
                val timeout = soTimeout
                val deadline = nanoTime() + timeout * 1_000_000L
                var result: Int
                while (true) {
                    val n = buffer.usePinned { platform.posix.recv(fd, it.addressOf(offset), length.convert(), 0) }.toInt()
                    if (n >= 0) {
                        if (n == 0 && x.closed) throw SocketException("Socket closed")
                        result = if (n == 0) -1 else n
                        break
                    }
                    val e = errno
                    if (e == EINTR) continue
                    if (e != EAGAIN) throw if (x.closed) SocketException("Socket closed") else failure(e, "read")
                    val left = if (timeout > 0) ((deadline - nanoTime() + 999_999) / 1_000_000).toInt() else 0
                    if ((timeout > 0 && left <= 0) || !x.await(POLLIN, left)) throw SocketTimeoutException("Read timed out")
                }
                result
            }
        }
        override fun close() = this@Socket.close()
    }

    actual val outputStream: OutputStream = object : OutputStream() {
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            require(offset >= 0 && length > 0 && offset + length <= buffer.size) { "range outside the buffer" }
            val x = open()
            x.use { fd ->
                var done = 0
                while (done < length) {
                    val n = buffer.usePinned { platform.posix.send(fd, it.addressOf(offset + done), (length - done).convert(), sendFlags) }.toInt()
                    if (n >= 0) { done += n; continue }
                    val e = errno
                    if (e == EINTR) continue
                    if (e != EAGAIN) throw if (x.closed) SocketException("Socket closed") else failure(e, "write")
                    x.await(POLLOUT, 0)
                }
            }
        }
        override fun close() = this@Socket.close()
    }

    actual override fun close() { closedBeforeConnect = true; d?.close() }

    internal companion object {
        fun of(fd: Int): Socket { quietSigpipe(fd); return Socket(Descriptor(fd)) }
    }
}

actual class ServerSocket actual constructor(port: Int, bindAddress: InetAddress?, backlog: Int) : Closeable {
    private val d = openDescriptor(bindAddress?.isIPv4 == false)

    init {
        d.option(SOL_SOCKET, SO_REUSEADDR, 1)
        val a = socketAddress(bindAddress, port)
        val bound = a.usePinned { platform.posix.bind(d.fd, it.addressOf(0).reinterpret(), a.size.convert()) } == 0 &&
            platform.posix.listen(d.fd, backlog) == 0
        if (!bound) {
            val e = failure(errno, "bind")
            d.close()
            throw e
        }
    }

    actual val localPort: Int = d.name(false)?.second ?: port
    @Volatile actual var soTimeout: Int = 0
    actual val isClosed: Boolean get() = d.closed

    actual fun accept(): Socket = d.use { fd ->
        val timeout = soTimeout
        val deadline = nanoTime() + timeout * 1_000_000L
        var client: Int
        while (true) {
            client = platform.posix.accept(fd, null, null)
            if (client >= 0) break
            val e = errno
            if (e == EINTR) continue
            if (e != EAGAIN) throw if (d.closed) SocketException("Socket closed") else failure(e, "accept")
            val left = if (timeout > 0) ((deadline - nanoTime() + 999_999) / 1_000_000).toInt() else 0
            if ((timeout > 0 && left <= 0) || !d.await(POLLIN, left)) throw SocketTimeoutException("Accept timed out")
        }
        Socket.of(client)
    }

    actual override fun close() = d.close()
}
