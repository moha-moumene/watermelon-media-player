package com.watermelon.player

import android.content.Context
import android.media.AudioFormat as AF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * "Now playing (live)": whatever the phone plays (songs or radio) is tapped as PCM, encoded on the fly to one continuous
 * AAC (ADTS) stream and sent to every client connected to /live.aac. It only runs while somebody is listening.
 */
@OptIn(UnstableApi::class)
object Live {
    private class Chunk(val rate: Int, val ch: Int, val pcm: ByteArray)
    private val inbox = LinkedBlockingQueue<Chunk>(300)
    private val clients = CopyOnWriteArrayList<LinkedBlockingQueue<ByteArray>>()
    @Volatile private var running = false
    @Volatile var listeners = 0; private set

    /** Audio processor placed in ExoPlayer's sink: copies PCM to the encoder and passes it on untouched. */
    class Tap : BaseAudioProcessor() {
        private var rate = 44100; private var ch = 2; private var ok = false
        override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            rate = f.sampleRate; ch = f.channelCount; ok = f.encoding == androidx.media3.common.C.ENCODING_PCM_16BIT && ch in 1..2
            return f
        }
        override fun queueInput(input: ByteBuffer) {
            val n = input.remaining()
            if (n == 0) return
            if (ok && running) {
                val copy = ByteArray(n); input.duplicate().get(copy)
                if (!inbox.offer(Chunk(rate, ch, copy))) { inbox.poll(); inbox.offer(Chunk(rate, ch, copy)) }
            }
            replaceOutputBuffer(n).put(input).flip()
        }
    }
    val tap = Tap()

    fun renderersFactory(c: Context) = object : DefaultRenderersFactory(c) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(tap)).build()
    }

    /** Serves one HTTP client until it disconnects. */
    fun serve(out: OutputStream) {
        val q = LinkedBlockingQueue<ByteArray>(400)
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/aac\r\nConnection: close\r\nCache-Control: no-cache\r\nicy-name: Watermelon station\r\n" +
            "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_PN=AAC_ADTS;DLNA.ORG_OP=00;DLNA.ORG_CI=0\r\n\r\n").toByteArray())
        out.flush()
        clients += q; listeners = clients.size; ensureRunning()
        try {
            while (true) {
                val b = q.poll(5, TimeUnit.SECONDS) ?: continue
                out.write(b); out.flush()
            }
        } finally { clients -= q; listeners = clients.size }
    }

    @Synchronized private fun ensureRunning() {
        if (running) return
        running = true; inbox.clear()
        Thread { pump() }.apply { name = "wm-live"; start() }
    }

    private val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000)

    private fun pump() {
        var codec: MediaCodec? = null; var rate = 0; var ch = 0
        val info = MediaCodec.BufferInfo()
        var ptsUs = 0L
        try {
            while (clients.isNotEmpty()) {
                var c = inbox.poll(60, TimeUnit.MILLISECONDS)
                if (c == null) { // paused or between tracks: keep the stream alive with silence
                    val r = if (rate > 0) rate else 44100; val k = if (ch > 0) ch else 2
                    c = Chunk(r, k, ByteArray(r * k * 2 / 20))
                }
                if (c.rate !in rates || codec == null || c.rate != rate || c.ch != ch) {
                    if (c.rate !in rates) continue
                    runCatching { codec?.stop(); codec?.release() }
                    val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, c.rate, c.ch).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                        setInteger(MediaFormat.KEY_BIT_RATE, 128_000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
                    }
                    codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { it.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start() }
                    rate = c.rate; ch = c.ch
                }
                val cd = codec!!
                var off = 0
                while (off < c.pcm.size) {
                    val ii = cd.dequeueInputBuffer(20_000)
                    if (ii >= 0) {
                        val ib = cd.getInputBuffer(ii)!!; ib.clear()
                        val n = minOf(ib.capacity(), c.pcm.size - off)
                        ib.put(c.pcm, off, n); off += n
                        cd.queueInputBuffer(ii, 0, n, ptsUs, 0)
                        ptsUs += n * 1_000_000L / (rate * ch * 2)
                    }
                    drain(cd, info, rate, ch)
                }
                drain(cd, info, rate, ch)
            }
        } catch (_: Exception) {
        } finally {
            running = false
            runCatching { codec?.stop(); codec?.release() }
            inbox.clear()
        }
    }

    private fun drain(cd: MediaCodec, info: MediaCodec.BufferInfo, rate: Int, ch: Int) {
        while (true) {
            val oi = cd.dequeueOutputBuffer(info, 0)
            if (oi < 0) return
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val ob = cd.getOutputBuffer(oi)!!; ob.position(info.offset); ob.limit(info.offset + info.size)
                val frame = ByteArray(info.size + 7); ob.get(frame, 7, info.size)
                adts(frame, rate, ch)
                for (q in clients) if (!q.offer(frame)) { q.poll(); q.offer(frame) }
            }
            cd.releaseOutputBuffer(oi, false)
        }
    }

    private fun adts(f: ByteArray, rate: Int, ch: Int) {
        val len = f.size; val idx = rates.indexOf(rate)
        f[0] = 0xFF.toByte(); f[1] = 0xF1.toByte()
        f[2] = ((1 shl 6) or (idx shl 2) or (ch shr 2)).toByte()
        f[3] = (((ch and 3) shl 6) or (len shr 11)).toByte()
        f[4] = ((len shr 3) and 0xFF).toByte()
        f[5] = (((len and 7) shl 5) or 0x1F).toByte()
        f[6] = 0xFC.toByte()
    }
}
