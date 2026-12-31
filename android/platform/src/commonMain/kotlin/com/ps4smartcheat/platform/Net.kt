package com.ps4smartcheat.platform

import okio.IOException

expect open class SocketException(message: String) : IOException
expect class ConnectException(message: String) : SocketException
expect class NoRouteToHostException(message: String) : SocketException
expect open class SocketTimeoutException(message: String) : IOException
expect class UnknownHostException(message: String) : IOException

/** An IPv4 (4 bytes) or IPv6 (16 bytes) address. */
class InetAddress(val address: ByteArray) {
    init { require(address.size == 4 || address.size == 16) { "Not an IP address" } }

    val isIPv4: Boolean get() = address.size == 4
    private fun b(i: Int) = address[i].toInt() and 0xFF

    val isLoopback: Boolean get() = if (isIPv4) b(0) == 127 else (0 until 15).all { b(it) == 0 } && b(15) == 1
    /** 169.254.0.0/16, fe80::/10. */
    val isLinkLocal: Boolean get() = if (isIPv4) b(0) == 169 && b(1) == 254 else b(0) == 0xFE && (b(1) and 0xC0) == 0x80
    /** RFC 1918 networks; the deprecated fec0::/10 for IPv6. */
    val isSiteLocal: Boolean get() = if (isIPv4) b(0) == 10 || (b(0) == 172 && b(1) in 16..31) || (b(0) == 192 && b(1) == 168)
    else b(0) == 0xFE && (b(1) and 0xC0) == 0xC0

    val hostAddress: String get() = if (isIPv4) address.joinToString(".") { (it.toInt() and 0xFF).toString() }
    else (0 until 8).joinToString(":") { ((b(2 * it) shl 8) or b(2 * it + 1)).toString(16) }

    override fun equals(other: Any?): Boolean = other is InetAddress && address.contentEquals(other.address)
    override fun hashCode(): Int = address.contentHashCode()
    override fun toString(): String = hostAddress

    companion object {
        val LOOPBACK = InetAddress(byteArrayOf(127, 0, 0, 1))

        /** Resolves [host] (a name or a literal address); IPv4 first. Throws [UnknownHostException]. */
        fun getByName(host: String): InetAddress = resolve(host).let { all -> all.firstOrNull { it.isIPv4 } ?: all.firstOrNull() }
            ?: throw UnknownHostException(host)
    }
}

internal expect fun resolve(host: String): List<InetAddress>

/**
 * Blocking TCP connection. [close] may be called from another thread and ends a blocked call there. A call that takes
 * longer than [soTimeout] ms (0 = no limit) throws [SocketTimeoutException] and leaves the connection usable.
 */
expect class Socket() : Closeable {
    var tcpNoDelay: Boolean
    var soTimeout: Int
    /** Asks for larger kernel buffers; to be called before [connect]. */
    fun bufferSizes(receive: Int, send: Int)
    /** Chooses the local address of the following [connect]. */
    fun bind(address: InetAddress)
    fun connect(address: InetAddress, port: Int, timeoutMs: Int)
    val isConnected: Boolean
    val isClosed: Boolean
    val localAddress: InetAddress?
    val remoteAddress: InetAddress?
    val inputStream: InputStream
    val outputStream: OutputStream
    override fun close()
}

/** Listening TCP socket on [port] (0 = any free one) of [bindAddress] (null = every interface). */
expect class ServerSocket(port: Int, bindAddress: InetAddress? = null, backlog: Int = 50) : Closeable {
    val localPort: Int
    var soTimeout: Int
    val isClosed: Boolean
    fun accept(): Socket
    override fun close()
}
