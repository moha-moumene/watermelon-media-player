package com.watermelon.player

import java.io.File

/** A set of songs that look like the same recording. [keep] is the copy we suggest to keep. */
data class DupGroup(val songs: List<Song>, val keep: Song, val sizes: Map<String, Long>)

object Duplicates {
    private val copyMark = Regex("""(\s*[\(\[]\d+[\)\]]|\s+copy(\s*\d+)?|\s*-\s*copy(\s*\d+)?)$""", RegexOption.IGNORE_CASE)
    private fun norm(s: String): String {
        var t = s.trim().lowercase()
        while (true) { val n = t.replace(copyMark, "").trim(); if (n == t) break; t = n }
        return t.replace(Regex("[^\\p{L}\\p{N}]"), "")
    }
    private fun nameOf(s: Song) = s.path?.let { File(it).nameWithoutExtension } ?: s.title
    private fun isCopyName(s: Song) = copyMark.containsMatchIn(nameOf(s).trim())
    private fun sizeOf(s: Song): Long = s.path?.let { runCatching { File(it).length() }.getOrDefault(0L) } ?: 0L

    /** Same title and artist (ignoring case, punctuation and "(1)" / "copy" suffixes) and a duration within 3 seconds. */
    fun find(songs: List<Song>): List<DupGroup> {
        val byKey = songs.filter { it.path != null }.groupBy { s ->
            val t = norm(s.title).ifEmpty { norm(nameOf(s)) }
            val a = norm(s.artist).takeUnless { it.startsWith("unknownartist") } ?: ""
            "$t|$a"
        }
        val out = ArrayList<DupGroup>()
        for ((_, same) in byKey) {
            if (same.size < 2) continue
            // split by duration so a short intro and a long remix with the same title are not mixed up
            val clusters = ArrayList<MutableList<Song>>()
            for (s in same.sortedBy { it.durationMs }) {
                val c = clusters.lastOrNull()
                if (c != null && s.durationMs - c.last().durationMs <= 3000) c += s else clusters += mutableListOf(s)
            }
            for (c in clusters) {
                if (c.size < 2) continue
                val sizes = c.associate { it.key to sizeOf(it) }
                val keep = c.sortedWith(
                    compareByDescending<Song> { sizes[it.key] ?: 0L }
                        .thenBy { isCopyName(it) }
                        .thenBy { it.path?.length ?: Int.MAX_VALUE }
                ).first()
                out += DupGroup(c.sortedWith(compareBy({ it != keep }, { it.path })), keep, sizes)
            }
        }
        return out.sortedBy { it.keep.title.lowercase() }
    }
}
