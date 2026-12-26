package com.watermelon.player

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject
import androidx.media3.common.C
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

object PlayerHolder {
    @Volatile private var p: ExoPlayer? = null
    fun get(ctx: Context): ExoPlayer = p ?: synchronized(this) { p ?: build(ctx.applicationContext).also { p = it } }
    /** ignore=true: never request audio focus, so other apps (GPS prompts, apps that merely grab focus) cannot pause or duck us. */
    fun applyFocus(player: ExoPlayer, ignore: Boolean) {
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), !ignore
        )
    }
    private fun build(c: Context): ExoPlayer {
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            .setUserAgent("WatermelonMediaPlayer/1.1").setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
        // Slightly larger read-ahead so the next track is prepared well before the current one ends (no gap between songs).
        val load = DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 1_500, 3_000).build()
        val player = ExoPlayer.Builder(c, Live.renderersFactory(c))
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(c, http)))
            .setLoadControl(load)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setPauseAtEndOfMediaItems(false)
            .build()
        applyFocus(player, c.getSharedPreferences("wm", Context.MODE_PRIVATE).getBoolean("ignoreFocus", true))
        val sid = (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
        if (sid != AudioManager.ERROR) player.audioSessionId = sid
        Eq.attach(c, player.audioSessionId)
        Boost.attach(player.audioSessionId)
        State.install(c, player)
        return player
    }
}

/** Remembers queue, position and modes across app restarts, and makes play() work after a stop/restore. */
object State {
    private const val STOP = "WM_STOP"
    fun install(c: Context, p: ExoPlayer) {
        val prefs = c.getSharedPreferences("wm_state", Context.MODE_PRIVATE)
        restore(prefs, p)
        val h = Handler(Looper.getMainLooper())
        var pausedAt = 0L
        fun savePos() { if (p.mediaItemCount > 0) prefs.edit().putInt("idx", p.currentMediaItemIndex).putLong("pos", p.currentPosition).apply() }
        val tick = object : Runnable { override fun run() { savePos(); if (p.isPlaying) h.postDelayed(this, 10_000) } }
        p.addListener(object : Player.Listener {
            override fun onTimelineChanged(t: androidx.media3.common.Timeline, reason: Int) { saveQueue(prefs, p) }
            override fun onMediaItemTransition(m: MediaItem?, reason: Int) { savePos() }
            override fun onIsPlayingChanged(playing: Boolean) { savePos(); if (playing) { h.removeCallbacks(tick); h.postDelayed(tick, 10_000) } }
            override fun onShuffleModeEnabledChanged(e: Boolean) { prefs.edit().putBoolean("shuffle", e).apply() }
            override fun onRepeatModeChanged(m: Int) { prefs.edit().putInt("repeat", m).apply() }
            override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) {
                if (!ready) { pausedAt = System.currentTimeMillis(); savePos(); return }
                val radio = p.currentMediaItem?.mediaId?.startsWith("radio:") == true
                if (radio && p.playbackState != Player.STATE_IDLE && pausedAt > 0 && System.currentTimeMillis() - pausedAt > 3000) {
                    p.stop(); p.prepare() // a paused live stream must rejoin the live edge, not replay stale buffer
                }
                if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) p.prepare()
            }
        })
    }
    private fun saveQueue(prefs: android.content.SharedPreferences, p: ExoPlayer) {
        val arr = JSONArray()
        for (i in 0 until minOf(p.mediaItemCount, 300)) {
            val m = p.getMediaItemAt(i)
            arr.put(JSONObject().put("id", m.mediaId).put("u", m.localConfiguration?.uri?.toString() ?: "")
                .put("t", m.mediaMetadata.title?.toString() ?: "").put("a", m.mediaMetadata.artist?.toString() ?: ""))
        }
        prefs.edit().putString("q", arr.toString()).putInt("idx", p.currentMediaItemIndex).apply()
    }
    private fun restore(prefs: android.content.SharedPreferences, p: ExoPlayer) {
        val q = prefs.getString("q", null) ?: return
        try {
            val arr = JSONArray(q); if (arr.length() == 0) return
            val items = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                MediaItem.Builder().setUri(o.getString("u")).setMediaId(o.getString("id"))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(o.getString("t")).setArtist(o.getString("a")).build()).build()
            }
            p.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
            p.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_OFF)
            val idx = prefs.getInt("idx", 0).coerceIn(items.indices)
            val radio = items[idx].mediaId.startsWith("radio:")
            p.setMediaItems(items, idx, if (radio) 0L else prefs.getLong("pos", 0L)) // restored paused; prepared on first play
        } catch (_: Exception) {}
    }
    val stopCommand = SessionCommand(STOP, Bundle.EMPTY)
    fun isStop(c: SessionCommand) = c.customAction == STOP
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    override fun onCreate() {
        super.onCreate()
        val open = android.app.PendingIntent.getActivity(
            this, 0, android.content.Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopBtn = CommandButton.Builder().setDisplayName("Stop").setIconResId(R.drawable.ic_stop).setSessionCommand(State.stopCommand).build()
        // Lock-screen / notification-shade controls (play/pause, previous, next, stop) come from this MediaSession.
        val s = MediaSession.Builder(this, PlayerHolder.get(this)).setSessionActivity(open)
            .setCustomLayout(listOf(stopBtn))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(State.stopCommand).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session).setAvailableSessionCommands(cmds).build()
                }
                override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    if (State.isStop(customCommand)) session.player.stop()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }).build()
        session = s
        addSession(s) // without this the notification is never posted when the service is started by the app (no controller connected)
    }
    override fun onGetSession(info: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        val p = PlayerHolder.get(this)
        if (!p.playWhenReady) stopSelf()
    }
    override fun onDestroy() { session?.release(); session = null; super.onDestroy() }
}

/** Manual volume boost (never automatic): LoudnessEnhancer on the player's audio session. */
object Boost {
    val steps = listOf(0, 3, 6, 9)
    private var le: android.media.audiofx.LoudnessEnhancer? = null
    fun attach(session: Int) { le = try { android.media.audiofx.LoudnessEnhancer(session) } catch (_: Exception) { null } }
    val available get() = le != null
    fun set(db: Int) { try { le?.apply { setTargetGain(db * 100); enabled = db > 0 } } catch (_: Exception) {} }
}

object Eq {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private lateinit var prefs: android.content.SharedPreferences
    val available get() = eq != null
    val bassAvailable get() = bass?.strengthSupported == true

    fun attach(c: Context, session: Int) {
        prefs = c.getSharedPreferences("eq", Context.MODE_PRIVATE)
        try {
            eq = Equalizer(0, session).also { e ->
                val saved = prefs.getString("levels", null)?.split(',')?.mapNotNull { it.toIntOrNull() }
                if (saved != null && saved.size == e.numberOfBands.toInt())
                    saved.forEachIndexed { i, v -> e.setBandLevel(i.toShort(), v.toShort()) }
                e.enabled = prefs.getBoolean("on", true)
            }
        } catch (_: Exception) { eq = null }
        try {
            bass = BassBoost(0, session).also {
                if (it.strengthSupported) it.setStrength(prefs.getInt("bass", 0).toShort())
                it.enabled = prefs.getBoolean("on", true)
            }
        } catch (_: Exception) { bass = null }
    }

    val bands get() = eq?.numberOfBands?.toInt() ?: 0
    val minLevel get() = eq?.bandLevelRange?.get(0)?.toInt() ?: -1500
    val maxLevel get() = eq?.bandLevelRange?.get(1)?.toInt() ?: 1500
    fun freqHz(i: Int) = (eq?.getCenterFreq(i.toShort()) ?: 0) / 1000
    fun levels(): List<Int> = (0 until bands).map { eq!!.getBandLevel(it.toShort()).toInt() }
    fun setLevel(i: Int, mb: Int) { eq?.setBandLevel(i.toShort(), mb.toShort()); save() }
    var enabled: Boolean
        get() = eq?.enabled ?: false
        set(v) { eq?.enabled = v; bass?.enabled = v; prefs.edit().putBoolean("on", v).apply() }
    fun presets(): List<String> = (0 until (eq?.numberOfPresets?.toInt() ?: 0)).map { eq!!.getPresetName(it.toShort()) }
    fun usePreset(i: Int) { eq?.usePreset(i.toShort()); save() }
    var bassStrength: Int
        get() = bass?.roundedStrength?.toInt() ?: 0
        set(v) { bass?.setStrength(v.toShort()); prefs.edit().putInt("bass", v).apply() }
    private fun save() { prefs.edit().putString("levels", levels().joinToString(",")).apply() }
}
