package com.windstrom5.rebit.playback

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * [SourceOpener] for Android: a bare path or file:// opens the file directly (falling back
 * to the ContentResolver), a content:// URI goes through the ContentResolver (falling back
 * to its path when that's a readable file). The same rules WavDecoder always used.
 */
class AndroidSourceOpener(context: Context) : SourceOpener {
    private val resolver = context.applicationContext.contentResolver

    override fun open(uri: String): InputStream? {
        val target = if (uri.startsWith("/")) Uri.fromFile(File(uri)) else Uri.parse(uri)
        if (target.scheme == "file") {
            val file = File(target.path ?: target.schemeSpecificPart)
            return if (file.exists()) FileInputStream(file) else resolver.openInputStream(target)
        }
        return try {
            resolver.openInputStream(target)
        } catch (_: Exception) {
            target.path?.let(::File)?.takeIf { it.exists() }?.let(::FileInputStream)
        }
    }
}
