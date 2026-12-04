package com.windstrom5.rebit.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class KaraokeEngineTest {

    private fun midiToHz(m: Float) = 440f * 2f.pow((m - 69f) / 12f)

    /** A "voice": fundamental plus two harmonics, so YIN sees something voice-like. */
    private fun tone(hz: Float, ms: Int, rate: Int, amp: Float = 0.3f, phase0: Double = 0.0): FloatArray {
        val n = rate * ms / 1000
        return FloatArray(n) { i ->
            val p = phase0 + 2 * PI * hz * i / rate
            (amp * (sin(p) + 0.5 * sin(2 * p) + 0.25 * sin(3 * p)) / 1.75).toFloat()
        }
    }

    @Test
    fun trackerFindsTheFundamental() {
        for (hz in listOf(110f, 220f, 392f, 880f)) {
            val got = ArrayList<Float>()
            PitchTracker(44_100) { f, _ -> if (f > 0) got += f }.feed(tone(hz, 400, 44_100))
            assertTrue("no pitch for $hz", got.isNotEmpty())
            val median = got.sorted()[got.size / 2]
            assertEquals("pitch for $hz", hz, median, hz * 0.01f)
        }
    }

    @Test
    fun trackerIsSilentOnSilence() {
        var voiced = 0
        PitchTracker(48_000) { f, _ -> if (f > 0) voiced++ }.feed(FloatArray(48_000))
        assertEquals(0, voiced)
    }

    @Test
    fun extractorTurnsAVocalIntoNotes() {
        val rate = 44_100
        val parts = listOf(
            tone(midiToHz(60f), 500, rate), tone(midiToHz(64f), 500, rate),
            FloatArray(rate * 300 / 1000), tone(midiToHz(67f), 800, rate),
        )
        val ex = MelodyExtractor(rate)
        parts.forEach { ex.feed(it) }
        val notes = ex.finish().notes
        assertEquals("notes: $notes", 3, notes.size)
        assertEquals(60f, notes[0].midi, 0.3f)
        assertEquals(64f, notes[1].midi, 0.3f)
        assertEquals(67f, notes[2].midi, 0.3f)
        assertEquals(1300f, notes[2].startMs.toFloat(), 80f)
        assertEquals(800f, notes[2].durationMs.toFloat(), 90f)
    }

    @Test
    fun guideRoundTripsThroughItsCacheFormat() {
        val g = MelodyGuide(listOf(GuideNote(0, 500, 60.12f), GuideNote(600, 900, 64f)))
        val back = MelodyGuide.decode(g.encode())
        assertEquals(g.notes, back!!.notes)
        assertNull(MelodyGuide.decode("something else"))
        assertEquals(64f, g.at(700)!!.midi)
        assertNull(g.at(550))
    }

    // ---- scorer -------------------------------------------------------------------

    private val song = MelodyGuide(
        listOf(
            GuideNote(0, 600, 60f), GuideNote(700, 1300, 62f), GuideNote(1400, 2600, 64f),
            GuideNote(2800, 3400, 65f), GuideNote(3500, 5000, 67f),
        ),
    )

    /** Plays the song through the scorer: [sing] gives the singer's MIDI at guide time t. */
    private fun perform(latency: Long = 150, sing: (t: Long) -> Float?): KaraokeResult {
        val s = KaraokeScorer(song, latency)
        var t = -200L
        while (t <= 5300) {
            val m = sing(t)
            s.feed(t + latency, if (m == null) 0f else midiToHz(m))
            t += 10
        }
        return s.result()
    }

    @Test
    fun singingTheMelodyScoresHigh() {
        val r = perform { song.at(it)?.midi }
        assertTrue("score ${r.score}", r.score >= 90)
        assertEquals(100, r.pitchPercent)
        assertEquals(5, r.notesPerfect)
        assertEquals(5, r.maxCombo)
    }

    @Test
    fun anOctaveDownCountsTheSame() {
        val r = perform { song.at(it)?.midi?.minus(12) }
        assertEquals(100, r.pitchPercent)
    }

    @Test
    fun aSemitoneOffScoresLow() {
        val r = perform { song.at(it)?.midi?.plus(1) }
        assertTrue("score ${r.score}", r.score < 10)
        assertEquals(0, r.notesPerfect)
    }

    @Test
    fun silenceScoresZero() {
        val r = perform { null }
        assertEquals(0.0, r.score, 0.0)
        assertEquals(0, r.notesSung)
    }

    @Test
    fun singingHalfTheNotesScoresAboutHalf() {
        val r = perform { t -> song.at(t)?.takeIf { it.startMs < 2700 }?.midi }
        assertTrue("pitch ${r.pitchPercent}", r.pitchPercent in 35..55)
    }

    @Test
    fun slightlyFlatStillGetsFullPitchCredit() {
        val r = perform { song.at(it)?.midi?.minus(0.2f) }
        assertEquals(100, r.pitchPercent)
    }

    @Test
    fun vibratoOnLongNotesIsRecognisedAndRewarded() {
        val flat = perform { song.at(it)?.midi }
        val vib = perform { t -> song.at(t)?.midi?.plus((0.5 * sin(2 * PI * 6 * t / 1000.0)).toFloat()) }
        assertTrue("vibratos ${vib.vibratos}", vib.vibratos >= 2)
        assertTrue("vibrato ${vib.score} vs flat ${flat.score}", vib.score >= flat.score - 6)
    }

    @Test
    fun lateEntryWithinTheSlackStillCounts() {
        val r = perform { t -> song.at(t - 80)?.midi }
        assertTrue("pitch ${r.pitchPercent}", r.pitchPercent >= 85)
    }

    @Test
    fun linesAreGradedSeparately() {
        val s = KaraokeScorer(song, 0)
        var t = 0L
        s.setLine(0, "first")
        while (t < 1350) {
            s.feed(t, song.at(t)?.midi?.let(::midiToHz) ?: 0f)
            t += 10
        }
        s.setLine(1, "second")
        while (t < 5000) {
            s.feed(t, 0f)
            t += 10
        }
        val r = s.result()
        assertEquals(2, r.lines.size)
        assertEquals(Judgement.PERFECT, r.lines[0].judgement)
        assertEquals(Judgement.MISS, r.lines[1].judgement)
    }

    @Test
    fun liveStateFollowsTheSinger() {
        val s = KaraokeScorer(song, 0)
        s.feed(100, midiToHz(60f))
        val live = s.live()
        assertNotNull(live.targetMidi)
        assertEquals(60f, live.singerMidi!!, 0.01f)
        assertTrue(abs(live.centsOff!!) < 1f)
    }

    @Test
    fun foldedCentsIgnoresOctaves() {
        assertEquals(0f, KaraokeScorer.foldedCents(72f, 60f), 0.01f)
        assertEquals(100f, KaraokeScorer.foldedCents(61f, 60f), 0.01f)
        assertEquals(500f, KaraokeScorer.foldedCents(67f, 60f), 0.01f)
    }
}
