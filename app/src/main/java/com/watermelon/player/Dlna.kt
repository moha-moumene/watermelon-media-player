package com.watermelon.player

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory

data class Renderer(val name: String, val controlUrl: String, val serviceType: String)

object Dlna {
    suspend fun discover(ctx: Context): List<Renderer> = withContext(Dispatchers.IO) {
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("wm-ssdp").apply { setReferenceCounted(false); acquire() }
        val locations = LinkedHashSet<String>()
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 1000
                val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
                    "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n").toByteArray()
                val group = InetAddress.getByName("239.255.255.250")
                repeat(2) { s.send(DatagramPacket(msg, msg.size, group, 1900)) }
                val end = System.currentTimeMillis() + 4000
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size); s.receive(p)
                        String(p.data, 0, p.length).lineSequence()
                            .firstOrNull { it.startsWith("location:", true) }?.substring(9)?.trim()?.let { locations += it }
                    } catch (_: SocketTimeoutException) {}
                }
            }
        } catch (_: Exception) {} finally { lock.release() }
        locations.mapNotNull { runCatching { describe(it) }.getOrNull() }.distinctBy { it.controlUrl }
    }

    private fun describe(location: String): Renderer? {
        val xml = URL(location).openConnection().apply { connectTimeout = 3000; readTimeout = 3000 }.getInputStream().use { it.readBytes() }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.inputStream())
        val name = doc.getElementsByTagName("friendlyName").item(0)?.textContent ?: "Renderer"
        val svcs = doc.getElementsByTagName("service")
        for (i in 0 until svcs.length) {
            val n = svcs.item(i).childNodes
            var type = ""; var ctl = ""
            for (j in 0 until n.length) when (n.item(j).nodeName) { "serviceType" -> type = n.item(j).textContent.trim(); "controlURL" -> ctl = n.item(j).textContent.trim() }
            if (type.contains("AVTransport")) return Renderer(name, URL(URL(location), ctl).toString(), type)
        }
        return null
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun soap(r: Renderer, action: String, args: String) {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$action xmlns:u=\"${r.serviceType}\">$args</u:$action></s:Body></s:Envelope>"
        val c = URL(r.controlUrl).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 4000; c.readTimeout = 6000
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        c.setRequestProperty("SOAPACTION", "\"${r.serviceType}#$action\"")
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        if (code >= 300) throw IllegalStateException("Renderer answered HTTP $code")
        c.disconnect()
    }

    suspend fun cast(r: Renderer, url: String, title: String, artist: String, mime: String, cls: String = "object.item.audioItem.musicTrack") = withContext(Dispatchers.IO) {
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>${esc(title)}</dc:title>" +
            "<upnp:artist>${esc(artist)}</upnp:artist><upnp:class>$cls</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:*\">${esc(url)}</res></item></DIDL-Lite>"
        runCatching { soap(r, "Stop", "<InstanceID>0</InstanceID>") }
        soap(r, "SetAVTransportURI", "<InstanceID>0</InstanceID><CurrentURI>${esc(url)}</CurrentURI><CurrentURIMetaData>${esc(didl)}</CurrentURIMetaData>")
        soap(r, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
    }
    suspend fun play(r: Renderer) = withContext(Dispatchers.IO) { soap(r, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>") }
    suspend fun pause(r: Renderer) = withContext(Dispatchers.IO) { soap(r, "Pause", "<InstanceID>0</InstanceID>") }
    suspend fun seek(r: Renderer, ms: Long) = withContext(Dispatchers.IO) {
        val t = ms / 1000
        runCatching { soap(r, "Seek", "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>%d:%02d:%02d</Target>".format(t / 3600, t / 60 % 60, t % 60)) }
        Unit
    }
    suspend fun stop(r: Renderer) = withContext(Dispatchers.IO) { runCatching { soap(r, "Stop", "<InstanceID>0</InstanceID>") }; Unit }
}
