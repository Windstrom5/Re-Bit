package com.windstrom5.rebit.desktop.karaoke

import com.windstrom5.rebit.desktop.library.Track
import com.windstrom5.rebit.domain.model.AudioFileFormat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Real-model check on a real song: run with -Drebit.sample=<audio file>. Skipped otherwise. */
class StemCacheManualTest {
    @Test
    fun separatesARealSong() {
        val path = System.getProperty("rebit.sample")
        assumeTrue("set -Drebit.sample to run", path != null && File(path).isFile)
        val f = File(path!!)
        val track = Track(f.absolutePath, f.nameWithoutExtension, "", null, 0, 30_000,
            AudioFileFormat.WAV, 44_100, 24, 2, f.lastModified())
        StemCache.forTrack(track).dir.deleteRecursively()
        val t0 = System.nanoTime()
        val song = StemCache.separate(track) {}
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("SEPARATION: ${ms} ms -> ${song.dir}")
        println("MELODY: ${song.melody?.notes?.size} notes")
    }
}
