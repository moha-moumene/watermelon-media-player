package com.watermelon.desktop

import androidx.compose.runtime.*
import javafx.application.Platform
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration

/** One thing in the play queue: a local song or a radio stream. */
data class Track(val id: String, val title: String, val subtitle: String, val uri: String, val durationMs: Long = 0, val live: Boolean = false)

fun Song.toTrack() = Track(key, title, artist, file.toURI().toString(), durationMs)

/** Playback via JavaFX Media (AVFoundation on macOS). All state is Compose state so the UI follows it directly. */
class Engine {
    var queue by mutableStateOf<List<Track>>(emptyList()); private set
    var index by mutableIntStateOf(-1); private set
    var playing by mutableStateOf(false); private set
    var positionMs by mutableLongStateOf(0); private set
    var durationMs by mutableLongStateOf(0); private set
    var volume by mutableFloatStateOf(Settings.get("volume", "0.8").toFloatOrNull() ?: 0.8f); private set
    var shuffle by mutableStateOf(false); private set
    var repeat by mutableIntStateOf(0); private set // 0 off, 1 all, 2 one
    var error by mutableStateOf<String?>(null)
    val current: Track? get() = queue.getOrNull(index)

    private var mp: MediaPlayer? = null

    companion object {
        fun initToolkit() {
            try { Platform.startup { } } catch (_: IllegalStateException) { }
            Platform.setImplicitExit(false)
        }
    }

    private fun fx(block: () -> Unit) = Platform.runLater { try { block() } catch (e: Throwable) { error = e.message ?: e.toString() } }

    fun play(tracks: List<Track>, start: Int) {
        if (tracks.isEmpty()) return
        queue = tracks; playAt(start.coerceIn(tracks.indices))
    }

    fun playNext(t: Track) {
        if (queue.isEmpty()) play(listOf(t), 0)
        else queue = queue.toMutableList().apply { add((index + 1).coerceAtMost(size), t) }
    }

    private fun playAt(i: Int) {
        index = i; positionMs = 0; durationMs = queue[i].durationMs; error = null
        val t = queue[i]
        fx {
            mp?.let { it.stop(); it.dispose() }
            val m = MediaPlayer(Media(t.uri))
            mp = m
            m.volume = volume.toDouble()
            m.setOnReady {
                val d = m.totalDuration
                if (!d.isIndefinite && !d.isUnknown && d.toMillis() > 0) durationMs = d.toMillis().toLong()
            }
            m.setOnEndOfMedia { if (mp === m) ended() }
            m.setOnError { if (mp === m) { error = "Can't play \"${t.title}\": ${m.error?.message ?: "unsupported format"}"; playing = false } }
            m.statusProperty().addListener { _, _, s -> if (mp === m) playing = s == MediaPlayer.Status.PLAYING }
            m.currentTimeProperty().addListener { _, _, c -> if (mp === m) positionMs = c.toMillis().toLong() }
            m.play()
        }
    }

    private fun ended() {
        when {
            repeat == 2 -> playAt(index)
            shuffle && queue.size > 1 -> next()
            index + 1 < queue.size -> playAt(index + 1)
            repeat == 1 -> playAt(0)
            else -> { playing = false }
        }
    }

    fun toggle() {
        val m = mp ?: return
        fx { if (m.status == MediaPlayer.Status.PLAYING) m.pause() else m.play() }
    }
    fun next() {
        if (queue.isEmpty()) return
        playAt(if (shuffle && queue.size > 1) generateSequence { queue.indices.random() }.first { it != index } else (index + 1) % queue.size)
    }
    fun prev() {
        if (queue.isEmpty()) return
        if (positionMs > 3000 && !(current?.live ?: false)) seek(0) else playAt((index - 1 + queue.size) % queue.size)
    }
    fun seek(ms: Long) { val m = mp ?: return; positionMs = ms; fx { m.seek(Duration.millis(ms.toDouble())) } }
    fun changeVolume(v: Float) { volume = v; Settings.set("volume", v.toString()); val m = mp; if (m != null) fx { m.volume = v.toDouble() } }
    fun toggleShuffle() { shuffle = !shuffle }
    fun cycleRepeat() { repeat = (repeat + 1) % 3 }
    fun stop() { fx { mp?.let { it.stop(); it.dispose() }; mp = null }; playing = false; queue = emptyList(); index = -1 }
}
