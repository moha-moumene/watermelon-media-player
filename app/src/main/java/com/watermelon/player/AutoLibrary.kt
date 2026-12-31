package com.watermelon.player

import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Browsable media tree for Android Auto (and any other MediaBrowser client): Songs, Folders, Playlists, Radio favourites, Radio by country. */
@OptIn(UnstableApi::class)
class AutoLibrary(private val ctx: Context) : MediaLibrarySession.Callback {
    private val io = Executors.newCachedThreadPool()
    private val parentOf = ConcurrentHashMap<String, String>()
    private val stationCache = ConcurrentHashMap<String, List<RadioStation>>()
    private val prefs = ctx.getSharedPreferences("wm", Context.MODE_PRIVATE)

    private fun <T> async(block: () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        io.execute { try { f.set(block()) } catch (e: Throwable) { f.setException(e) } }
        return f
    }

    private fun folder(id: String, title: String, sub: String? = null) = MediaItem.Builder().setMediaId(id).setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setIsBrowsable(true).setIsPlayable(false).setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()
    ).build()

    private fun songItem(s: Song) = MediaItem.Builder().setMediaId(s.key).setUri(s.uri).setMediaMetadata(
        MediaMetadata.Builder().setTitle(s.title).setArtist(s.artist).setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()
    ).build()

    private fun stationItem(name: String, url: String, label: String) = MediaItem.Builder().setMediaId("radio:$name|$url").setUri(url).setMediaMetadata(
        MediaMetadata.Builder().setTitle(name).setArtist("📻 $label").setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION).build()
    ).build()

    private fun songs(): List<Song> { Share.ensure(ctx); return Share.songs }
    private fun folders() = songs().filter { it.path != null }.groupBy { it.path!!.substringBeforeLast('/') }.toList()
        .sortedBy { it.first.substringAfterLast('/').lowercase() }
    private fun favCountries() = (prefs.getString("radioFavCc", "") ?: "").split(',').filter { it.length == 2 }
        .ifEmpty { listOf(java.util.Locale.getDefault().country.ifEmpty { "US" }) }

    private fun childrenOf(id: String): List<MediaItem> = when {
        // Same four tabs as the phone app: Songs, Folders, Lists, Radio.
        id == "root" -> listOf(folder("songs", "🎵 Songs"), folder("folders", "📁 Folders"), folder("lists", "📃 Lists"), folder("radio", "📻 Radio"))
        id == "songs" -> songs().map(::songItem)
        id == "folders" -> folders().mapIndexed { i, f -> folder("f:$i", f.first.substringAfterLast('/'), "${f.second.size} songs") }
        id.startsWith("f:") -> folders().getOrNull(id.substring(2).toIntOrNull() ?: -1)?.second?.map(::songItem) ?: emptyList()
        id == "lists" -> listOf(folder("favsongs", "❤️ Favourite songs")) + PlaylistStore(ctx).names().map { folder("pl:$it", it) }
        id == "favsongs" -> { val f = prefs.getStringSet("favs", emptySet()) ?: emptySet(); songs().filter { it.key in f }.map(::songItem) }
        id == "radio" -> listOf(folder("radiofav", "❤️ Favourite stations")) + favCountries().map { folder("cc:$it", "${Radio.flag(it)} ${Radio.countryName(it)}") }
        id.startsWith("pl:") -> PlaylistStore(ctx).read(id.substring(3)).let { e -> M3u.resolve(e, songs()).filterNotNull().map(::songItem) }
        id == "radiofav" -> {
            Share.radio = emptyList(); Share.ensure(ctx)
            val have = Share.radio.toMutableList()
            // Favourites saved before their stream addresses were stored: look them up in the favourite countries' lists.
            val missing = (prefs.getStringSet("radioFavs", emptySet()) ?: emptySet()) - have.map { it.first }.toSet()
            if (missing.isNotEmpty()) {
                for (cc in favCountries()) {
                    val sts = runCatching { stationCache.getOrPut(cc) { Radio.fetch(cc) } }.getOrDefault(emptyList())
                    sts.filter { it.name in missing && have.none { h -> h.first == it.name } }.forEach { have += it.name to it.variants[it.defaultIndex].url }
                }
                if (have.size > Share.radio.size) {
                    Share.radio = have
                    prefs.edit().putString("radioFavUrls", have.joinToString("\n") { it.first + "\t" + it.second }).apply()
                }
            }
            have.map { (n, u) -> stationItem(n, u, "favourite") }
        }
        id == "radiocc" -> favCountries().map { folder("cc:$it", "${Radio.flag(it)} ${Radio.countryName(it)}") }
        id.startsWith("cc:") -> {
            val cc = id.substring(3)
            val sts = stationCache.getOrPut(cc) { Radio.fetch(cc) }
            sts.take(150).map { st -> val v = st.variants[st.defaultIndex]; stationItem(st.name, v.url, v.label) }
        }
        else -> emptyList()
    }

    /** A controller (the car) only sends a media id: rebuild the playable item from it. */
    private fun resolve(m: MediaItem): MediaItem {
        if (m.localConfiguration != null) return m
        val id = m.mediaId
        if (id.startsWith("radio:")) {
            val name = id.substringAfter("radio:").substringBefore('|'); val url = id.substringAfter('|', "")
            if (url.isNotEmpty()) return stationItem(name, url, "radio")
        }
        songs().firstOrNull { it.key == id }?.let { return songItem(it) }
        return m
    }

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
        val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(State.stopCommand)
            .add(State.shuffleCommand).add(State.repeatCommand).add(State.boostCommand).add(State.favCommand).build()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(cmds).build()
    }

    override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
        val p = session.player
        when (customCommand.customAction) {
            "WM_STOP" -> p.stop()
            "WM_SHUFFLE" -> p.shuffleModeEnabled = !p.shuffleModeEnabled
            "WM_REPEAT" -> p.repeatMode = when (p.repeatMode) { androidx.media3.common.Player.REPEAT_MODE_OFF -> androidx.media3.common.Player.REPEAT_MODE_ALL
                androidx.media3.common.Player.REPEAT_MODE_ALL -> androidx.media3.common.Player.REPEAT_MODE_ONE; else -> androidx.media3.common.Player.REPEAT_MODE_OFF }
            "WM_FAV" -> p.currentMediaItem?.mediaId?.let { Fav.toggle(ctx, it); Layout.onChange?.invoke() }
            "WM_BOOST" -> (p as? androidx.media3.exoplayer.ExoPlayer)?.let { Layout.cycleBoost(ctx, it) }
        }
        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: MediaLibraryService.LibraryParams?) =
        Futures.immediateFuture(LibraryResult.ofItem(folder("root", "Watermelon"), params))

    override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int,
                               params: MediaLibraryService.LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = async {
        val all = try { childrenOf(parentId) } catch (e: Exception) { return@async LibraryResult.ofError<ImmutableList<MediaItem>>(LibraryResult.RESULT_ERROR_IO) }
        all.forEach { parentOf[it.mediaId] = parentId }
        val from = (page * pageSize).coerceAtMost(all.size); val to = (from + pageSize).coerceAtMost(all.size)
        LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
    }

    override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = async {
        if (mediaId == "root") LibraryResult.ofItem(folder("root", "Watermelon"), null)
        else LibraryResult.ofItem(resolve(MediaItem.Builder().setMediaId(mediaId).build()), null)
    }

    override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
        async { mediaItems.map(::resolve).toMutableList() }

    /** Picking one song/station in the car queues its whole list, so next/previous work. */
    override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long):
        ListenableFuture<MediaSession.MediaItemsWithStartPosition> = async {
        val one = mediaItems.singleOrNull()
        val parent = one?.let { parentOf[it.mediaId] }
        if (one != null && parent != null) {
            val sib = runCatching { childrenOf(parent) }.getOrNull().orEmpty().filter { it.mediaMetadata.isPlayable == true }
            val i = sib.indexOfFirst { it.mediaId == one.mediaId }
            if (i >= 0) {
                val list = if (sib.size > 200) List(200) { sib[(i + it) % sib.size] } else sib
                return@async MediaSession.MediaItemsWithStartPosition(list, if (sib.size > 200) 0 else i, startPositionMs)
            }
        }
        MediaSession.MediaItemsWithStartPosition(mediaItems.map(::resolve), startIndex, startPositionMs)
    }
}
