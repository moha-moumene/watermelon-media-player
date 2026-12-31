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
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSessionService

object PlayerHolder {
    @Volatile private var p: ExoPlayer? = null
    /** Volume the app wants (0 while casting to a DLNA-only renderer). Dialogue ducking multiplies it by [duck]. */
    @Volatile var baseVolume = 1f
    @Volatile var duck = 1f
    fun applyVolume() { val pl = p ?: return; android.os.Handler(Looper.getMainLooper()).post { pl.volume = baseVolume * duck } }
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
        CarFocus.install(c, player)
        return player
    }
}

/** Remembers queue, position and modes across app restarts, and makes play() work after a stop/restore. */
object State {
    private const val STOP = "WM_STOP"
    /** Called on the main thread with a user-readable text when a song could not be played and was skipped. */
    @Volatile var notice: ((String) -> Unit)? = null
    /** Called with the song key (media id) of a local song that failed to play, so it can be flagged. */
    @Volatile var badSong: ((String) -> Unit)? = null
    fun install(c: Context, p: ExoPlayer) {
        val prefs = c.getSharedPreferences("wm_state", Context.MODE_PRIVATE)
        restore(prefs, p)
        val h = Handler(Looper.getMainLooper())
        var pausedAt = 0L
        var failedInRow = 0
        fun savePos() { if (p.mediaItemCount > 0) prefs.edit().putInt("idx", p.currentMediaItemIndex).putLong("pos", p.currentPosition).apply() }
        val tick = object : Runnable { override fun run() { savePos(); if (p.isPlaying) h.postDelayed(this, 10_000) } }
        p.addListener(object : Player.Listener {
            override fun onTimelineChanged(t: androidx.media3.common.Timeline, reason: Int) { saveQueue(prefs, p) }
            override fun onMediaItemTransition(m: MediaItem?, reason: Int) { savePos() }
            override fun onIsPlayingChanged(playing: Boolean) { savePos(); if (playing) failedInRow = 0; if (playing) { h.removeCallbacks(tick); h.postDelayed(tick, 10_000) } }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // A damaged / unfinished file (e.g. a half-downloaded mp3 full of zeros) used to leave the player stuck in an error
                // state that looked like "playing". Skip to the next song instead and say why.
                val m = p.currentMediaItem ?: return
                if (m.mediaId.startsWith("radio:")) return
                val name = m.mediaMetadata.title?.toString() ?: "this song"
                failedInRow++
                badSong?.invoke(m.mediaId)
                if (p.hasNextMediaItem() && failedInRow < 25) {
                    notice?.invoke("Can't play \"$name\" (damaged or unfinished file), skipped.")
                    p.seekToNextMediaItem(); p.prepare(); p.play()
                } else {
                    notice?.invoke("Can't play \"$name\": the file looks damaged or is an unfinished download.")
                }
            }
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
    val shuffleCommand = SessionCommand("WM_SHUFFLE", Bundle.EMPTY)
    val repeatCommand = SessionCommand("WM_REPEAT", Bundle.EMPTY)
    val boostCommand = SessionCommand("WM_BOOST", Bundle.EMPTY)
    val favCommand = SessionCommand("WM_FAV", Bundle.EMPTY)
    fun isStop(c: SessionCommand) = c.customAction == STOP
}

class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    override fun onCreate() {
        super.onCreate()
        val open = android.app.PendingIntent.getActivity(
            this, 0, android.content.Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        val player = PlayerHolder.get(this)
        // Lock-screen / notification-shade / Android Auto controls come from this MediaLibrarySession.
        val s = MediaLibrarySession.Builder(this, player, AutoLibrary(this)).setSessionActivity(open)
            .setCustomLayout(Layout.build(this, player))
            .build()
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onShuffleModeEnabledChanged(e: Boolean) { s.setCustomLayout(Layout.build(this@PlaybackService, player)) }
            override fun onRepeatModeChanged(m: Int) { s.setCustomLayout(Layout.build(this@PlaybackService, player)) }
            override fun onMediaItemTransition(m: androidx.media3.common.MediaItem?, r: Int) { s.setCustomLayout(Layout.build(this@PlaybackService, player)) }
        })
        Layout.onChange = { s.setCustomLayout(Layout.build(this, player)) }
        session = s
        addSession(s) // without this the notification is never posted when the service is started by the app (no controller connected)
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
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
    private var session = 0
    /** The effect is only created when the user actually picks a boost, so it can never affect normal playback. */
    fun attach(s: Int) { session = s }
    val available get() = session != 0
    fun set(db: Int) {
        try {
            if (db > 0 && le == null) le = android.media.audiofx.LoudnessEnhancer(session)
            le?.apply { setTargetGain(db * 100); enabled = db > 0 }
            if (db == 0) { le?.release(); le = null }
        } catch (_: Exception) { le = null }
    }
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


/**
 * In a car (Android Auto, Bluetooth A2DP, USB, car UI mode) the head unit only un-mutes/switches to the phone's audio
 * when the media app really holds audio focus. With "ignore focus" ExoPlayer never requests it, so the timeline ran but
 * the car stayed silent (the song then played on the phone speaker after disconnecting). While playing in a car we hold
 * focus ourselves, but ignore every loss/duck callback and ask the system not to auto-duck us, so GPS voice and other
 * apps still never pause or lower the music.
 */
object CarFocus {
    private var req: android.media.AudioFocusRequest? = null
    fun install(c: Context, p: ExoPlayer) {
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val prefs = c.getSharedPreferences("wm", Context.MODE_PRIVATE)
        val carTypes = setOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BUS, 26 /* BLE headset */,
            25 /* REMOTE_SUBMIX: what Android Auto projection routes media through */
        )
        fun inCar(): Boolean {
            val ui = (c.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType
            if (ui == android.content.res.Configuration.UI_MODE_TYPE_CAR) return true
            return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in carTypes }
        }
        var wasInCar = inCar()
        fun update() {
            val nowInCar = inCar()
            // Android Auto / car audio went away while playing: pause instead of suddenly blasting from the phone speaker.
            if (wasInCar && !nowInCar && p.playWhenReady && prefs.getBoolean("pauseOnDisconnect", true)) p.pause()
            wasInCar = nowInCar
            val want = p.playWhenReady && prefs.getBoolean("ignoreFocus", true) && inCar()
            if (want && req == null) {
                val r = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setWillPauseWhenDucked(true) // we are told instead of auto-ducked; we ignore it
                    .setOnAudioFocusChangeListener { /* ignored on purpose */ }
                    .build()
                am.requestAudioFocus(r); req = r
            } else if (!want && req != null) {
                am.abandonAudioFocusRequest(req!!); req = null
            }
        }
        val h = Handler(Looper.getMainLooper())
        p.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = update()
            override fun onIsPlayingChanged(isPlaying: Boolean) = update()
        })
        am.registerAudioDeviceCallback(object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(d: Array<out android.media.AudioDeviceInfo>?) = update()
            override fun onAudioDevicesRemoved(d: Array<out android.media.AudioDeviceInfo>?) = update()
        }, h)
        update()
    }
}


/** The car's "settings": extra buttons on the Android Auto / notification player (shuffle, repeat, volume boost, stop). */
object Layout {
    @Volatile var onChange: (() -> Unit)? = null
    private fun boostKey(p: androidx.media3.exoplayer.ExoPlayer): String {
        val id = p.currentMediaItem?.mediaId ?: ""
        return if (id.startsWith("radio:")) "boost:" + id.substringAfter("radio:").substringBefore('|') else "boost:songs"
    }
    fun boostNow(c: Context, p: androidx.media3.exoplayer.ExoPlayer) = c.getSharedPreferences("wm", Context.MODE_PRIVATE).getInt(boostKey(p), 0)
    fun cycleBoost(c: Context, p: androidx.media3.exoplayer.ExoPlayer) {
        val cur = boostNow(c, p)
        val next = Boost.steps[(Boost.steps.indexOf(cur).coerceAtLeast(0) + 1) % Boost.steps.size]
        c.getSharedPreferences("wm", Context.MODE_PRIVATE).edit().putInt(boostKey(p), next).apply()
        Boost.set(next); onChange?.invoke()
    }
    fun build(c: Context, p: androidx.media3.exoplayer.ExoPlayer): List<CommandButton> {
        val rep = when (p.repeatMode) { androidx.media3.common.Player.REPEAT_MODE_ALL -> "all"; androidx.media3.common.Player.REPEAT_MODE_ONE -> "one"; else -> "off" }
        val b = boostNow(c, p)
        val id = p.currentMediaItem?.mediaId
        val fav = if (id != null) Fav.isFav(c, id) else false
        val favBtn = if (id == null) emptyList() else listOf(
            CommandButton.Builder().setDisplayName(if (fav) "Remove from favourites" else "Add to favourites")
                .setIconResId(if (fav) R.drawable.ic_heart else R.drawable.ic_heart_outline).setSessionCommand(State.favCommand).build()
        )
        return favBtn + listOf(
            CommandButton.Builder().setDisplayName("Shuffle: " + if (p.shuffleModeEnabled) "on" else "off").setIconResId(R.drawable.ic_shuffle).setSessionCommand(State.shuffleCommand).build(),
            CommandButton.Builder().setDisplayName("Repeat: $rep").setIconResId(R.drawable.ic_repeat).setSessionCommand(State.repeatCommand).build(),
            CommandButton.Builder().setDisplayName("Volume boost: " + if (b == 0) "off" else "+$b dB").setIconResId(R.drawable.ic_boost).setSessionCommand(State.boostCommand).build(),
            CommandButton.Builder().setDisplayName("Stop").setIconResId(R.drawable.ic_stop).setSessionCommand(State.stopCommand).build()
        )
    }
}


/** Favourites shared by the phone UI and the car: songs live in "favs" (by song key), radio stations in "radioFavs" (by name). */
object Fav {
    private fun prefs(c: Context) = c.getSharedPreferences("wm", Context.MODE_PRIVATE)
    private fun isRadio(id: String) = id.startsWith("radio:")
    fun isFav(c: Context, id: String): Boolean =
        if (isRadio(id)) id.substringAfter("radio:").substringBefore('|') in (prefs(c).getStringSet("radioFavs", emptySet()) ?: emptySet())
        else id in (prefs(c).getStringSet("favs", emptySet()) ?: emptySet())

    /** Toggles and returns the new state. The phone UI hears about it through the SharedPreferences listener in AppVm. */
    fun toggle(c: Context, id: String): Boolean {
        val p = prefs(c)
        if (isRadio(id)) {
            val name = id.substringAfter("radio:").substringBefore('|'); val url = id.substringAfter('|', "")
            val set = (p.getStringSet("radioFavs", emptySet()) ?: emptySet()).toMutableSet()
            val m = LinkedHashMap<String, String>()
            p.getString("radioFavUrls", "")!!.lineSequence().forEach { l -> l.split('\t').takeIf { it.size == 2 }?.let { m[it[0]] = it[1] } }
            val now = if (name in set) { set.remove(name); m.remove(name); false } else { set.add(name); if (url.isNotEmpty()) m[name] = url; true }
            p.edit().putStringSet("radioFavs", set).putString("radioFavUrls", m.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
            Share.radio = m.toList()
            return now
        }
        val set = (p.getStringSet("favs", emptySet()) ?: emptySet()).toMutableSet()
        val now = if (id in set) { set.remove(id); false } else { set.add(id); true }
        p.edit().putStringSet("favs", set).apply()
        Share.favs = set
        return now
    }
}
