package com.ps4smartcheat.platform

import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer

expect val fileSystem: FileSystem

fun Path.exists(): Boolean = try { fileSystem.exists(this) } catch (e: okio.IOException) { false } // e.g. below a file
fun Path.readText(): String = fileSystem.read(this) { readUtf8() }
fun Path.readBytes(): ByteArray = fileSystem.read(this) { readByteArray() }
fun Path.writeText(text: String) { fileSystem.write(this) { writeUtf8(text) } }
fun Path.writeBytes(bytes: ByteArray) { fileSystem.write(this) { write(bytes) } }
fun Path.fileSize(): Long = fileSystem.metadataOrNull(this)?.size ?: 0
fun Path.createDirectories(): Boolean = try { fileSystem.createDirectories(this); true } catch (e: IOException) { false }
fun Path.listFiles(): List<Path> = fileSystem.listOrNull(this).orEmpty()

/** True when the file is gone afterwards. */
fun Path.delete(): Boolean = try { fileSystem.delete(this, mustExist = false); true } catch (e: IOException) { false }

/** Moves this file over [target] in one step; false when the system refuses. */
fun Path.renameTo(target: Path): Boolean = try { fileSystem.atomicMove(this, target); true } catch (e: IOException) { false }

/** New empty file with a unique name in [dir]. */
fun createTempFile(prefix: String, suffix: String, dir: Path): Path {
    dir.createDirectories()
    val p = dir / (prefix + randomId() + suffix).toPath()
    fileSystem.write(p, mustCreate = true) {}
    return p
}

/** The system's directory for short-lived files. */
expect val temporaryDirectory: Path

/** Read-only memory-mapped file of little-endian 64-bit numbers; stays outside the app's own memory budget. */
expect class MappedLongs(path: Path) : Closeable {
    operator fun get(index: Int): Long
    override fun close()
}

/** File opened for reading and writing at any position. */
class RandomAccessFile(path: Path) : Closeable {
    private val handle = fileSystem.openReadWrite(path)
    fun write(position: Long, data: ByteArray, offset: Int, length: Int) = handle.write(position, data, offset, length)
    fun readFully(position: Long, dst: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val n = handle.read(position + done, dst, offset + done, length - done)
            if (n < 0) throw okio.EOFException()
            done += n
        }
    }
    override fun close() = handle.close()
}

/** File contents as streams. */
fun Path.outputStream(): OutputStream = object : OutputStream() {
    private val sink = fileSystem.sink(this@outputStream).buffer()
    override fun write(buffer: ByteArray, offset: Int, length: Int) { sink.write(buffer, offset, length) }
    override fun flush() = sink.flush()
    override fun close() = sink.close()
}

fun Path.inputStream(): InputStream = object : InputStream() {
    private val source = fileSystem.source(this@inputStream).buffer()
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = if (length == 0) 0 else source.read(buffer, offset, length)
    override fun close() = source.close()
}
