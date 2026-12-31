package com.ps4smartcheat.platform

internal actual fun quietSigpipe(fd: Int) {}
internal actual val sendFlags: Int = platform.posix.MSG_NOSIGNAL
