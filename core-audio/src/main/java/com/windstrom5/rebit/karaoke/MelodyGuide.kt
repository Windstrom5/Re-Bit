package com.windstrom5.rebit.karaoke

/** One note of the sung melody: [midi] is fractional (the median of what was sung). */
data class GuideNote(val startMs: Long, val endMs: Long, val midi: Float) {
    val durationMs: Long get() = endMs - startMs
}

/**
 * The song's vocal melody as notes on a timeline: what karaoke machines draw as the
 * scrolling bars and score the singer against. Built once per song by [MelodyExtractor]
 * from the vocal stem and cached with [encode] / [decode].
 */
class MelodyGuide(val notes: List<GuideNote>) {

    /** Notes overlapping [fromMs, toMs], in order. */
    fun between(fromMs: Long, toMs: Long): List<GuideNote> {
        val i = firstEndingAfter(fromMs)
        val out = ArrayList<GuideNote>()
        for (k in i until notes.size) {
            val n = notes[k]
            if (n.startMs > toMs) break
            out += n
        }
        return out
    }

    /** The note sounding at [ms], or null in a rest. */
    fun at(ms: Long): GuideNote? = notes.getOrNull(firstEndingAfter(ms))?.takeIf { it.startMs <= ms }

    /** Lowest and highest note, for scaling the pitch lane; null when empty. */
    val range: ClosedFloatingPointRange<Float>? =
        if (notes.isEmpty()) null else notes.minOf { it.midi }..notes.maxOf { it.midi }

    private fun firstEndingAfter(ms: Long): Int {
        var lo = 0
        var hi = notes.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (notes[mid].endMs <= ms) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun encode(): String = buildString {
        append(HEADER).append('\n')
        for (n in notes) append(n.startMs).append(',').append(n.endMs).append(',').append(n.midi).append('\n')
    }

    companion object {
        private const val HEADER = "rebit-melody v1"

        /** Null when [text] isn't a guide this version wrote. */
        fun decode(text: String): MelodyGuide? {
            val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
            if (lines.firstOrNull() != HEADER) return null
            val notes = lines.drop(1).map { line ->
                val (s, e, m) = line.split(',')
                GuideNote(s.toLong(), e.toLong(), m.toFloat())
            }
            return MelodyGuide(notes)
        }
    }
}
