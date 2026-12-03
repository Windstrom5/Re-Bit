package com.windstrom5.rebit.playback

import java.io.InputStream

/**
 * Opens the bytes behind a track path for the file decoders ([WavDecoder], [AiffDecoder],
 * [DsdDecoder]): a content:// or file:// URI on Android, a plain file path on desktop.
 * Null when it can't be opened.
 */
fun interface SourceOpener {
    fun open(uri: String): InputStream?
}
