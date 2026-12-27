package com.watermelon.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale

@Serializable
data class Station(
    val stationuuid: String = "", val name: String = "", val url_resolved: String = "", val url: String = "",
    val bitrate: Int = 0, val codec: String = "", val tags: String = ""
) {
    val streamUrl get() = url_resolved.ifBlank { url }
    val detail get() = listOfNotNull(bitrate.takeIf { it > 0 }?.let { "$it kbps" }, codec.takeIf { it.isNotBlank() }).joinToString(" · ")
    fun toTrack() = Track("radio:$stationuuid", name.trim(), detail.ifBlank { "Radio" }, streamUrl, 0, live = true)
}

@Serializable
data class Country(val name: String = "", val iso_3166_1: String = "", val stationcount: Int = 0) {
    val flag: String get() = if (iso_3166_1.length == 2) iso_3166_1.uppercase().map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("") else "🌍"
}

/** Station directory from the free community radio-browser.info service (same idea as the phone app's Radio tab). */
object Radio {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build()
    private val hosts = listOf("de1", "at1", "nl1").map { "https://$it.api.radio-browser.info" }
    val defaultCountry: String get() = Locale.getDefault().country.ifBlank { "US" }

    private fun get(path: String): String {
        var last: Exception? = null
        for (h in hosts) try {
            val req = HttpRequest.newBuilder(URI("$h$path")).timeout(Duration.ofSeconds(12))
                .header("User-Agent", "WatermelonMediaPlayer/1.0").build()
            val res = http.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() == 200) return res.body()
        } catch (e: Exception) { last = e }
        throw last ?: IllegalStateException("Radio directory unreachable")
    }

    @Volatile private var countryCache: List<Country>? = null
    suspend fun countries(): List<Country> = countryCache ?: withContext(Dispatchers.IO) {
        json.decodeFromString<List<Country>>(get("/json/countries?order=name&hidebroken=true"))
            .filter { it.iso_3166_1.length == 2 && it.stationcount > 0 }.sortedBy { it.name.lowercase() }
            .also { countryCache = it }
    }

    /** [countryCode] is an ISO 3166-1 code like "US", or empty for stations from every country. */
    suspend fun search(query: String, countryCode: String): List<Station> = withContext(Dispatchers.IO) {
        val params = buildString {
            append("hidebroken=true&order=votes&reverse=true&limit=100")
            if (countryCode.isNotBlank()) append("&countrycode=").append(countryCode)
            if (query.isNotBlank()) append("&name=").append(URLEncoder.encode(query.trim(), "UTF-8"))
        }
        json.decodeFromString<List<Station>>(get("/json/stations/search?$params")).filter { it.streamUrl.isNotBlank() }
    }
}
