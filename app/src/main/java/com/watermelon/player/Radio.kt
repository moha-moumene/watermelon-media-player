package com.watermelon.player

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class RadioVariant(val url: String, val bitrate: Int, val codec: String) {
    val label get() = (if (bitrate > 0) "$bitrate kbps" else "auto") + (if (codec.isNotBlank()) " · $codec" else "")
}

/** One station; variants sorted by bitrate ascending. The default is the lightest decent stream (>= 48 kbps if any). */
data class RadioStation(val name: String, val variants: List<RadioVariant>) {
    val defaultIndex get() = variants.indexOfFirst { it.bitrate >= 48 }.takeIf { it >= 0 } ?: 0
}

object Radio {
    val countries: List<Pair<String, String>> by lazy {
        Locale.getISOCountries().map { it to Locale("", it).getDisplayCountry(Locale.ENGLISH) }.sortedBy { it.second }
    }
    fun countryName(cc: String) = Locale("", cc).getDisplayCountry(Locale.ENGLISH).ifEmpty { cc }

    private val hosts = listOf("de1.api.radio-browser.info", "all.api.radio-browser.info", "nl1.api.radio-browser.info", "at1.api.radio-browser.info")

    fun fetch(cc: String): List<RadioStation> {
        val path = "/json/stations/search?countrycode=${URLEncoder.encode(cc, "UTF-8")}&hidebroken=true&is_https=&order=clickcount&reverse=true&limit=600"
            .replace("&is_https=", "")
        var last: Exception? = null
        for (h in hosts) {
            try {
                val c = URL("https://$h$path").openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "WatermelonMediaPlayer/1.1")
                val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                return parse(text)
            } catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("no server")
    }

    fun flag(cc: String): String = if (cc.length == 2) String(Character.toChars(0x1F1E6 + (cc[0].uppercaseChar() - 'A'))) + String(Character.toChars(0x1F1E6 + (cc[1].uppercaseChar() - 'A'))) else "🌍"

    /** Quick-add groups for the country picker. */
    val groups: List<Pair<String, List<String>>> = listOf(
        "🇫🇷 France" to listOf("FR"),
        "🌍 North Africa" to listOf("DZ", "MA", "TN", "LY", "EG"),
        "🇪🇺 West Europe" to listOf("FR", "BE", "LU", "NL", "DE", "CH", "AT", "GB", "IE", "ES", "PT", "IT"),
        "🇺🇸 USA" to listOf("US"),
        "🌎 Americas" to listOf("US", "CA", "MX", "BR", "AR", "CO", "CL")
    )

    /** Merge station lists (one per country) so the same station name shows once with all its bitrates. */
    fun merge(lists: List<List<RadioStation>>): List<RadioStation> {
        val m = LinkedHashMap<String, MutableList<RadioVariant>>()
        for (l in lists) for (st in l) {
            val v = m.getOrPut(st.name) { ArrayList() }
            st.variants.forEach { x -> if (v.none { it.url == x.url }) v += x }
        }
        return m.map { (n, v) -> RadioStation(n, v.sortedBy { it.bitrate }) }
    }

    private fun parse(text: String): List<RadioStation> {
        val arr = JSONArray(text)
        val groups = LinkedHashMap<String, MutableList<RadioVariant>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optInt("hls") == 1) continue // HLS needs an extra decoder module; keep the app light
            // Strip bitrate/codec tags so "X (64k AAC)" and "X 128k MP3" group as one station with several bitrates.
            val name = o.optString("name").replace(Regex("(?i)[(\\[]?\\s*\\b\\d{2,3}\\s?k(bps)?\\b(\\s*(mp3|aac\\+?|ogg|opus|flac))?\\s*[)\\]]?"), " ")
                .replace(Regex("\\s+"), " ").trim().trimEnd('-', '–', ' ').ifEmpty { o.optString("name").trim() }
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }
            if (name.isEmpty() || !url.startsWith("http")) continue
            val list = groups.getOrPut(name) { ArrayList() }
            if (list.none { it.url == url }) list += RadioVariant(url, o.optInt("bitrate"), o.optString("codec").uppercase())
        }
        return groups.map { (n, v) -> RadioStation(n, v.sortedBy { it.bitrate }) }
    }
}
