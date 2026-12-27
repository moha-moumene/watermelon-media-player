package com.watermelon.player

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.webkit.MimeTypeMap
import java.io.OutputStream
import java.net.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Library snapshot shared with the DLNA server (the service may run without the UI). */
object Share {
    @Volatile var songs: List<Song> = emptyList()
    @Volatile var favs: Set<String> = emptySet()
    @Volatile var videos: List<Song> = emptyList()
    @Volatile var radio: List<Pair<String, String>> = emptyList() // favourite stations: name, stream URL
    @Volatile var onStopRadio: (() -> Unit)? = null
    /** Sharing was stopped (button, notification or timeout); the argument is true when the timeout ran out. */
    @Volatile var onStopped: ((Boolean) -> Unit)? = null
    fun ensure(ctx: Context) {
        if (radio.isEmpty()) radio = ctx.getSharedPreferences("wm", Context.MODE_PRIVATE).getString("radioFavUrls", "")!!
            .lineSequence().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toList()
        videos = try { Library.scanVideos(ctx) } catch (_: Exception) { emptyList() }
        if (songs.isEmpty()) songs = try { Library.scan(ctx) } catch (_: Exception) { emptyList() }
    }
}

/** One small HTTP server: serves audio (with Range) for casting and for the UPnP MediaServer, plus UPnP description/control. */
object MediaServer {
    private var server: ServerSocket? = null
    private val items = ConcurrentHashMap<Int, Pair<Uri, String>>()
    private val ids = ConcurrentHashMap<String, Int>()
    private val counter = AtomicInteger()
    lateinit var app: Context
    val port get() = server?.localPort ?: 0

    private val clients = java.util.Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    @Synchronized fun start(ctx: Context) {
        app = ctx.applicationContext
        if (server != null) return
        val s = ServerSocket(0)
        server = s
        Thread {
            while (!s.isClosed) try { val c = s.accept(); clients += c; Thread { try { serve(c) } finally { clients -= c } }.start() } catch (_: Exception) {}
        }.start()
    }

    /** Stop listening and cut every open stream (live, radio, files) at once. */
    @Synchronized fun shutdown() {
        runCatching { server?.close() }; server = null
        clients.toList().forEach { runCatching { it.close() } }
        clients.clear()
    }

    fun urlFor(ctx: Context, uri: Uri, mime: String, ext: String): String {
        start(ctx)
        val id = ids.getOrPut(uri.toString()) { counter.incrementAndGet().also { items[it] = uri to mime } }
        return "http://${localIp()}:$port/t/$id.$ext"
    }

    private val radios = ConcurrentHashMap<Int, String>()
    private val radioIds = ConcurrentHashMap<String, Int>()
    /** Radio streams are relayed through the phone: renderers often cannot do HTTPS, redirects or ICY metadata. */
    fun urlForRadio(ctx: Context, url: String, codec: String = ""): String {
        start(ctx)
        val id = radioIds.getOrPut(url) { counter.incrementAndGet().also { radios[it] = url } }
        val c = codec.lowercase().ifEmpty { url.substringBefore('?').substringAfterLast('.', "").lowercase() }
        val ext = when { c.contains("aac") -> "aac"; c.contains("ogg") || c.contains("opus") -> "ogg"; else -> "mp3" }
        return "http://${localIp()}:$port/r/$id.$ext"
    }

    fun localIp(): String {
        val addrs = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
        return (addrs.firstOrNull { it is Inet4Address && it.isSiteLocalAddress } ?: addrs.firstOrNull { it is Inet4Address })?.hostAddress ?: "127.0.0.1"
    }

    private val relaySockets = java.util.Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    val activeRelays get() = relaySockets.size
    /** Called when the last/first radio relay starts or ends so the UI can show a persistent "radio is streaming" notification. */
    fun stopAllRelays() { relaySockets.toList().forEach { runCatching { it.close() } } }
    private fun relayChanged() {
        val a = if (::app.isInitialized) app else return
        if (relaySockets.isNotEmpty()) runCatching {
            androidx.core.content.ContextCompat.startForegroundService(a, Intent(a, RadioRelayService::class.java).putExtra("n", relaySockets.size))
        } else runCatching { a.stopService(Intent(a, RadioRelayService::class.java)) }
    }

    private fun relay(src: String, method: String, out: OutputStream) {
        // Follow redirects by hand (http <-> https); exactly one connection to the station per client.
        var u = src; var c: HttpURLConnection? = null
        for (hop in 0 until 6) {
            val cn = (URL(u).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 20000; instanceFollowRedirects = false
                setRequestProperty("User-Agent", "WatermelonPlayer/1.0"); setRequestProperty("Accept", "*/*")
            }
            val code = try { cn.responseCode } catch (e: Exception) { cn.disconnect(); throw e }
            val loc = cn.getHeaderField("Location")
            if (code in 300..399 && loc != null) { u = URL(URL(u), loc).toString(); cn.disconnect(); continue }
            c = cn; break
        }
        val cn = c
        if (cn == null || cn.responseCode >= 300) {
            cn?.disconnect()
            out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return
        }
        val type = cn.contentType?.substringBefore(';')?.trim()?.takeIf { it.startsWith("audio/") || it.contains("ogg") } ?: "audio/mpeg"
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nConnection: close\r\nCache-Control: no-cache\r\nicy-name: radio\r\n" +
            "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n\r\n").toByteArray())
        out.flush()
        if (method == "HEAD") { cn.disconnect(); return }
        try {
            cn.inputStream.use { ins -> val buf = ByteArray(16 * 1024); while (true) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n); out.flush() } }
        } finally { cn.disconnect() }
    }

    private fun serve(sock: Socket) = sock.use {
        try {
            sock.soTimeout = 30000
            val inp = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val req = inp.readLine() ?: return
            val parts = req.split(' ')
            val method = parts[0]; val path = parts.getOrElse(1) { "/" }.substringBefore('?')
            val headers = HashMap<String, String>()
            while (true) {
                val l = inp.readLine() ?: break
                if (l.isEmpty()) break
                val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
            }
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (len > 0) {
                val buf = CharArray(len); var n = 0
                while (n < len) { val r = inp.read(buf, n, len - n); if (r < 0) break; n += r }
                String(String(buf, 0, n).toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            } else ""
            val out = sock.getOutputStream()
            if (Upnp.handle(method, path, headers, body, out)) { out.flush(); return }

            if (path == "/live.aac") { if (method == "HEAD") { out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/aac\r\nConnection: close\r\n\r\n".toByteArray()) } else Live.serve(out); return }
            Regex("/r/(\\d+)").find(path)?.groupValues?.get(1)?.toInt()?.let { rid ->
                val src = radios[rid]
                if (src == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
                if (method == "HEAD") { relay(src, method, out); return }
                relaySockets += sock; relayChanged()
                try { relay(src, method, out) } finally { relaySockets -= sock; relayChanged() }
                return
            }
            val id = Regex("/t/(\\d+)").find(path)?.groupValues?.get(1)?.toInt()
            val item = id?.let { items[it] }
            if (item == null) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            val total = app.contentResolver.openAssetFileDescriptor(item.first, "r")?.use { it.length } ?: -1L
            var start = 0L; var end = total - 1
            var partial = false
            val range = headers["range"]
            if (range != null && total > 0) {
                val m = Regex("bytes=(\\d*)-(\\d*)").find(range)
                if (m != null) {
                    val a = m.groupValues[1]; val b = m.groupValues[2]
                    if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1) }
                    else if (b.isNotEmpty()) start = maxOf(0, total - b.toLong())
                    partial = true
                }
            }
            val sb = StringBuilder(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            sb.append("Content-Type: ${item.second}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
            sb.append("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
            if (total > 0) {
                sb.append("Content-Length: ${end - start + 1}\r\n")
                if (partial) sb.append("Content-Range: bytes $start-$end/$total\r\n")
            }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray())
            if (method == "HEAD") return
            app.contentResolver.openInputStream(item.first)?.use { ins ->
                var skip = start; while (skip > 0) { val s = ins.skip(skip); if (s <= 0) break; skip -= s }
                var left = if (total > 0) end - start + 1 else Long.MAX_VALUE
                val buf = ByteArray(32 * 1024)
                while (left > 0) { val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; out.write(buf, 0, n); left -= n }
            }
            out.flush()
        } catch (_: Exception) {}
    }
}

/** Minimal UPnP MediaServer:1 (SSDP + ContentDirectory + ConnectionManager) so other devices can browse and stream the library. */
object Upnp {
    @Volatile var enabled = false
    private var sock: MulticastSocket? = null
    private var mcLock: WifiManager.MulticastLock? = null
    private var uuid = ""
    private const val CD = "urn:schemas-upnp-org:service:ContentDirectory:1"
    private const val CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
    private const val DEV = "urn:schemas-upnp-org:device:MediaServer:1"
    private val group = InetAddress.getByName("239.255.255.250")

    private fun targets() = listOf(
        "upnp:rootdevice" to "uuid:$uuid::upnp:rootdevice", "uuid:$uuid" to "uuid:$uuid",
        DEV to "uuid:$uuid::$DEV", CD to "uuid:$uuid::$CD", CM to "uuid:$uuid::$CM"
    )
    private fun location() = "http://${MediaServer.localIp()}:${MediaServer.port}/desc.xml"
    const val friendlyName = "Watermelon station"
    /** Shown in Settings: running state, address and any problem. */
    var status by androidx.compose.runtime.mutableStateOf("Off")
    private var wifiLock: WifiManager.WifiLock? = null

    @Synchronized fun start(ctx: Context) {
        if (enabled) return
        val app = ctx.applicationContext
        MediaServer.start(app)
        val prefs = app.getSharedPreferences("wm", Context.MODE_PRIVATE)
        uuid = prefs.getString("uuid", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("uuid", it).apply() }
        enabled = true
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        mcLock = wifi.createMulticastLock("wm-upnp").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wm-upnp").apply { setReferenceCounted(false); acquire() }
        val addr = "${MediaServer.localIp()}:${MediaServer.port}"
        status = "Running at $addr"
        try {
            val s = MulticastSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(1900)); timeToLive = 4 }
            val ni = runCatching { NetworkInterface.getByInetAddress(InetAddress.getByName(MediaServer.localIp())) }.getOrNull()
            if (ni != null) { runCatching { s.networkInterface = ni }; s.joinGroup(InetSocketAddress(group, 1900), ni) } else @Suppress("DEPRECATION") s.joinGroup(group)
            sock = s
            Thread { listen(s) }.start()
            Thread {
                var n = 0
                while (enabled && !s.isClosed) {
                    notify("ssdp:alive")
                    try { Thread.sleep(if (n++ < 3) 1500L else 300_000L) } catch (_: InterruptedException) {}
                }
            }.start()
        } catch (e: Exception) {
            status = "Running at $addr, but not announced (${e.message ?: "multicast port 1900 unavailable"}). Add it by IP in other apps"
        }
    }

    /** Sharing off: unannounce, stop the server and cut every client that is still streaming. */
    fun shutdownAll() { stop(); MediaServer.shutdown() }

    @Synchronized fun stop() {
        if (!enabled) return
        notify("ssdp:byebye")
        enabled = false
        runCatching { sock?.close() }; sock = null
        runCatching { mcLock?.release() }; runCatching { wifiLock?.release() }
        status = "Off"
    }

    private fun notify(nts: String) {
        val s = sock ?: return
        for ((nt, usn) in targets()) {
            val msg = "NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: ${location()}\r\nNT: $nt\r\nNTS: $nts\r\n" +
                "SERVER: Android/${Build.VERSION.RELEASE} UPnP/1.0 Watermelon/1.0\r\nUSN: $usn\r\n\r\n"
            runCatching { s.send(DatagramPacket(msg.toByteArray(), msg.length, group, 1900)) }
        }
    }

    private fun listen(s: MulticastSocket) {
        val buf = ByteArray(2048)
        while (!s.isClosed) try {
            val p = DatagramPacket(buf, buf.size); s.receive(p)
            val txt = String(p.data, 0, p.length)
            if (!txt.startsWith("M-SEARCH")) continue
            val st = txt.lineSequence().firstOrNull { it.startsWith("ST:", true) }?.substring(3)?.trim() ?: continue
            for ((nt, usn) in targets()) if (st == "ssdp:all" || st == nt) {
                val msg = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: ${location()}\r\n" +
                    "SERVER: Android/${Build.VERSION.RELEASE} UPnP/1.0 Watermelon/1.0\r\nST: $nt\r\nUSN: $usn\r\n\r\n"
                s.send(DatagramPacket(msg.toByteArray(), msg.length, p.address, p.port))
            }
        } catch (_: Exception) { if (s.isClosed) break }
    }

    // ---------- HTTP side
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun reply(out: OutputStream, type: String, body: String, status: String = "200 OK") {
        val b = body.toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nConnection: close\r\nEXT:\r\n\r\n").toByteArray())
        out.write(b)
    }
    private fun xml(out: OutputStream, body: String) = reply(out, "text/xml; charset=\"utf-8\"", body)

    fun handle(method: String, path: String, h: Map<String, String>, body: String, out: OutputStream): Boolean {
        val upnpPath = path in setOf("/desc.xml", "/cd.xml", "/cm.xml", "/cd/ctl", "/cm/ctl", "/cd/evt", "/cm/evt")
        if (!upnpPath) return false
        if (!enabled) { reply(out, "text/plain", "sharing is off", "404 Not Found"); return true }
        when (path) {
            "/desc.xml" -> xml(out, description())
            "/cd.xml" -> xml(out, CD_SCPD)
            "/cm.xml" -> xml(out, CM_SCPD)
            "/cd/ctl" -> control(out, h["soapaction"], body, true)
            "/cm/ctl" -> control(out, h["soapaction"], body, false)
            else -> out.write("HTTP/1.1 200 OK\r\nSID: uuid:${UUID.randomUUID()}\r\nTIMEOUT: Second-1800\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        }
        return true
    }

    private fun description() = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion>
<device><deviceType>$DEV</deviceType><friendlyName>${esc(friendlyName)}</friendlyName><manufacturer>Watermelon</manufacturer>
<modelName>Watermelon Media Player</modelName><modelNumber>1</modelNumber><UDN>uuid:$uuid</UDN><serviceList>
<service><serviceType>$CD</serviceType><serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId><SCPDURL>/cd.xml</SCPDURL><controlURL>/cd/ctl</controlURL><eventSubURL>/cd/evt</eventSubURL></service>
<service><serviceType>$CM</serviceType><serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId><SCPDURL>/cm.xml</SCPDURL><controlURL>/cm/ctl</controlURL><eventSubURL>/cm/evt</eventSubURL></service>
</serviceList></device></root>"""

    private fun arg(body: String, name: String) =
        Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
            ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&amp;", "&") ?: ""

    private fun control(out: OutputStream, soapAction: String?, body: String, isCd: Boolean) {
        val action = soapAction?.substringAfter('#')?.trim('"', ' ') ?: ""
        val svc = if (isCd) CD else CM
        val inner = when {
            isCd && action == "Browse" -> {
                val (didl, n, total) = browse(arg(body, "ObjectID"), arg(body, "BrowseFlag"), arg(body, "StartingIndex").toIntOrNull() ?: 0, arg(body, "RequestedCount").toIntOrNull() ?: 0)
                "<Result>${esc(didl)}</Result><NumberReturned>$n</NumberReturned><TotalMatches>$total</TotalMatches><UpdateID>1</UpdateID>"
            }
            isCd && action == "GetSystemUpdateID" -> "<Id>1</Id>"
            isCd && action == "GetSearchCapabilities" -> "<SearchCaps></SearchCaps>"
            isCd && action == "GetSortCapabilities" -> "<SortCaps></SortCaps>"
            !isCd && action == "GetProtocolInfo" -> "<Source>http-get:*:audio/mpeg:*,http-get:*:audio/flac:*,http-get:*:audio/mp4:*,http-get:*:audio/ogg:*,http-get:*:audio/x-wav:*,http-get:*:video/mp4:*,http-get:*:video/x-matroska:*,http-get:*:video/webm:*,http-get:*:video/3gpp:*</Source><Sink></Sink>"
            !isCd && action == "GetCurrentConnectionIDs" -> "<ConnectionIDs>0</ConnectionIDs>"
            else -> { reply(out, "text/xml; charset=\"utf-8\"", fault(), "500 Internal Server Error"); return }
        }
        xml(out, "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:${action}Response xmlns:u=\"$svc\">$inner</u:${action}Response></s:Body></s:Envelope>")
    }
    private fun fault() = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>401</errorCode><errorDescription>Invalid Action</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"

    // ---------- ContentDirectory
    private const val NS = "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\""

    private fun container(id: String, parent: String, title: String, n: Int) =
        "<container id=\"${esc(id)}\" parentID=\"${esc(parent)}\" restricted=\"1\" searchable=\"0\" childCount=\"$n\"><dc:title>${esc(title)}</dc:title><upnp:class>object.container</upnp:class></container>"

    private fun item(s: Song, parent: String): String {
        val app = MediaServer.app
        val ext = s.path?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.length in 2..5 }
        val mime = app.contentResolver.getType(s.uri)?.takeIf { it.startsWith("audio") }
            ?: ext?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) } ?: "audio/mpeg"
        val url = MediaServer.urlFor(app, s.uri, mime, ext ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "mp3")
        val t = s.durationMs / 1000
        return "<item id=\"s:${esc(s.uri.lastPathSegment ?: "")}\" parentID=\"${esc(parent)}\" restricted=\"1\"><dc:title>${esc(s.title)}</dc:title>" +
            "<dc:creator>${esc(s.artist)}</dc:creator><upnp:artist>${esc(s.artist)}</upnp:artist><upnp:album>${esc(s.album)}</upnp:album>" +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:$mime:*\" duration=\"%d:%02d:%02d\">${esc(url)}</res></item>".format(t / 3600, t / 60 % 60, t % 60)
    }

    private fun videoItem(s: Song, parent: String): String {
        val app = MediaServer.app
        val ext = s.path?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.length in 2..5 } ?: "mp4"
        val mime = app.contentResolver.getType(s.uri)?.takeIf { it.startsWith("video") }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
        val url = MediaServer.urlFor(app, s.uri, mime, ext)
        val t = s.durationMs / 1000
        return "<item id=\"v:${esc(s.uri.lastPathSegment ?: "")}\" parentID=\"${esc(parent)}\" restricted=\"1\"><dc:title>${esc(s.title)}</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class><res protocolInfo=\"http-get:*:$mime:DLNA.ORG_OP=01;DLNA.ORG_CI=0\" duration=\"%d:%02d:%02d\">${esc(url)}</res></item>".format(t / 3600, t / 60 % 60, t % 60)
    }

    private fun liveItem(): String {
        val url = "http://${MediaServer.localIp()}:${MediaServer.port}/live.aac"
        return "<item id=\"live\" parentID=\"0\" restricted=\"1\"><dc:title>▶ Now playing (live)</dc:title><upnp:class>object.item.audioItem.audioBroadcast</upnp:class>" +
            "<res protocolInfo=\"http-get:*:audio/aac:DLNA.ORG_PN=AAC_ADTS;DLNA.ORG_OP=00\">${esc(url)}</res></item>"
    }

    private fun radioItem(i: Int, parent: String): String {
        val (name, url) = Share.radio[i]; val u = MediaServer.urlForRadio(MediaServer.app, url)
        return "<item id=\"r:$i\" parentID=\"$parent\" restricted=\"1\"><dc:title>${esc(name)}</dc:title><upnp:class>object.item.audioItem.audioBroadcast</upnp:class>" +
            "<res protocolInfo=\"http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\">${esc(u)}</res></item>"
    }

    private fun browse(id: String, flag: String, start: Int, count: Int): Triple<String, Int, Int> {
        val app = MediaServer.app; Share.ensure(app)
        val songs = Share.songs
        val videos = Share.videos
        val favs = songs.filter { it.key in Share.favs }
        val folders = songs.filter { it.path != null }.groupBy { it.path!!.substringBeforeLast('/') }.toList()
            .sortedBy { it.first.substringAfterLast('/').lowercase() }
        val parts: List<String>
        if (flag == "BrowseMetadata") {
            val one = when {
                id == "0" -> container("0", "-1", friendlyName, if (videos.isEmpty()) 5 else 6)
                id == "live" -> liveItem()
                id == "radio" -> container("radio", "0", "Radio (favourites)", Share.radio.size)
                id.startsWith("r:") -> id.substring(2).toIntOrNull()?.takeIf { it in Share.radio.indices }?.let { radioItem(it, "radio") }
                id == "videos" -> container("videos", "0", "Videos", videos.size)
                id.startsWith("v:") -> videos.firstOrNull { it.uri.lastPathSegment == id.substring(2) }?.let { videoItem(it, "videos") }
                id == "songs" -> container("songs", "0", "All songs", songs.size)
                id == "favs" -> container("favs", "0", "Favourites", favs.size)
                id == "folders" -> container("folders", "0", "Folders", folders.size)
                id.startsWith("f:") -> folders.getOrNull(id.substring(2).toIntOrNull() ?: -1)?.let { container(id, "folders", it.first.substringAfterLast('/'), it.second.size) }
                id.startsWith("s:") -> songs.firstOrNull { it.uri.lastPathSegment == id.substring(2) }?.let { item(it, "songs") }
                else -> null
            }
            parts = listOfNotNull(one)
        } else {
            parts = when {
                id == "0" -> listOf(liveItem(), container("songs", "0", "All songs", songs.size), container("favs", "0", "Favourites", favs.size), container("folders", "0", "Folders", folders.size), container("radio", "0", "Radio (favourites)", Share.radio.size)) + (if (videos.isEmpty()) emptyList() else listOf(container("videos", "0", "Videos", videos.size)))
                id == "videos" -> videos.let { l -> l.slice(page(l.size, start, count)).map { videoItem(it, "videos") } }.also { return wrap(it, videos.size) }
                id == "radio" -> Share.radio.indices.map { radioItem(it, "radio") }
                id == "songs" -> songs.map { it }.let { l -> l.slice(page(l.size, start, count)).map { item(it, "songs") } }.also { return wrap(it, songs.size) }
                id == "favs" -> favs.let { l -> l.slice(page(l.size, start, count)).map { item(it, "favs") } }.also { return wrap(it, favs.size) }
                id == "folders" -> folders.mapIndexed { i, f -> container("f:$i", "folders", f.first.substringAfterLast('/'), f.second.size) }
                id.startsWith("f:") -> folders.getOrNull(id.substring(2).toIntOrNull() ?: -1)?.second?.let { l -> l.slice(page(l.size, start, count)).map { item(it, id) } }
                    ?.also { return wrap(it, folders[id.substring(2).toInt()].second.size) } ?: emptyList()
                else -> emptyList()
            }
        }
        val total = parts.size
        val sel = parts.slice(page(total, start, count))
        return wrap(sel, total)
    }
    private fun page(total: Int, start: Int, count: Int): IntRange {
        val s = start.coerceIn(0, total); val e = if (count <= 0) total else minOf(total, s + count)
        return s until e
    }
    private fun wrap(parts: List<String>, total: Int) = Triple("<DIDL-Lite $NS>${parts.joinToString("")}</DIDL-Lite>", parts.size, total)

    private const val CD_SCPD = """<?xml version="1.0"?><scpd xmlns="urn:schemas-upnp-org:service-1-0"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>
<action><name>Browse</name><argumentList>
<argument><name>ObjectID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_ObjectID</relatedStateVariable></argument>
<argument><name>BrowseFlag</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_BrowseFlag</relatedStateVariable></argument>
<argument><name>Filter</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Filter</relatedStateVariable></argument>
<argument><name>StartingIndex</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Index</relatedStateVariable></argument>
<argument><name>RequestedCount</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Count</relatedStateVariable></argument>
<argument><name>SortCriteria</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SortCriteria</relatedStateVariable></argument>
<argument><name>Result</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Result</relatedStateVariable></argument>
<argument><name>NumberReturned</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Count</relatedStateVariable></argument>
<argument><name>TotalMatches</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Count</relatedStateVariable></argument>
<argument><name>UpdateID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_UpdateID</relatedStateVariable></argument></argumentList></action>
<action><name>GetSearchCapabilities</name><argumentList><argument><name>SearchCaps</name><direction>out</direction><relatedStateVariable>SearchCapabilities</relatedStateVariable></argument></argumentList></action>
<action><name>GetSortCapabilities</name><argumentList><argument><name>SortCaps</name><direction>out</direction><relatedStateVariable>SortCapabilities</relatedStateVariable></argument></argumentList></action>
<action><name>GetSystemUpdateID</name><argumentList><argument><name>Id</name><direction>out</direction><relatedStateVariable>SystemUpdateID</relatedStateVariable></argument></argumentList></action>
</actionList><serviceStateTable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_ObjectID</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_Result</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_BrowseFlag</name><dataType>string</dataType><allowedValueList><allowedValue>BrowseMetadata</allowedValue><allowedValue>BrowseDirectChildren</allowedValue></allowedValueList></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_Filter</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_SortCriteria</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_Index</name><dataType>ui4</dataType></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_Count</name><dataType>ui4</dataType></stateVariable>
<stateVariable sendEvents="no"><name>A_ARG_TYPE_UpdateID</name><dataType>ui4</dataType></stateVariable>
<stateVariable sendEvents="no"><name>SearchCapabilities</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="no"><name>SortCapabilities</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="yes"><name>SystemUpdateID</name><dataType>ui4</dataType></stateVariable>
</serviceStateTable></scpd>"""

    private const val CM_SCPD = """<?xml version="1.0"?><scpd xmlns="urn:schemas-upnp-org:service-1-0"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>
<action><name>GetProtocolInfo</name><argumentList>
<argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>
<argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument></argumentList></action>
<action><name>GetCurrentConnectionIDs</name><argumentList><argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>CurrentConnectionIDs</relatedStateVariable></argument></argumentList></action>
</actionList><serviceStateTable>
<stateVariable sendEvents="yes"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="yes"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>
<stateVariable sendEvents="yes"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>
</serviceStateTable></scpd>"""
}
