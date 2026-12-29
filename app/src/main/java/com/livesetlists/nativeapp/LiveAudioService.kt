package com.livesetlists.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.MediaPlayer
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.io.File

class LiveAudioService : Service() {
    inner class LocalBinder : Binder() {
        fun service(): LiveAudioService = this@LiveAudioService
    }

    interface Listener {
        fun onBeat(strong: Boolean) {}
        fun onPlaybackChanged(playing: Boolean) {}
        fun onError(message: String) {}
    }

    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())
    private var listener: Listener? = null

    private var music: MediaPlayer? = null
    private var click: MediaPlayer? = null
    private val padPlayers = mutableMapOf<String, MediaPlayer>()
    private var countIn: MediaPlayer? = null

    private var currentSong: Song? = null
    private var sections: List<Section> = emptyList()
    private var bpm = 120
    private var transposeSteps = 0
    private var currentPadKey = "C"

    private var musicVolume = 1f
    private var clickVolume = 1f
    private var padVolume = 0.5f
    private val padLayerVolumes = mutableMapOf(
        "shimmer" to 0.85f,
        "guitar" to 0.85f,
        "custom" to 0.85f
    )
    private val padLayerMuted = mutableMapOf(
        "shimmer" to false,
        "guitar" to false,
        "custom" to false
    )
    private var musicMuted = true
    private var clickMuted = false
    private var padMuted = false

    private var loopEnabled = false
    private var countInEnabled = true
    private var countInActive = false
    private var isPlaying = false
    private var foregroundStarted = false
    private var padMissing = false

    private var beatIndex = 0
    private var beatTask: Runnable? = null
    private var loopTask: Runnable? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var padFadeToken = 0

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_STOP -> stop()
        }
        return START_STICKY
    }

    fun setListener(value: Listener?) {
        listener = value
    }

    fun song(): Song? = currentSong

    fun position(): Long = runCatching { music?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    fun duration(): Long {
        val playerDuration = runCatching { music?.duration?.toLong() ?: 0L }.getOrDefault(0L)
        return playerDuration.coerceAtLeast(currentSong?.durationMs ?: 0L)
    }

    fun isPlaying(): Boolean = isPlaying

    fun bpmValue(): Int = bpm

    fun transposeValue(): Int = transposeSteps

    fun padKeyValue(): String = currentPadKey

    fun clickIsMuted(): Boolean = clickMuted

    fun padIsMuted(): Boolean = padMuted

    fun musicIsMuted(): Boolean = musicMuted

    fun musicVolumeValue(): Float = musicVolume

    fun clickVolumeValue(): Float = clickVolume

    fun padVolumeValue(): Float = padVolume

    fun padLayerVolumeValue(layer: String): Float = padLayerVolumes[layer] ?: 0.85f

    fun padLayerIsMuted(layer: String): Boolean = padLayerMuted[layer] ?: false

    fun loopIsEnabled(): Boolean = loopEnabled

    fun countInIsEnabled(): Boolean = countInEnabled

    fun isCountingIn(): Boolean = countInActive

    fun loadSession(song: Song, songSections: List<Section>) {
        releasePlayers()
        currentSong = song
        sections = songSections
        bpm = song.bpm.coerceIn(20, 300)
        isPlaying = false
        beatIndex = 0
        music = runCatching {
            MediaPlayer().apply {
                setDataSource(song.path)
                setOnCompletionListener { handleCompletion() }
                prepare()
            }
        }.onFailure {
            listener?.onError("Áudio indisponível: ${it.message}")
        }.getOrNull()
        musicMuted = true
        applyVolumes()
        loadClick()
        loadPad(song.musicalKey.ifBlank { song.originalKey })
        updateNotification()
        listener?.onPlaybackChanged(false)
    }

    fun play() {
        if (music == null) {
            listener?.onError("Selecione uma música disponível para tocar.")
            return
        }
        if (isPlaying) return
        isPlaying = true
        acquireWakeLock()
        ensureForeground()
        stopCountIn()
        countInActive = countInEnabled && atSongStart() && countInAssetsAvailable()
        startPad()
        startBeat()
        startLoopWatch()
        if (countInActive) {
            listener?.onPlaybackChanged(true)
            updateNotification()
            return
        }
        startMusic()
        listener?.onPlaybackChanged(true)
        updateNotification()
    }

    fun pause() {
        if (!isPlaying) return
        isPlaying = false
        stopBeat()
        stopLoopWatch()
        stopCountIn()
        runCatching { music?.pause() }
        padPlayers.values.forEach { runCatching { it.pause() } }
        releaseWakeLock()
        updateNotification()
        listener?.onPlaybackChanged(false)
    }

    fun stop() {
        isPlaying = false
        stopBeat()
        stopLoopWatch()
        stopCountIn()
        runCatching { music?.pause() }
        runCatching { music?.seekTo(0) }
        padPlayers.values.forEach { runCatching { it.pause() } }
        releaseWakeLock()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        listener?.onPlaybackChanged(false)
    }

    fun seekTo(positionMs: Long) {
        runCatching { music?.seekTo(positionMs.toInt().coerceAtLeast(0)) }
    }

    fun setMusicVolume(value: Float) {
        musicVolume = value.coerceIn(0f, 1f)
        applyVolumes()
    }

    fun setClickVolume(value: Float) {
        clickVolume = value.coerceIn(0f, 1f)
        applyVolumes()
    }

    fun setPadVolume(value: Float) {
        padVolume = value.coerceIn(0f, 1f)
        applyVolumes()
    }

    fun setPadLayerVolume(layer: String, value: Float) {
        if (layer !in padLayerVolumes) return
        padLayerVolumes[layer] = value.coerceIn(0f, 1f)
        applyVolumes()
    }

    fun setMusicMuted(value: Boolean) {
        musicMuted = value
        applyVolumes()
    }

    fun setClickMuted(value: Boolean) {
        clickMuted = value
        applyVolumes()
    }

    fun setPadMuted(value: Boolean) {
        if (padMuted == value) return
        padMuted = value
        if (value) fadeOutPads() else {
            padFadeToken += 1
            applyVolumes()
        }
    }

    fun setPadLayerMuted(layer: String, value: Boolean) {
        if (layer !in padLayerMuted) return
        padLayerMuted[layer] = value
        applyVolumes()
    }

    fun setBpm(value: Int) {
        bpm = value.coerceIn(20, 300)
        if (isPlaying && !countInActive) startBeat()
        updateNotification()
    }

    fun setLoopEnabled(value: Boolean) {
        loopEnabled = value
        startLoopWatch()
    }

    fun setCountInEnabled(value: Boolean) {
        countInEnabled = value
    }

    fun setTransposeSteps(value: Int) {
        transposeSteps = value
    }

    fun setPadKey(key: String) {
        val normalized = normalizePadKey(key)
        if (normalized == currentPadKey && padPlayers.isNotEmpty()) return
        val wasPlaying = padPlayers.values.any { runCatching { it.isPlaying }.getOrDefault(false) }
        fadeOutPads {
            releasePadPlayers()
            loadPad(normalized)
            if (wasPlaying && !padMuted) startPad()
        }
    }

    fun shiftPadTone(delta: Int): String {
        val index = chromaticKeys.indexOf(currentPadKey).let { if (it >= 0) it else 0 }
        val next = chromaticKeys[((index + delta) % chromaticKeys.size + chromaticKeys.size) % chromaticKeys.size]
        setPadKey(next)
        return currentPadKey
    }

    private fun startMusic() {
        val player = music ?: return
        runCatching {
            if (player.duration > 0 && player.currentPosition >= player.duration - 150) player.seekTo(0)
            player.start()
        }.onFailure {
            listener?.onError("Não foi possível iniciar o áudio: ${it.message}")
        }
    }

    private fun startPad() {
        if (padMissing) return
        padPlayers.values.forEach { player -> runCatching { player.start() } }
    }

    private fun fadeOutPads(onComplete: () -> Unit = {}) {
        val players = padPlayers.values.toList()
        if (players.isEmpty()) {
            onComplete()
            return
        }
        val token = ++padFadeToken
        val startVolumes = players.map { player ->
            val layer = padPlayers.entries.firstOrNull { it.value == player }?.key
            val layerLevel = if (layer != null && padLayerMuted[layer] == true) {
                0f
            } else {
                padVolume * (padLayerVolumes[layer] ?: 0.85f)
            }
            player to if (padMuted) 0f else layerLevel
        }
        val startedAt = SystemClock.uptimeMillis()
        val duration = 280L
        val fade = object : Runnable {
            override fun run() {
                if (token != padFadeToken) return
                val progress = ((SystemClock.uptimeMillis() - startedAt).toFloat() / duration).coerceIn(0f, 1f)
                startVolumes.forEach { (player, volume) ->
                    val level = volume * (1f - progress)
                    runCatching { player.setVolume(level, level) }
                }
                if (progress < 1f) {
                    handler.postDelayed(this, 16L)
                } else {
                    onComplete()
                }
            }
        }
        handler.post(fade)
    }

    private fun atSongStart(): Boolean {
        val player = music ?: return false
        val position = runCatching { player.currentPosition }.getOrDefault(0)
        val duration = runCatching { player.duration }.getOrDefault(0)
        return position <= 250 || (duration > 0 && position >= duration - 250)
    }

    private fun countInAssetsAvailable(): Boolean =
        (1..4).all { copyAsset("Song Sections/Portugese - $it.wav") != null }

    private fun playCountInVoice(index: Int) {
        releaseCountInPlayer()
        val file = copyAsset("Song Sections/Portugese - $index.wav") ?: return
        countIn = runCatching {
            MediaPlayer().apply {
                setDataSource(file)
                prepare()
                start()
            }
        }.getOrNull()
        applyVolumes()
    }

    private fun stopCountIn() {
        countInActive = false
        releaseCountInPlayer()
    }

    private fun releaseCountInPlayer() {
        runCatching { countIn?.release() }
        countIn = null
    }

    private fun startBeat() {
        stopBeat()
        beatIndex = 0
        val interval = (60000.0 / bpm.coerceAtLeast(20)).toLong().coerceAtLeast(60L)
        beatTask = object : Runnable {
            override fun run() {
                if (!isPlaying) return
                if (countInActive && beatIndex % 2 == 0) {
                    val step = beatIndex / 2
                    if (step < 4) {
                        playCountInVoice(step + 1)
                    } else {
                        stopCountIn()
                        startBeat()
                        startMusic()
                        return
                    }
                }
                if (!clickMuted) runCatching { click?.seekTo(0); click?.start() }
                val strong = if (countInActive) beatIndex % 2 == 0 else beatIndex % 4 == 0
                listener?.onBeat(strong)
                beatIndex += 1
                handler.postDelayed(this, interval)
            }
        }
        handler.post(beatTask!!)
    }

    private fun stopBeat() {
        beatTask?.let { handler.removeCallbacks(it) }
        beatTask = null
    }

    private fun startLoopWatch() {
        stopLoopWatch()
        if (!loopEnabled) return
        loopTask = object : Runnable {
            override fun run() {
                if (loopEnabled && isPlaying) {
                    val bounds = loopBounds()
                    if (bounds != null && position() >= bounds.second - 40L) seekTo(bounds.first)
                }
                handler.postDelayed(this, 50L)
            }
        }
        handler.post(loopTask!!)
    }

    private fun stopLoopWatch() {
        loopTask?.let { handler.removeCallbacks(it) }
        loopTask = null
    }

    private fun loopBounds(): Pair<Long, Long>? {
        val current = position()
        val active = sections.lastOrNull { it.startMs <= current } ?: sections.firstOrNull() ?: return null
        val nextStart = sections.filter { it.startMs > active.startMs }.minOfOrNull { it.startMs }
        val end = active.endMs ?: nextStart ?: duration()
        if (end <= active.startMs) return null
        return active.startMs to end
    }

    private fun handleCompletion() {
        isPlaying = false
        stopBeat()
        stopLoopWatch()
        padPlayers.values.forEach { runCatching { it.pause() } }
        releaseWakeLock()
        listener?.onPlaybackChanged(false)
        updateNotification()
    }

    private fun loadClick() {
        runCatching { click?.release() }
        click = null
        val file = copyAsset("Click Tracks/New Click -  Cowbell-quarter.wav") ?: return
        click = runCatching {
            MediaPlayer().apply {
                setDataSource(file)
                prepare()
            }
        }.getOrNull()
        applyVolumes()
    }

    private fun loadPad(key: String) {
        currentPadKey = normalizePadKey(key)
        padMissing = false
        val name = padNames[currentPadKey] ?: "c"
        val layers = listOf(
            "shimmer" to "sounds/shimmer_pads/shimmer_$name.mp3",
            "guitar" to "sounds/guitar_pads/guitar_$name.mp3",
            "custom" to "sounds/pads_cont/$name.m4a"
        )
        layers.forEach { (layer, asset) ->
            val file = copyAsset(asset) ?: return@forEach
            val player = runCatching {
                MediaPlayer().apply {
                    setDataSource(file)
                    isLooping = true
                    prepare()
                }
            }.getOrNull()
            if (player != null) padPlayers[layer] = player
        }
        padMissing = padPlayers.isEmpty()
        applyVolumes()
    }

    private fun copyAsset(name: String): String? {
        val target = File(cacheDir, File(name).name)
        if (target.exists()) return target.absolutePath
        return runCatching {
            assets.open(name).use { input -> target.outputStream().use { input.copyTo(it) } }
            target.absolutePath
        }.getOrNull()
    }

    private fun applyVolumes() {
        val padLevel = if (padMuted) 0f else padVolume
        val clickLevel = if (clickMuted) 0f else clickVolume
        music?.setVolume(if (musicMuted) 0f else musicVolume, 0f)
        padPlayers.forEach { (layer, player) ->
            val layerLevel = if (padLayerMuted[layer] == true) 0f else padLayerVolumes[layer] ?: 0.85f
            val volume = padLevel * layerLevel
            player.setVolume(volume, volume)
        }
        click?.setVolume(clickLevel, clickLevel)
        countIn?.setVolume(clickLevel, clickLevel)
    }

    private fun releasePlayers() {
        stopCountIn()
        runCatching { music?.release() }
        runCatching { click?.release() }
        releasePadPlayers()
        music = null
        click = null
    }

    private fun releasePadPlayers() {
        padPlayers.values.forEach { runCatching { it.release() } }
        padPlayers.clear()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "LiveSetlists::Playback"
            ).apply { setReferenceCounted(false) }
        }
        runCatching { wakeLock?.acquire(8 * 60 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    }

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Reprodução ao vivo",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantém música, click e pad ativos durante o show"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureForeground() {
        val notification = buildNotification()
        if (!foregroundStarted) {
            startForeground(NOTIFICATION_ID, notification)
            foregroundStarted = true
        } else {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val playPause = PendingIntent.getService(
            this,
            if (isPlaying) 2 else 3,
            Intent(this, LiveAudioService::class.java).setAction(if (isPlaying) ACTION_PAUSE else ACTION_PLAY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, LiveAudioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val section = sections.lastOrNull { it.startMs <= position() }?.name
        val subtitle = buildString {
            if (isPlaying) append("Ao vivo") else append("Pausado")
            if (section != null) append(" • ").append(section)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(currentSong?.title ?: "Live Setlists")
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pausar" else "Continuar",
                playPause
            )
            .addAction(android.R.drawable.ic_media_pause, "Parar", stopIntent)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopBeat()
        stopLoopWatch()
        releasePlayers()
        releaseWakeLock()
        listener = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_PLAY = "com.livesetlists.nativeapp.PLAY"
        const val ACTION_PAUSE = "com.livesetlists.nativeapp.PAUSE"
        const val ACTION_STOP = "com.livesetlists.nativeapp.STOP"
        private const val CHANNEL_ID = "live-playback"
        private const val NOTIFICATION_ID = 8120

        private val chromaticKeys = listOf(
            "C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"
        )

        private val padNames = mapOf(
            "C" to "c", "C#" to "csus", "D" to "d", "Eb" to "dsus",
            "E" to "e", "F" to "f", "F#" to "fsus", "G" to "g",
            "Ab" to "gsus", "A" to "a", "Bb" to "asus", "B" to "b"
        )

        private val padAliases = mapOf(
            "Db" to "C#", "D#" to "Eb", "Gb" to "F#", "G#" to "Ab",
            "A#" to "Bb", "Cb" to "B", "Fb" to "E", "E#" to "F", "B#" to "C"
        )

        private fun normalizePadKey(raw: String): String {
            var token = raw.trim().replace('♯', '#').replace('♭', 'b')
            if (token.isEmpty()) return "C"
            token = token.split(Regex("\\s+")).firstOrNull().orEmpty()
            token = token.replace(Regex("(?i)(major|minor|maj|min)"), "").trim()
            if (token.length > 1 && (token.last() == 'm' || token.last() == 'M')) {
                token = token.dropLast(1)
            }
            if (token.isEmpty()) return "C"
            val root = if (token.length > 1 && (token[1] == '#' || token[1] == 'b' || token[1] == 'B')) {
                token.substring(0, 2)
            } else {
                token.substring(0, 1)
            }
            val canonical = root[0].uppercaseChar() + root.substring(1)
            return padAliases[canonical] ?: if (canonical in chromaticKeys) canonical else "C"
        }
    }
}
