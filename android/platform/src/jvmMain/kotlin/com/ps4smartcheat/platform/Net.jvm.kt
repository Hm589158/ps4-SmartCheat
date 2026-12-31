package com.ps4smartcheat.platform

import java.net.InetSocketAddress
import java.net.InetAddress as JavaAddress
import java.net.ServerSocket as JavaServerSocket
import java.net.Socket as JavaSocket

actual typealias SocketException = java.net.SocketException
actual typealias ConnectException = java.net.ConnectException
actual typealias NoRouteToHostException = java.net.NoRouteToHostException
actual typealias SocketTimeoutException = java.net.SocketTimeoutException
actual typealias UnknownHostException = java.net.UnknownHostException

internal actual fun resolve(host: String): List<InetAddress> = JavaAddress.getAllByName(host).map { InetAddress(it.address) }

private fun InetAddress.toJava(): JavaAddress = JavaAddress.getByAddress(address)

actual class Socket private constructor(private val s: JavaSocket) : Closeable {
    actual constructor() : this(JavaSocket())

    actual var tcpNoDelay: Boolean by s::tcpNoDelay
    actual var soTimeout: Int by s::soTimeout
    actual fun bufferSizes(receive: Int, send: Int) { s.receiveBufferSize = receive; s.sendBufferSize = send }
    actual fun bind(address: InetAddress) = s.bind(InetSocketAddress(address.toJava(), 0))
    actual fun connect(address: InetAddress, port: Int, timeoutMs: Int) = s.connect(InetSocketAddress(address.toJava(), port), timeoutMs)
    actual val isConnected: Boolean get() = s.isConnected
    actual val isClosed: Boolean get() = s.isClosed
    actual val localAddress: InetAddress? get() = s.localAddress?.let { InetAddress(it.address) }
    actual val remoteAddress: InetAddress? get() = s.inetAddress?.let { InetAddress(it.address) }

    actual val inputStream: InputStream by lazy {
        val i = s.getInputStream()
        object : InputStream() {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = i.read(buffer, offset, length)
            override fun close() = s.close()
        }
    }
    actual val outputStream: OutputStream by lazy {
        val o = s.getOutputStream()
        object : OutputStream() {
            override fun write(buffer: ByteArray, offset: Int, length: Int) = o.write(buffer, offset, length)
            override fun flush() = o.flush()
            override fun close() = s.close()
        }
    }

    actual override fun close() = s.close()

    internal companion object {
        fun of(s: JavaSocket) = Socket(s)
    }
}

actual class ServerSocket actual constructor(port: Int, bindAddress: InetAddress?, backlog: Int) : Closeable {
    private val s = JavaServerSocket()

    init {
        try {
            s.reuseAddress = true
            s.bind(InetSocketAddress(bindAddress?.toJava(), port), backlog)
        } catch (e: Exception) {
            s.close()
            throw e
        }
    }

    actual val localPort: Int get() = s.localPort
    actual var soTimeout: Int by s::soTimeout
    actual val isClosed: Boolean get() = s.isClosed
    actual fun accept(): Socket = Socket.of(s.accept())
    actual override fun close() = s.close()
}
