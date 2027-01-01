package com.watermelon.player

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File

data class Song(
    val uri: Uri, val title: String, val artist: String, val album: String,
    val durationMs: Long, val path: String?
) {
    val key: String get() = path ?: uri.toString()
}

object Library {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wm", Context.MODE_PRIVATE)
    /** Folders the user chose (absolute paths). Empty = the whole library. */
    fun folders(ctx: Context): List<String> = prefs(ctx).getString("libFolders", "")!!.lines().filter { it.isNotBlank() }
    fun saveFolders(ctx: Context, l: List<String>) = prefs(ctx).edit().putString("libFolders", l.joinToString("\n")).apply()

    /** Turn a folder-picker tree Uri into a real path, e.g. primary:Music/Rai -> /storage/emulated/0/Music/Rai. */
    fun pathOfTree(uri: Uri): String? {
        val id = android.provider.DocumentsContract.getTreeDocumentId(uri) ?: return null
        val vol = id.substringBefore(':'); val rel = id.substringAfter(':', "").trim('/')
        val root = if (vol == "primary") "/storage/emulated/0" else "/storage/$vol"
        return if (rel.isEmpty()) root else "$root/$rel"
    }

    fun scan(ctx: Context): List<Song> {
        val allowed = folders(ctx).map { it.trimEnd('/') + "/" }
        return scanAll(ctx).let { l -> if (allowed.isEmpty()) l else l.filter { s -> s.path != null && allowed.any { s.path.startsWith(it) } } }
    }

    fun videoFolders(ctx: Context): List<String> = prefs(ctx).getString("videoFolders", "")!!.lines().filter { it.isNotBlank() }
    fun saveVideoFolders(ctx: Context, l: List<String>) = prefs(ctx).edit().putString("videoFolders", l.joinToString("\n")).apply()

    /** Videos inside the folders chosen for sharing. No folder chosen = nothing shared. */
    fun scanVideos(ctx: Context): List<Song> {
        val allowed = videoFolders(ctx).map { it.trimEnd('/') + "/" }
        if (allowed.isEmpty()) return emptyList()
        val out = ArrayList<Song>()
        val proj = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATA)
        ctx.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, null, null, "${MediaStore.Video.Media.TITLE} COLLATE NOCASE")?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(3) ?: continue
                if (allowed.none { path.startsWith(it) }) continue
                out += Song(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)),
                    c.getString(1) ?: File(path).nameWithoutExtension, "", "", c.getLong(2), path)
            }
        }
        return out
    }

    private fun scanAll(ctx: Context): List<Song> {
        val out = ArrayList<Song>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATA
        )
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE"
        )?.use { c ->
            while (c.moveToNext()) {
                val artist = c.getString(2)?.takeIf { it != "<unknown>" } ?: "Unknown artist"
                out += Song(
                    ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0)),
                    c.getString(1) ?: "Untitled", artist, c.getString(3) ?: "",
                    c.getLong(4), c.getString(5)
                )
            }
        }
        return out
    }
}

data class M3uEntry(val ref: String, val title: String?, val seconds: Int)

object M3u {
    fun parse(text: String): List<M3uEntry> {
        val out = ArrayList<M3uEntry>()
        var title: String? = null
        var secs = -1
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", true)) {
                val body = line.substring(8)
                secs = body.substringBefore(',').trim().toDoubleOrNull()?.toInt() ?: -1
                title = body.substringAfter(',', "").trim().ifEmpty { null }
            } else if (!line.startsWith("#")) {
                out += M3uEntry(line, title, secs); title = null; secs = -1
            }
        }
        return out
    }

    fun format(entries: List<M3uEntry>): String = buildString {
        append("#EXTM3U\n")
        for (e in entries) {
            append("#EXTINF:").append(e.seconds).append(',').append(e.title ?: File(e.ref).name).append('\n')
            append(e.ref).append('\n')
        }
    }

    fun entryFor(s: Song) = M3uEntry(s.key, "${s.artist} - ${s.title}", (s.durationMs / 1000).toInt())

    /** Match entries to library songs by full path, then by file name. */
    fun resolve(entries: List<M3uEntry>, songs: List<Song>): List<Song?> {
        val byPath = HashMap<String, Song>(); val byName = HashMap<String, Song>()
        for (s in songs) { byPath[s.key] = s; s.path?.let { byName.putIfAbsent(File(it).name.lowercase(), s) } }
        return entries.map { e ->
            byPath[e.ref] ?: byName[File(e.ref.replace('\\', '/')).name.lowercase()]
        }
    }
}

class PlaylistStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "playlists").apply { mkdirs() }
    private fun file(name: String) = File(dir, clean(name) + ".m3u")
    fun clean(n: String) = n.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "Playlist" }
    fun names(): List<String> =
        dir.listFiles { f -> f.extension == "m3u" }?.map { it.nameWithoutExtension }?.sortedBy { it.lowercase() } ?: emptyList()
    fun read(name: String): List<M3uEntry> = file(name).takeIf { it.exists() }?.let { M3u.parse(it.readText()) } ?: emptyList()
    fun write(name: String, entries: List<M3uEntry>) { file(name).writeText(M3u.format(entries)) }
    fun delete(name: String) { file(name).delete() }
}


/** Detects files that look like unfinished downloads: empty, starting with zero bytes, or with whole 4 KB blocks of zeros inside. */
object Damage {
    fun isDamaged(ctx: android.content.Context, uri: Uri): Boolean = try {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            java.io.FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                val len = ch.size()
                if (len < 2048) return@use true
                fun zeros(pos: Long, n: Int): Boolean {
                    val b = java.nio.ByteBuffer.allocate(n)
                    val r = ch.read(b, pos)
                    if (r <= 0) return true
                    val a = b.array(); for (i in 0 until r) if (a[i].toInt() != 0) return false
                    return true
                }
                if (zeros(0, 4)) return@use true
                listOf(len / 4, len / 2, len * 3 / 4, len - 8192).any { zeros(it, 4096) }
            }
        } ?: false
    } catch (_: Exception) { false } // unreadable for another reason: do not accuse the file
}

// ---------------------------------------------------------------- backup + relink

/** What we remember about a song so it can be found again after files were moved or renamed. */
data class SongRef(val title: String, val artist: String?, val durMs: Long)

object Relink {
    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun knownArtist(a: String?) = a?.takeIf { it.isNotBlank() && it != "Unknown artist" && it != "Opened file" }

    fun refOf(e: M3uEntry): SongRef {
        val t = e.title?.takeIf { it.isNotBlank() } ?: File(e.ref.replace('\\', '/')).nameWithoutExtension
        val parts = t.split(" - ", limit = 2)
        return if (parts.size == 2) SongRef(parts[1].trim(), parts[0].trim(), e.seconds * 1000L)
        else SongRef(t.trim(), null, if (e.seconds > 0) e.seconds * 1000L else -1L)
    }
    fun refOf(s: Song) = SongRef(s.title, knownArtist(s.artist), s.durationMs)

    /** Result: best song, whether it is a confident match, or null when nothing on the phone looks like it. */
    fun find(ref: SongRef, songs: List<Song>): Pair<Song, Boolean>? {
        val t = norm(ref.title); if (t.isEmpty()) return null
        var c = songs.filter { norm(it.title) == t }
        if (c.isEmpty()) return null
        val a = knownArtist(ref.artist)?.let(::norm)
        if (a != null) c.filter { norm(it.artist) == a }.takeIf { it.isNotEmpty() }?.let { c = it }
        val durOk = if (ref.durMs > 0) c.filter { Math.abs(it.durationMs - ref.durMs) <= 2000 } else c
        val pool = durOk.ifEmpty { c }
        val best = if (ref.durMs > 0) pool.minByOrNull { Math.abs(it.durationMs - ref.durMs) }!! else pool.first()
        val haveClue = a != null || ref.durMs > 0 // a bare common title alone is never an automatic match
        val confident = haveClue && durOk.isNotEmpty() && (durOk.size == 1 || (a != null && ref.durMs > 0 && durOk.count { Math.abs(it.durationMs - best.durationMs) <= 500 } == 1))
        return best to confident
    }
}

/** One entry that could be re-attached. playlist == null means a favourite (oldKey is its old key). */
data class RelinkItem(
    val playlist: String?, val index: Int, val oldKey: String,
    val label: String, val song: Song, val confident: Boolean
)
data class RelinkResult(val items: List<RelinkItem>, val notFound: Int, val scanned: Int)

object Search {
    private fun n(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
    /** Every word must appear in title, artist or album, so "Artist A" also finds "Artist B feat. Artist A". Artist matches come first. */
    fun filter(list: List<Song>, q: String): List<Song> {
        val words = n(q).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return list
        val hits = list.filter { s -> val h = n(s.title + " " + s.artist + " " + s.album); words.all { it in h } }
        val qn = n(q.trim())
        return hits.sortedBy { if (n(s2(it)).contains(qn)) 0 else 1 }
    }
    private fun s2(s: Song) = s.artist
}

/** Splits "A feat. B & C" style artist fields so every artist gets ONE group holding all their songs, collaborations included. */
object Artists {
    private val protectedNames = listOf("tyler, the creator", "earth, wind & fire", "earth, wind and fire", "ac/dc", "crosby, stills & nash", "crosby, stills, nash & young", "emerson, lake & palmer", "blood, sweat & tears")
    // Always a separator between artists.
    private val hard = Regex("""\s*(?:;|/|,|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+|\s+with\s+|\s+x\s+|\s+vs\.?\s+|\s+\+\s+)\s*""", RegexOption.IGNORE_CASE)
    // Only a separator when one side is an artist that also appears alone in the library ("Simon & Garfunkel" stays whole).
    private val soft = Regex("""\s+(?:&|and)\s+""", RegexOption.IGNORE_CASE)
    private fun key(s: String) = s.trim().lowercase()

    private fun hardSplit(a: String): List<String> {
        if (protectedNames.any { key(a) == it }) return listOf(a.trim())
        return a.split(hard).map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(a.trim()) }
    }

    fun split(artist: String, known: Set<String>): List<String> {
        val parts = hardSplit(artist)
        val out = ArrayList<String>()
        parts.forEachIndexed { i, p ->
            val sides = p.split(soft).map { it.trim() }.filter { it.isNotEmpty() }
            val listEnd = parts.size > 1 && i == parts.lastIndex        // "A, B & C": the last & closes the list
            if (sides.size > 1 && (listEnd || sides.any { key(it) in known })) out += sides else out += p
        }
        return out.distinctBy { key(it) }
    }

    /** group name -> songs. A song appears once in the group of each of its artists. */
    fun group(songs: List<Song>): Map<String, List<Song>> {
        val fields = songs.map { it.artist }.distinct()
        // artists that appear on their own (no separators): used to decide about "&" / "and"
        val known = fields.filter { hardSplit(it).size == 1 && !soft.containsMatchIn(it) }.map(::key).toSet()
        val names = HashMap<String, HashMap<String, Int>>() // key -> spelling -> count
        val byKey = LinkedHashMap<String, MutableList<Song>>()
        for (s in songs) for (a in split(s.artist, known)) {
            val k = key(a)
            names.getOrPut(k) { HashMap() }.merge(a, 1, Int::plus)
            byKey.getOrPut(k) { ArrayList() } += s
        }
        return byKey.entries.associate { (k, v) -> (names[k]!!.maxByOrNull { it.value }!!.key) to v.distinctBy { it.key } }
    }
}
