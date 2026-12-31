package com.watermelon.player

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Output { PHONE, DLNA, BOTH }

class AppVm(app: Application) : AndroidViewModel(app) {
    private val MAX_QUEUE = 300
    val player = PlayerHolder.get(app)
    private val store = PlaylistStore(app)
    private val prefs = app.getSharedPreferences("wm", Context.MODE_PRIVATE)
    private val byKey = HashMap<String, Song>()

    var songs by mutableStateOf<List<Song>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    var favs by mutableStateOf(prefs.getStringSet("favs", emptySet())!!.toSet()); private set
    var playlists by mutableStateOf(store.names()); private set
    var plVersion by mutableIntStateOf(0); private set
    var current by mutableStateOf<Song?>(null); private set
    var isPlaying by mutableStateOf(false); private set
    var shuffle by mutableStateOf(false); private set
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF); private set
    var sleepEndsAt by mutableLongStateOf(0L); private set
    var renderers by mutableStateOf<List<Renderer>>(emptyList()); private set
    var scanning by mutableStateOf(false); private set
    var casting by mutableStateOf<Renderer?>(null); private set
    var outputMode by mutableStateOf(Output.valueOf(prefs.getString("out", "DLNA")!!)); private set
    var sharing by mutableStateOf(prefs.getBoolean("share", false)); private set
    var setupDone by mutableStateOf(prefs.getBoolean("setup", false)); private set
    var message by mutableStateOf<String?>(null)
    var bad by mutableStateOf(prefs.getStringSet("bad", emptySet())!!.toSet()); private set
    var scanStatus by mutableStateOf<String?>(null); private set
    var ignoreFocus by mutableStateOf(prefs.getBoolean("ignoreFocus", true)); private set
    private val defCc = java.util.Locale.getDefault().country.ifEmpty { "US" }
    private fun ccList(k: String) = prefs.getString(k, null)?.split(',')?.filter { it.length == 2 }
    var favCountries by mutableStateOf(ccList("radioFavCc") ?: listOf(defCc)); private set
    var activeCountries by mutableStateOf((ccList("radioActiveCc") ?: listOf(favCountries.first())).toSet()); private set
    private val stationCache = HashMap<String, List<RadioStation>>()
    var stations by mutableStateOf<List<RadioStation>>(emptyList()); private set
    var radioLoading by mutableStateOf(false); private set
    var radioError by mutableStateOf<String?>(null); private set
    var radioFavs by mutableStateOf(prefs.getStringSet("radioFavs", emptySet())!!.toSet()); private set
    fun toggleRadioFav(st: RadioStation) {
        radioFavs = if (st.name in radioFavs) radioFavs - st.name else radioFavs + st.name
        prefs.edit().putStringSet("radioFavs", radioFavs.toSet()).apply()
        syncRadioShare(st)
    }
    /** Keep name -> stream URL of favourite stations so the DLNA server can list them as a "Radio" folder even without the UI. */
    private fun syncRadioShare(st: RadioStation? = null) {
        val m = LinkedHashMap<String, String>()
        prefs.getString("radioFavUrls", "")!!.lineSequence().forEach { l -> l.split('\t').takeIf { it.size == 2 }?.let { m[it[0]] = it[1] } }
        if (st != null) { if (st.name in radioFavs) m[st.name] = st.variants[variantIndex(st)].url else m.remove(st.name) }
        m.keys.retainAll(radioFavs)
        prefs.edit().putString("radioFavUrls", m.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
        Share.radio = m.toList()
    }
    val versionName: String get() = getApplication<Application>().let {
        runCatching { it.packageManager.getPackageInfo(it.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    var style by mutableStateOf(runCatching { UiStyle.valueOf(prefs.getString("style", "CLASSIC")!!) }.getOrDefault(UiStyle.CLASSIC)); private set
    fun updateStyle(s: UiStyle) { style = s; prefs.edit().putString("style", s.name).apply() }
    private val radioPick = HashMap<String, Int>().also { m -> // station name -> chosen variant index, remembered
        prefs.getString("radioPick", "")!!.lineSequence().forEach { l -> l.split('\t').takeIf { it.size == 2 }?.let { m[it[0]] = it[1].toIntOrNull() ?: 0 } }
    }

    var boostDb by mutableIntStateOf(0); private set
    private val handler = Handler(Looper.getMainLooper())
    private val sleepRunnable = Runnable { player.pause(); sleepEndsAt = 0 }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(p: Boolean) { isPlaying = p }
        override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
            // Safety net: the phone must never stay muted unless we are really casting to a DLNA-only renderer.
            if (casting == null && player.volume == 0f) { PlayerHolder.baseVolume = 1f; player.volume = PlayerHolder.duck }
            val r = casting ?: return
            viewModelScope.launch { runCatching { if (ready) Dlna.play(r) else Dlna.pause(r) } }
        }
        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            current = item?.let(::songOf); loadBoost()
            if (casting != null && current != null) castCurrent()
        }
        override fun onShuffleModeEnabledChanged(e: Boolean) { shuffle = e }
        override fun onRepeatModeChanged(m: Int) { repeat = m }
    }

    init {
        player.addListener(listener)
        State.notice = { msg -> message = msg }
        Share.onStopRadio = { stopRadioDlna() }
        Share.onStopped = { expired ->
            sharing = false; shareEnd = 0L
            if (casting != null) stopCasting()
            if (radioOnDlna != null) stopRadioDlna()
            if (expired) message = "DLNA sharing stopped (time limit reached). The phone still plays locally."
        }
        State.badSong = { k -> flagBad(k) }
        Ducker.onTalking = { duckTalking = it }
        PlayerHolder.baseVolume = 1f; player.volume = PlayerHolder.duck // a previous cast session (DLNA only) may have left the shared player muted
        syncRadioShare()
        shuffle = player.shuffleModeEnabled; repeat = player.repeatMode; isPlaying = player.isPlaying
        current = player.currentMediaItem?.let(::songOf); loadBoost()
    }
    private fun songOf(m: MediaItem): Song = byKey[m.mediaId] ?: Song(
        m.localConfiguration?.uri ?: Uri.EMPTY, m.mediaMetadata.title?.toString() ?: "Audio",
        m.mediaMetadata.artist?.toString() ?: "", "", 0, m.mediaId
    )
    var lastTab = prefs.getInt("tab", 0)
    fun saveTab(t: Int) { lastTab = t; prefs.edit().putInt("tab", t).apply() }
    private fun boostKey(s: Song?) = if (s?.key?.startsWith("radio:") == true) "boost:" + s.key.substringAfter("radio:").substringBefore('|') else "boost:songs"
    private fun loadBoost() { boostDb = prefs.getInt(boostKey(current), 0); Boost.set(boostDb) }
    fun setBoost(db: Int) { boostDb = db; Boost.set(db); prefs.edit().putInt(boostKey(current), db).apply() }
    val boostAvailable get() = Boost.available
    val isRadio get() = current?.key?.startsWith("radio:") == true
    fun stop() { player.stop(); isPlaying = false }
    override fun onCleared() { prefs.unregisterOnSharedPreferenceChangeListener(prefListener); Ducker.onTalking = null; player.removeListener(listener); handler.removeCallbacks(sleepRunnable) }

    var libFolders by mutableStateOf(Library.folders(app)); private set
    fun addLibFolder(uri: Uri) {
        val p = Library.pathOfTree(uri) ?: run { message = "Could not read that folder"; return }
        if (p !in libFolders) { libFolders = libFolders + p; Library.saveFolders(getApplication(), libFolders); loadLibrary(); message = "Added $p" }
    }
    fun removeLibFolder(p: String) { libFolders = libFolders - p; Library.saveFolders(getApplication(), libFolders); loadLibrary() }

    var videoFolders by mutableStateOf(Library.videoFolders(app)); private set
    fun addVideoFolder(uri: Uri) {
        val p = Library.pathOfTree(uri) ?: run { message = "Could not read that folder"; return }
        if (p !in videoFolders) { videoFolders = videoFolders + p; saveVideoFolders(); message = "Sharing videos from $p" }
    }
    fun removeVideoFolder(p: String) { videoFolders = videoFolders - p; saveVideoFolders() }
    private fun saveVideoFolders() {
        Library.saveVideoFolders(getApplication(), videoFolders)
        viewModelScope.launch { Share.videos = withContext(Dispatchers.IO) { Library.scanVideos(getApplication()) } }
    }

    fun loadLibrary() = viewModelScope.launch {
        val list = withContext(Dispatchers.IO) { Library.scan(getApplication()) }
        Share.videos = withContext(Dispatchers.IO) { Library.scanVideos(getApplication()) }
        songs = list; Share.songs = list; Share.favs = favs; list.forEach { byKey[it.key] = it }; loaded = true; plVersion++
        val keys = list.map { it.key }.toSet()
        if (bad.any { it !in keys }) { bad = bad.filter { it in keys }.toSet(); saveBad() }
        if (prefs.getInt("scanCount", -1) != list.size) scanDamaged()
    }

    // ---- damaged / unfinished songs
    private fun saveBad() = prefs.edit().putStringSet("bad", bad).apply()
    fun isBad(s: Song) = s.key in bad
    val badSongs get() = songs.filter { it.key in bad }
    fun flagBad(key: String) { if (key !in bad && !key.startsWith("radio:")) { bad = bad + key; saveBad() } }
    fun unflag(keys: Collection<String>) { bad = bad - keys.toSet(); saveBad() }
    fun scanDamaged() {
        if (scanStatus?.startsWith("Scanning") == true) return
        val list = songs.filter { it.path != null || it.uri.scheme == "content" }
        viewModelScope.launch {
            val found = HashSet<String>()
            withContext(Dispatchers.IO) {
                list.forEachIndexed { i, s ->
                    if (i % 25 == 0) withContext(Dispatchers.Main) { scanStatus = "Scanning… ${i * 100 / list.size.coerceAtLeast(1)}%" }
                    if (Damage.isDamaged(getApplication(), s.uri)) found += s.key
                }
            }
            bad = found; saveBad(); prefs.edit().putInt("scanCount", songs.size).apply()
            scanStatus = if (found.isEmpty()) "No damaged songs found (${list.size} checked)" else "${found.size} damaged or unfinished song(s) found, flagged with ⚠️"
        }
    }

    fun updateIgnoreFocus(v: Boolean) {
        ignoreFocus = v; prefs.edit().putBoolean("ignoreFocus", v).apply(); PlayerHolder.applyFocus(player, v)
    }

    // ---- radio
    private fun saveCc() = prefs.edit().putString("radioFavCc", favCountries.joinToString(",")).putString("radioActiveCc", activeCountries.joinToString(",")).apply()
    fun toggleFavCountry(cc: String) {
        if (cc in favCountries) { favCountries = favCountries - cc; activeCountries = activeCountries - cc }
        else { favCountries = favCountries + cc; activeCountries = activeCountries + cc }
        if (activeCountries.isEmpty() && favCountries.isNotEmpty()) activeCountries = setOf(favCountries.first())
        saveCc(); loadStations()
    }
    fun addCountries(list: List<String>) {
        favCountries = favCountries + list.filter { it !in favCountries }; activeCountries = activeCountries + list; saveCc(); loadStations()
    }
    fun toggleActiveCountry(cc: String) {
        val n = if (cc in activeCountries) activeCountries - cc else activeCountries + cc
        if (n.isEmpty()) return
        activeCountries = n; saveCc(); loadStations()
    }
    private var loadJob: kotlinx.coroutines.Job? = null
    fun loadStations(force: Boolean = false) {
        loadJob?.cancel()
        val ccs = activeCountries.sortedBy { favCountries.indexOf(it) }
        if (force) ccs.forEach { stationCache.remove(it) }
        radioError = null
        fun publish() { stations = Radio.merge(ccs.mapNotNull { stationCache[it] }) }
        publish()
        if (ccs.all { it in stationCache }) { radioLoading = false; return }
        radioLoading = true
        loadJob = viewModelScope.launch {
            var failed = 0
            for (cc in ccs) {
                if (cc in stationCache) continue
                try { stationCache[cc] = withContext(Dispatchers.IO) { Radio.fetch(cc) }; publish() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { failed++; radioError = "Could not load ${Radio.countryName(cc)} (${e.message ?: "network"})" }
            }
            radioLoading = false
        }
    }
    fun variantIndex(st: RadioStation) = (radioPick[st.name] ?: st.defaultIndex).coerceIn(st.variants.indices)
    fun pickVariant(st: RadioStation, i: Int) {
        radioPick[st.name] = i
        if (st.name in radioFavs) syncRadioShare(st)
        prefs.edit().putString("radioPick", radioPick.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
        // Switch live if this station is playing now.
        if (current?.key?.startsWith("radio:${st.name}|") == true) playStation(st)
    }
    private fun radioSong(st: RadioStation): Song {
        val v = st.variants[variantIndex(st)]
        return Song(Uri.parse(v.url), st.name, "📻 ${v.label}", "radio", 0, "radio:${st.name}|${v.url}")
    }
    /** Queue = the visible station list, so lock-screen next/previous zap between stations. */
    fun playStation(st: RadioStation, list: List<RadioStation> = stations) {
        val l = list.ifEmpty { listOf(st) }
        val idx = l.indexOfFirst { it.name == st.name }.coerceAtLeast(0)
        val q = if (l.size > 100) List(100) { l[(idx + it) % l.size] } else l
        play(q.map(::radioSong), if (l.size > 100) 0 else idx)
    }

    // ---- favourites
    fun isFav(s: Song) = s.key in favs
    fun toggleFav(s: Song) {
        favs = if (isFav(s)) favs - s.key else favs + s.key
        prefs.edit().putStringSet("favs", favs.toSet()).apply(); Share.favs = favs
        Layout.onChange?.invoke() // refresh the heart on the car / notification player
    }
    /** Favourites toggled from Android Auto (another component writes the same preferences). */
    private val prefListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
        when (key) {
            "favs" -> { val n = sp.getStringSet("favs", emptySet())!!.toSet(); if (n != favs) { favs = n; Share.favs = n } }
            "radioFavs" -> { val n = sp.getStringSet("radioFavs", emptySet())!!.toSet(); if (n != radioFavs) radioFavs = n }
        }
    }

    init { prefs.registerOnSharedPreferenceChangeListener(prefListener) }

    // ---- delete a song from the phone
    var deleteTarget by mutableStateOf<Song?>(null)
    fun canDelete(s: Song) = s.uri.authority == "media" && !s.key.startsWith("radio:")
    /** Called after the file is really gone: forget it everywhere and refresh the list. */
    fun songDeleted(s: Song) {
        favs = favs - s.key; prefs.edit().putStringSet("favs", favs.toSet()).apply(); Share.favs = favs
        unflag(listOf(s.key))
        for (i in player.mediaItemCount - 1 downTo 0) if (player.getMediaItemAt(i).mediaId == s.key) player.removeMediaItem(i)
        message = "Deleted \"${s.title}\""
        loadLibrary()
    }

    // ---- duplicate songs
    var duplicates by mutableStateOf<List<DupGroup>>(emptyList()); private set
    var dupStatus by mutableStateOf<String?>(null); private set
    fun findDuplicates() = viewModelScope.launch {
        dupStatus = "Searching…"
        val l = withContext(Dispatchers.IO) { Duplicates.find(songs) }
        duplicates = l
        dupStatus = if (l.isEmpty()) "No duplicates found (${songs.size} songs checked)" else "${l.size} duplicate group(s) found"
    }
    /** Called after Android confirmed the deletion of these files. */
    fun songsDeleted(list: List<Song>) {
        val keys = list.map { it.key }.toSet()
        favs = favs - keys; prefs.edit().putStringSet("favs", favs.toSet()).apply(); Share.favs = favs
        unflag(keys)
        for (i in player.mediaItemCount - 1 downTo 0) if (player.getMediaItemAt(i).mediaId in keys) player.removeMediaItem(i)
        message = "Deleted ${list.size} duplicate song(s)"
        duplicates = duplicates.map { g -> DupGroup(g.songs.filter { it.key !in keys }, g.keep, g.sizes) }.filter { it.songs.size > 1 }
        dupStatus = if (duplicates.isEmpty()) "No duplicates left" else "${duplicates.size} duplicate group(s) found"
        loadLibrary()
    }

    // ---- dialogue ducking (microphone hears the passengers talking, music goes down a bit)
    var duckOn by mutableStateOf(prefs.getBoolean("duckOn", false)); private set
    var duckSens by mutableFloatStateOf(prefs.getFloat("duckSens", 0.5f)); private set
    var duckDepth by mutableFloatStateOf(prefs.getFloat("duckDepth", 0.35f)); private set
    var duckTalking by mutableStateOf(false); private set
    fun setDuck(on: Boolean) {
        duckOn = on; prefs.edit().putBoolean("duckOn", on).apply(); refreshDuck()
    }
    fun updateDuckSens(v: Float) { duckSens = v; prefs.edit().putFloat("duckSens", v).apply() }
    fun updateDuckDepth(v: Float) { duckDepth = v; prefs.edit().putFloat("duckDepth", v).apply() }
    /** Starts or stops the microphone service. Must be called while the app is on screen (Android 14 rule for microphone services). */
    fun refreshDuck() {
        val app = getApplication<Application>()
        if (duckOn && androidx.core.content.ContextCompat.checkSelfPermission(app, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, DuckService::class.java))
        else app.stopService(Intent(app, DuckService::class.java))
    }
    // favourites keep an order the user can change; `favs` stays a set because the car and DLNA read it
    private var favOrder by mutableStateOf(prefs.getString("favOrder", "")!!.lines().filter { it.isNotBlank() })
    val favSongs: List<Song> get() {
        val bySong = songs.filter { it.key in favs }.associateBy { it.key }
        val ordered = favOrder.mapNotNull { bySong[it] }
        val seen = ordered.map { it.key }.toSet()
        return ordered + bySong.values.filter { it.key !in seen }
    }
    /** Move a favourite by [delta] places; use a big negative / positive number to send it to the top / bottom. */
    fun moveFav(key: String, delta: Int) {
        val keys = favSongs.map { it.key }.toMutableList()
        val i = keys.indexOf(key); if (i < 0) return
        val j = (i + delta).coerceIn(0, keys.size - 1)
        if (j == i) return
        keys.add(j, keys.removeAt(i))
        favOrder = keys; prefs.edit().putString("favOrder", keys.joinToString("\n")).apply()
    }
    fun saveFavsAsPlaylist(name: String) {
        val n = createPlaylist(name); addAllToPlaylist(n, favSongs)
    }

    // ---- star ratings (1-5)
    var ratings by mutableStateOf(
        prefs.getString("ratings", "")!!.lineSequence().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to (it[1].toIntOrNull() ?: 0) } }.filter { it.second in 1..5 }.toMap()
    ); private set
    fun rating(s: Song) = ratings[s.key] ?: 0
    fun setRating(s: Song, stars: Int) {
        ratings = if (stars in 1..5) ratings + (s.key to stars) else ratings - s.key
        prefs.edit().putString("ratings", ratings.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
    }
    /** Rated songs, best first. Smart shuffle: 5-star songs are much more likely to come early than 1-star ones. */
    fun ratedSongs(minStars: Int) = songs.filter { rating(it) >= minStars.coerceAtLeast(1) }.sortedByDescending { rating(it) }
    fun smartShuffle(list: List<Song>): List<Song> = list.sortedByDescending { Math.pow(Math.random(), 1.0 / rating(it).coerceAtLeast(1)) }

    // ---- playback
    private fun item(s: Song) = MediaItem.Builder().setUri(s.uri).setMediaId(s.key)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(s.title).setArtist(s.artist).build()).build()

    fun play(list: List<Song>, index: Int) {
        if (list.isEmpty()) return
        if (index in list.indices && list[index].key in bad) {
            message = "\"${list[index].title}\" is flagged ⚠️ as damaged or unfinished. Remove it in Settings → Damaged songs."
            return
        }
        // Flagged songs never enter the queue.
        if (bad.isNotEmpty() && list.any { it.key in bad }) {
            val tapped = list.getOrNull(index)
            val clean = list.filter { it.key !in bad }
            if (clean.isEmpty()) return
            return play(clean, clean.indexOf(tapped).coerceAtLeast(0))
        }
        // Hand ExoPlayer a bounded queue: loading the whole library (thousands of items) on the main thread made starting a song stall.
        val q = if (list.size > MAX_QUEUE) List(MAX_QUEUE) { list[(index + it) % list.size] } else list
        val start = if (list.size > MAX_QUEUE) 0 else index
        q.forEach { byKey[it.key] = it }
        player.setMediaItems(q.map(::item), start, 0)
        player.prepare(); player.play()
        getApplication<Application>().startService(Intent(getApplication(), PlaybackService::class.java))
        current = q[start]
        if (casting != null) castCurrent()
    }
    fun playUri(uri: Uri) {
        val name = getApplication<Application>().contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) } else null
        } ?: uri.lastPathSegment ?: "Audio"
        play(listOf(Song(uri, name.substringBeforeLast('.'), "Opened file", "", 0, null)), 0)
    }
    fun playNext(s: Song) {
        byKey[s.key] = s
        if (player.mediaItemCount == 0) play(listOf(s), 0) else player.addMediaItem(player.currentMediaItemIndex + 1, item(s))
    }
    fun togglePlay() {
        val st = player.playbackState
        if (player.playWhenReady && st != Player.STATE_ENDED && st != Player.STATE_IDLE) player.pause()
        else { if (st == Player.STATE_IDLE) player.prepare(); if (st == Player.STATE_ENDED) player.seekToDefaultPosition(); player.play() }
    }
    fun seekTo(ms: Long) {
        player.seekTo(ms)
        casting?.let { r -> viewModelScope.launch { Dlna.seek(r, ms) } }
    }
    fun next() = player.seekToNextMediaItem()
    fun prev() { if (player.currentPosition > 3000) seekTo(0) else player.seekToPreviousMediaItem() }
    fun toggleShuffle() { player.shuffleModeEnabled = !player.shuffleModeEnabled }
    fun cycleRepeat() {
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
    val playingNow get() = isPlaying

    fun setSleep(minutes: Int) {
        handler.removeCallbacks(sleepRunnable)
        if (minutes <= 0) { sleepEndsAt = 0; return }
        sleepEndsAt = System.currentTimeMillis() + minutes * 60_000L
        handler.postDelayed(sleepRunnable, minutes * 60_000L)
    }

    // ---- playlists
    private fun refreshPl() { playlists = store.names(); plVersion++ }
    fun createPlaylist(name: String): String { val n = store.clean(name); if (n !in store.names()) store.write(n, emptyList()); refreshPl(); return n }
    fun addToPlaylist(name: String, s: Song) { store.write(name, store.read(name) + M3u.entryFor(s)); refreshPl() }
    fun addAllToPlaylist(name: String, list: List<Song>) { store.write(name, store.read(name) + list.map(M3u::entryFor)); refreshPl(); message = "Added ${list.size} to \"$name\"" }
    /** Folders that directly contain audio files (an "album" = one folder), sorted by name. */
    fun folders(): List<Pair<String, List<Song>>> = songs.filter { it.path != null }
        .groupBy { it.path!!.substringBeforeLast('/') }
        .map { (k, v) -> k to v.sortedWith(compareBy({ it.path!!.lowercase() })) }
        .sortedBy { it.first.substringAfterLast('/').lowercase() }
    fun removeFromPlaylist(name: String, idx: Int) { store.write(name, store.read(name).toMutableList().apply { removeAt(idx) }); refreshPl() }
    fun moveInPlaylist(name: String, idx: Int, delta: Int) {
        val l = store.read(name).toMutableList(); val j = (idx + delta).coerceIn(0, (l.size - 1).coerceAtLeast(0))
        if (idx !in l.indices || j == idx) return
        l.add(j, l.removeAt(idx)); store.write(name, l); refreshPl()
    }
    fun deletePlaylist(name: String) { store.delete(name); refreshPl() }
    fun readPlaylist(name: String): List<Pair<M3uEntry, Song?>> {
        val e = store.read(name); return e.zip(M3u.resolve(e, songs))
    }
    fun importPlaylist(uri: Uri) {
        val app = getApplication<Application>()
        val text = app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return
        val name = app.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) } else null
        }?.substringBeforeLast('.') ?: "Imported"
        var n = store.clean(name); var i = 2
        while (n in store.names()) n = "${store.clean(name)} ($i)".also { i++ }
        store.write(n, M3u.parse(text)); refreshPl(); message = "Imported \"$n\""
    }
    fun exportPlaylist(name: String, uri: Uri) {
        getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use { it.write(M3u.format(store.read(name)).toByteArray()) }
        message = "Exported \"$name.m3u\""
    }

    // ---- radio on DLNA, independent of the phone's own playback
    var radioRenderer by mutableStateOf<Renderer?>(null); private set
    var radioOnDlna by mutableStateOf<String?>(null); private set
    fun chooseRadioRenderer(r: Renderer) { radioRenderer = r }
    /** Send a station straight to the renderer through the phone's relay; the phone's player is not touched. */
    fun castRadio(st: RadioStation, r: Renderer? = radioRenderer) {
        val rr = r ?: return
        radioRenderer = rr
        val v = st.variants[variantIndex(st)]; val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                val url = withContext(Dispatchers.IO) { MediaServer.urlForRadio(app, v.url, v.codec) }
                Dlna.cast(rr, url, st.name, "📻 ${v.label}", "audio/mpeg", "object.item.audioItem.audioBroadcast")
                radioOnDlna = st.name
            } catch (e: Exception) { message = "Radio cast failed: ${e.message}"; radioOnDlna = null }
        }
    }
    fun stopRadioDlna() { val r = radioRenderer; radioOnDlna = null; radioRenderer = null; if (r != null) viewModelScope.launch { Dlna.stop(r) } }

    // ---- DLNA
    fun scanRenderers() = viewModelScope.launch {
        scanning = true
        renderers = runCatching { Dlna.discover(getApplication()) }.getOrDefault(emptyList())
        scanning = false
    }
    private fun applyOutput() { PlayerHolder.baseVolume = if (casting != null && outputMode == Output.DLNA) 0f else 1f; player.volume = PlayerHolder.baseVolume * PlayerHolder.duck }
    fun setOutput(m: Output) {
        outputMode = m; prefs.edit().putString("out", m.name).apply()
        if (m == Output.PHONE) stopCasting() else applyOutput()
    }
    fun castTo(r: Renderer) {
        if (outputMode == Output.PHONE) setOutput(Output.DLNA)
        casting = r; applyOutput(); castCurrent()
    }
    fun stopCasting() {
        val r = casting ?: return
        casting = null; applyOutput()
        viewModelScope.launch { Dlna.stop(r) }
    }
    // ---- background / sharing
    /** 0 = no time limit. Default is 6 hours: a forgotten server must not drain the battery. */
    var shareEnd by mutableLongStateOf(prefs.getLong("shareEnd", 0L)); private set
    fun enableSharing(on: Boolean, hours: Int = 6, resume: Boolean = false) {
        val app = getApplication<Application>()
        sharing = on; prefs.edit().putBoolean("share", on).apply()
        if (on) {
            if (!resume) { shareEnd = if (hours <= 0) 0L else System.currentTimeMillis() + hours * 3_600_000L; prefs.edit().putLong("shareEnd", shareEnd).apply() }
            androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, ShareService::class.java))
        } else {
            shareEnd = 0L
            if (casting != null) stopCasting()
            if (radioOnDlna != null) stopRadioDlna()
            app.startService(Intent(app, ShareService::class.java).setAction("stop"))
        }
    }
    fun startSharingIfEnabled() {
        if (!sharing) return
        // An old install had no limit stored: give it the default 6 h from now.
        if (!prefs.contains("shareEnd")) { enableSharing(true, 6); return }
        val end = prefs.getLong("shareEnd", 0L)
        if (end in 1..System.currentTimeMillis()) { enableSharing(false); message = "DLNA sharing stopped (time limit reached)."; return }
        shareEnd = end; enableSharing(true, resume = true)
    }
    fun finishSetup(share: Boolean) { setupDone = true; prefs.edit().putBoolean("setup", true).apply(); enableSharing(share) }
    private fun castCurrent() {
        val r = casting ?: return; val s = current ?: return
        val app = getApplication<Application>()
        viewModelScope.launch {
            try {
                // Network/IP lookups and content queries stay off the main thread.
                val url = withContext(Dispatchers.IO) {
                    if (s.uri.scheme == "http" || s.uri.scheme == "https") return@withContext Triple(MediaServer.urlForRadio(app, s.uri.toString()), "audio/mpeg", 0)
                    val mime = app.contentResolver.getType(s.uri)?.takeIf { it.startsWith("audio") } ?: "audio/mpeg"
                    val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "mp3"
                    Triple(MediaServer.urlFor(app, s.uri, mime, ext), mime, 0)
                }
                Dlna.cast(r, url.first, s.title, s.artist, url.second)
                if (!player.playWhenReady) Dlna.pause(r)
            } catch (e: Exception) { message = "Cast failed: ${e.message}"; casting = null; applyOutput() }
        }
    }
}
