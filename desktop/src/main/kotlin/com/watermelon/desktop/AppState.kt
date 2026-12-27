package com.watermelon.desktop

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class AppState(private val scope: CoroutineScope) {
    val engine = Engine()
    private val json = Json { ignoreUnknownKeys = true }

    var songs by mutableStateOf<List<Song>>(emptyList()); private set
    var scanning by mutableStateOf(false); private set
    var folders by mutableStateOf(
        Settings.list("folders").ifEmpty { listOf(File(System.getProperty("user.home"), "Music").path) }
    ); private set
    var favs by mutableStateOf(Settings.list("favs").toSet()); private set
    var radioFavs by mutableStateOf(
        runCatching { json.decodeFromString<List<Station>>(Settings.get("radioFavs", "[]")) }.getOrDefault(emptyList())
    ); private set
    var radioCountry by mutableStateOf(Settings.get("radioCountry", Radio.defaultCountry)); private set // "" = worldwide
    var favCountries by mutableStateOf(Settings.list("favCountries")); private set
    var sharing by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)

    init {
        rescan()
        if (Settings.bool("share")) applySharing(true)
    }

    fun rescan() {
        scope.launch {
            scanning = true
            val list = withContext(Dispatchers.IO) { Library.scan(folders.map(::File)) }
            songs = list; Share.songs = list; scanning = false
        }
    }

    fun addFolder(f: File) { if (f.path !in folders) { folders = folders + f.path; Settings.setList("folders", folders); rescan() } }
    fun removeFolder(p: String) { folders = folders - p; Settings.setList("folders", folders); rescan() }

    fun isFav(s: Song) = s.key in favs
    fun toggleFav(s: Song) {
        favs = if (isFav(s)) favs - s.key else favs + s.key
        Settings.setList("favs", favs); Share.favs = favs
    }
    val favSongs get() = songs.filter { it.key in favs }

    fun isRadioFav(s: Station) = radioFavs.any { it.stationuuid == s.stationuuid }
    fun toggleRadioFav(s: Station) {
        radioFavs = if (isRadioFav(s)) radioFavs.filterNot { it.stationuuid == s.stationuuid } else radioFavs + s
        Settings.set("radioFavs", json.encodeToString(radioFavs))
    }

    fun selectCountry(code: String) { radioCountry = code; Settings.set("radioCountry", code) }
    fun toggleFavCountry(code: String) {
        favCountries = if (code in favCountries) favCountries - code else favCountries + code
        Settings.setList("favCountries", favCountries)
    }

    fun playSongs(list: List<Song>, index: Int) = engine.play(list.map { it.toTrack() }, index)
    fun playStation(s: Station) = engine.play(listOf(s.toTrack()), 0)

    fun applySharing(on: Boolean) {
        Settings.set("share", on.toString())
        scope.launch(Dispatchers.IO) {
            if (on) {
                Share.songs = songs; Share.favs = favs
                Upnp.start()?.let { message = it }
            } else { Upnp.stop(); MediaServer.stop() }
            sharing = on
        }
    }
    fun shutdown() { engine.stop(); Upnp.stop() }
}
