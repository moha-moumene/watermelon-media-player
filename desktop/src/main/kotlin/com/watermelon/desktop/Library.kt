package com.watermelon.desktop

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger

data class Song(val file: File, val title: String, val artist: String, val album: String, val durationMs: Long) {
    val key: String get() = file.path
    val folder: String get() = file.parent ?: ""
}

object Library {
    val extensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "aif", "aiff")

    fun scan(folders: List<File>): List<Song> {
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
        val files = folders.filter { it.isDirectory }.flatMap { root ->
            root.walkTopDown().onEnter { !it.name.startsWith(".") }
                .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in extensions }.toList()
        }.distinctBy { it.path }
        return files.parallelStream().map { read(it) }.toList().sortedBy { it.title.lowercase() }
    }

    fun read(f: File): Song = try {
        val af = AudioFileIO.read(f)
        val tag = af.tag
        fun field(k: FieldKey) = runCatching { tag?.getFirst(k) }.getOrNull()?.takeIf { it.isNotBlank() }
        Song(
            f, field(FieldKey.TITLE) ?: f.nameWithoutExtension, field(FieldKey.ARTIST) ?: "Unknown artist",
            field(FieldKey.ALBUM) ?: "", af.audioHeader.trackLength * 1000L
        )
    } catch (_: Throwable) { Song(f, f.nameWithoutExtension, "Unknown artist", "", 0) }
}
