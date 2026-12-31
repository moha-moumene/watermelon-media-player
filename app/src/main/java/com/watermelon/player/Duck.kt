package com.watermelon.player

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Dialogue ducking: listens to the phone microphone while music plays and lowers the music a little while people in the car are talking.
 * Nothing is recorded or stored: each 20 ms block of microphone samples is reduced to one loudness number and thrown away.
 *
 * How "talking" is detected: the loudness is compared with a slowly moving floor (road noise + the music itself heard by the mic).
 * Speech is louder than that floor by a margin that depends on the sensitivity setting. The floor is corrected by the current
 * ducking gain, so lowering the music does not look like the talking has stopped, and raising it again does not look like talking.
 */
object Ducker {
    /** Called on any thread when talking starts or stops. */
    @Volatile var onTalking: ((Boolean) -> Unit)? = null
    @Volatile var playing = false

    private const val RATE = 16000
    private const val FRAME = 320 // 20 ms
    private const val ABS_MIN_DB = -52f // below this nothing counts as talking (quiet car)

    @Volatile private var thread: Thread? = null

    fun start(c: Context) {
        if (thread?.isAlive == true) return
        val ctx = c.applicationContext
        val t = Thread({ loop(ctx) }, "duck").also { it.isDaemon = true }
        thread = t; t.start()
    }
    fun stop() { val t = thread; thread = null; t?.interrupt(); setDuck(1f); talk(false) }

    private var wasTalking = false
    private fun talk(v: Boolean) { if (v != wasTalking) { wasTalking = v; onTalking?.invoke(v) } }
    private var lastApplied = 1f
    private fun setDuck(f: Float) {
        if (kotlin.math.abs(f - lastApplied) < 0.005f && f != 1f) return
        lastApplied = f; PlayerHolder.duck = f; PlayerHolder.applyVolume()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun loop(ctx: Context) {
        val prefs = ctx.getSharedPreferences("wm", Context.MODE_PRIVATE)
        val me = Thread.currentThread()
        var rec: AudioRecord? = null
        var aec: AcousticEchoCanceler? = null; var ns: NoiseSuppressor? = null
        var gain = 1f           // current ducking gain (1 = normal)
        var floorDb = -60f
        var above = 0; var below = 0; var talking = false
        val buf = ShortArray(FRAME)
        try {
            while (thread === me && !me.isInterrupted) {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { Thread.sleep(2000); continue }
                if (!playing) { // no music: release the microphone and let the volume come back
                    rec?.let { runCatching { it.stop(); it.release() } }; rec = null; aec?.release(); ns?.release(); aec = null; ns = null
                    talking = false; above = 0; below = 0; gain = 1f; setDuck(1f); talk(false)
                    Thread.sleep(500); continue
                }
                if (rec == null) {
                    val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, FRAME * 8))
                    if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); Thread.sleep(3000); continue }
                    // Let the phone cancel the music it plays itself, where the hardware supports it.
                    if (AcousticEchoCanceler.isAvailable()) aec = runCatching { AcousticEchoCanceler.create(r.audioSessionId)?.also { it.enabled = true } }.getOrNull()
                    if (NoiseSuppressor.isAvailable()) ns = runCatching { NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = true } }.getOrNull()
                    r.startRecording(); rec = r; floorDb = -60f
                }
                val n = rec.read(buf, 0, FRAME)
                if (n <= 0) { rec.let { runCatching { it.stop(); it.release() } }; rec = null; Thread.sleep(500); continue }
                var sum = 0.0
                for (i in 0 until n) { val v = buf[i] / 32768.0; sum += v * v }
                val db = (20 * log10(sqrt(sum / n) + 1e-9)).toFloat()
                // Level the music would have had without ducking.
                val gainDb = (20 * log10(gain.toDouble())).toFloat()
                val adj = db - gainDb

                val sens = prefs.getFloat("duckSens", 0.5f).coerceIn(0f, 1f)
                val onMargin = 12f - 7f * sens  // 12 dB (low sensitivity) .. 5 dB (high)
                val offMargin = onMargin - 2f
                val depth = prefs.getFloat("duckDepth", 0.35f).coerceIn(0.1f, 0.7f)

                // Floor: follows quiet moments down quickly, creeps up slowly (so steady music/road noise becomes the floor, speech stays above it).
                if (!talking) {
                    floorDb = if (adj < floorDb) floorDb + (adj - floorDb) * 0.2f else floorDb + 0.012f  // +0.6 dB per second
                    if (adj > floorDb + 25f) floorDb = adj - 25f
                }
                val isSpeechLevel = db > ABS_MIN_DB && adj > floorDb + (if (talking) offMargin else onMargin)
                if (isSpeechLevel) { above++; below = 0 } else { below++; above = 0 }
                if (!talking && above >= 8) talking = true          // ~160 ms of speech-like level
                if (talking && below >= 90) talking = false         // ~1.8 s of calm
                talk(talking)

                // Smooth gain: down in ~150 ms, back up in ~1 s.
                val target = if (talking) 1f - depth else 1f
                gain = if (target < gain) max(target, gain - 0.1f) else minOf(target, gain + 0.012f)
                setDuck(gain)
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        } finally {
            rec?.let { runCatching { it.stop(); it.release() } }; aec?.release(); ns?.release()
            setDuck(1f); talk(false)
        }
    }
}

/** Foreground service (type microphone) that keeps [Ducker] listening while the screen is off, e.g. phone in the car. */
class DuckService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) { Ducker.playing = isPlaying }
    }
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("duck", "Dialogue ducking", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "duck").setSmallIcon(R.drawable.ic_mic).setContentTitle("Dialogue ducking is on")
            .setContentText("Listens for talking (nothing is recorded) and lowers the music").setContentIntent(open).setOngoing(true).build()
        try {
            ServiceCompat.startForeground(this, 3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) { stopSelf(); return START_NOT_STICKY } // e.g. started from the background on Android 14
        val p = PlayerHolder.get(this)
        h.post { Ducker.playing = p.isPlaying; p.removeListener(listener); p.addListener(listener) }
        Ducker.start(this)
        return START_STICKY
    }

    override fun onDestroy() {
        Ducker.stop()
        val p = PlayerHolder.get(this)
        h.post { p.removeListener(listener) }
        super.onDestroy()
    }
}
