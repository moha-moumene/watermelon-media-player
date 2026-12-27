package com.watermelon.desktop

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Library snapshot shared with the DLNA server. */
object Share {
    @Volatile var songs: List<Song> = emptyList()
    @Volatile var favs: Set<String> = emptySet()
}

private val MIMES = mapOf(
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/x-wav", "flac" to "audio/flac",
    "ogg" to "audio/ogg", "opus" to "audio/ogg", "aif" to "audio/aiff", "aiff" to "audio/aiff"
)
fun mimeOf(f: File) = MIMES[f.extension.lowercase()] ?: "audio/mpeg"

/** One small HTTP server: serves audio files (with Range) and the UPnP description/control URLs. */
object MediaServer {
    private var server: ServerSocket? = null
    private val items = ConcurrentHashMap<Int, File>()
    private val ids = ConcurrentHashMap<String, Int>()
    private val counter = AtomicInteger()
    val port get() = server?.localPort ?: 0

    @Synchronized fun start() {
        if (server != null) return
        val s = ServerSocket(0); server = s
        Thread {
            while (!s.isClosed) try { val c = s.accept(); Thread { serve(c) }.apply { isDaemon = true }.start() } catch (_: Exception) {}
        }.apply { isDaemon = true }.start()
    }

    @Synchronized fun stop() { runCatching { server?.close() }; server = null }

    fun idFor(f: File): Int = ids.getOrPut(f.path) { counter.incrementAndGet().also { items[it] = f } }
    fun songById(id: Int) = items[id]?.let { f -> Share.songs.firstOrNull { it.file == f } }
    fun urlFor(f: File): String { start(); return "http://${localIp()}:$port/t/${idFor(f)}.${f.extension.lowercase().ifEmpty { "mp3" }}" }

    fun localIp(): String {
        val addrs = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { if (it.name.startsWith("en")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
        return (addrs.firstOrNull { it is Inet4Address && it.isSiteLocalAddress } ?: addrs.firstOrNull { it is Inet4Address })?.hostAddress ?: "127.0.0.1"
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

            val id = Regex("/t/(\\d+)").find(path)?.groupValues?.get(1)?.toInt()
            val file = id?.let { items[it] }
            if (file == null || !file.isFile) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return }
            val total = file.length()
            var start = 0L; var end = total - 1
            var partial = false
            val m = headers["range"]?.let { Regex("bytes=(\\d*)-(\\d*)").find(it) }
            if (m != null && total > 0) {
                val a = m.groupValues[1]; val b = m.groupValues[2]
                if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1) }
                else if (b.isNotEmpty()) start = maxOf(0, total - b.toLong())
                partial = true
            }
            val sb = StringBuilder(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            sb.append("Content-Type: ${mimeOf(file)}\r\nAccept-Ranges: bytes\r\nConnection: close\r\n")
            sb.append("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
            sb.append("Content-Length: ${end - start + 1}\r\n")
            if (partial) sb.append("Content-Range: bytes $start-$end/$total\r\n")
            sb.append("\r\n")
            out.write(sb.toString().toByteArray())
            if (method == "HEAD") return
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                var left = end - start + 1
                val buf = ByteArray(32 * 1024)
                while (left > 0) { val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) break; out.write(buf, 0, n); left -= n }
            }
            out.flush()
        } catch (_: Exception) {}
    }
}

/** Minimal UPnP MediaServer:1 (SSDP + ContentDirectory + ConnectionManager) so TVs, speakers and other apps can browse and stream the library. */
object Upnp {
    @Volatile var enabled = false
    private var sock: MulticastSocket? = null
    private var uuid = ""
    private const val CD = "urn:schemas-upnp-org:service:ContentDirectory:1"
    private const val CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
    private const val DEV = "urn:schemas-upnp-org:device:MediaServer:1"
    private val group = InetAddress.getByName("239.255.255.250")
    private val os = "${System.getProperty("os.name")}/${System.getProperty("os.version")}"

    private fun targets() = listOf(
        "upnp:rootdevice" to "uuid:$uuid::upnp:rootdevice", "uuid:$uuid" to "uuid:$uuid",
        DEV to "uuid:$uuid::$DEV", CD to "uuid:$uuid::$CD", CM to "uuid:$uuid::$CM"
    )
    private fun location() = "http://${MediaServer.localIp()}:${MediaServer.port}/desc.xml"
    val friendlyName: String get() = "Watermelon (${runCatching { InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrDefault("Mac")})"

    /** Returns an error message, or null when SSDP discovery is up. */
    @Synchronized fun start(): String? {
        if (enabled) return null
        MediaServer.start()
        uuid = Settings.get("uuid").ifEmpty { UUID.randomUUID().toString().also { Settings.set("uuid", it) } }
        enabled = true
        return try {
            val s = MulticastSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(1900)) }
            val ni = runCatching { NetworkInterface.getByInetAddress(InetAddress.getByName(MediaServer.localIp())) }.getOrNull()
            if (ni != null) s.joinGroup(InetSocketAddress(group, 1900), ni) else @Suppress("DEPRECATION") s.joinGroup(group)
            sock = s
            Thread { listen(s) }.apply { isDaemon = true }.start()
            Thread { while (enabled && !s.isClosed) { notify("ssdp:alive"); try { Thread.sleep(600_000) } catch (_: InterruptedException) {} } }.apply { isDaemon = true }.start()
            null
        } catch (e: Exception) { "Sharing is on, but discovery could not start (${e.message}). Devices may not find this Mac automatically." }
    }

    @Synchronized fun stop() {
        if (!enabled) return
        notify("ssdp:byebye")
        enabled = false
        runCatching { sock?.close() }; sock = null
    }

    private fun notify(nts: String) {
        val s = sock ?: return
        for ((nt, usn) in targets()) {
            val msg = "NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: ${location()}\r\nNT: $nt\r\nNTS: $nts\r\n" +
                "SERVER: $os UPnP/1.0 Watermelon/1.0\r\nUSN: $usn\r\n\r\n"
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
                    "SERVER: $os UPnP/1.0 Watermelon/1.0\r\nST: $nt\r\nUSN: $usn\r\n\r\n"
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
            !isCd && action == "GetProtocolInfo" -> "<Source>http-get:*:audio/mpeg:*,http-get:*:audio/flac:*,http-get:*:audio/mp4:*,http-get:*:audio/ogg:*,http-get:*:audio/x-wav:*</Source><Sink></Sink>"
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
        val mime = mimeOf(s.file)
        val url = MediaServer.urlFor(s.file)
        val t = s.durationMs / 1000
        return "<item id=\"s:${MediaServer.idFor(s.file)}\" parentID=\"${esc(parent)}\" restricted=\"1\"><dc:title>${esc(s.title)}</dc:title>" +
            "<dc:creator>${esc(s.artist)}</dc:creator><upnp:artist>${esc(s.artist)}</upnp:artist><upnp:album>${esc(s.album)}</upnp:album>" +
            "<upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:$mime:*\" duration=\"%d:%02d:%02d\">${esc(url)}</res></item>".format(t / 3600, t / 60 % 60, t % 60)
    }

    private fun browse(id: String, flag: String, start: Int, count: Int): Triple<String, Int, Int> {
        val songs = Share.songs
        val favs = songs.filter { it.key in Share.favs }
        val folders = songs.groupBy { it.folder }.toList().sortedBy { it.first.substringAfterLast('/').lowercase() }
        fun pageOf(l: List<Song>, parent: String): Triple<String, Int, Int> = wrap(l.slice(page(l.size, start, count)).map { item(it, parent) }, l.size)
        if (flag == "BrowseMetadata") {
            val one = when {
                id == "0" -> container("0", "-1", friendlyName, 3)
                id == "songs" -> container("songs", "0", "All songs", songs.size)
                id == "favs" -> container("favs", "0", "Favourites", favs.size)
                id == "folders" -> container("folders", "0", "Folders", folders.size)
                id.startsWith("f:") -> folders.getOrNull(id.substring(2).toIntOrNull() ?: -1)?.let { container(id, "folders", it.first.substringAfterLast('/'), it.second.size) }
                id.startsWith("s:") -> id.substring(2).toIntOrNull()?.let { MediaServer.songById(it) }?.let { item(it, "songs") }
                else -> null
            }
            return wrap(listOfNotNull(one), if (one == null) 0 else 1)
        }
        return when {
            id == "songs" -> pageOf(songs, "songs")
            id == "favs" -> pageOf(favs, "favs")
            id.startsWith("f:") -> pageOf(folders.getOrNull(id.substring(2).toIntOrNull() ?: -1)?.second ?: emptyList(), id)
            else -> {
                val parts = when (id) {
                    "0" -> listOf(container("songs", "0", "All songs", songs.size), container("favs", "0", "Favourites", favs.size), container("folders", "0", "Folders", folders.size))
                    "folders" -> folders.mapIndexed { i, f -> container("f:$i", "folders", f.first.substringAfterLast('/'), f.second.size) }
                    else -> emptyList()
                }
                wrap(parts.slice(page(parts.size, start, count)), parts.size)
            }
        }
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
