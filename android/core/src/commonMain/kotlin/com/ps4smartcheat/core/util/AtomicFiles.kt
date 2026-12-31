package com.ps4smartcheat.core.util

import com.ps4smartcheat.platform.createDirectories
import com.ps4smartcheat.platform.delete
import com.ps4smartcheat.platform.renameTo
import com.ps4smartcheat.platform.writeText
import okio.IOException
import okio.Path

object AtomicFiles {
    /** Writes [text] to a temp file next to [file] and renames it over [file], so readers never see half a file. */
    fun writeText(file: Path, text: String) {
        file.parent?.createDirectories()
        val tmp = file.sibling(file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw IOException("Could not replace ${file.name}")
        }
    }
}

/** A file called [name] in the same directory. */
fun Path.sibling(name: String): Path = parent?.resolve(name) ?: throw IOException("$this has no directory")
