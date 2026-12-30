package com.livesetlists.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.io.File

/**
 * Motor de áudio do palco: FX (o MP3 da música), loop, três pads e click.
 * Sem MP3, um relógio interno conduz a linha do tempo.
 */
class LiveAudioService : Service() {
    inner class LocalBinder : Binder() {
        fun service(): LiveAudioService = this@LiveAudioService
    }

    interface Listener {
        fun onPlaybackChanged(playing: Boolean) {}
        fun onError(message: String) {}
    }

    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())
    private var listener: Listener? = null
    private val stage by lazy { StageFiles(this) }
    private val preferences by lazy { getSharedPreferences("stage_mix_preferences", MODE_PRIVATE) }
    val mixer = MixerState()

    var song: Song? = null
        private set
    var playing = false
        private set
    var bpm = 120
        private set
    var padKey = "C"
        private set
    var loopSection = false
        private set

    private var sections: List<Section> = emptyList()
    private var music: MediaPlayer? = null
    private var loopPlayer: MediaPlayer? = null
    private val pads = mutableMapOf<String, MediaPlayer>()
    private val fadingPads = mutableMapOf<MediaPlayer, Pair<String, Float>>()
    private var padsOn = false

    private var soundPool: SoundPool? = null
    private var clickId = 0
    private var nextBeatAt = 0L

    private var virtualOffset = 0L
    private var virtualStartedAt = 0L
    private var pendingSeek = -1L
    private var anchorSection = 0

    private var foregroundStarted = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        MixerState.ALL.filter { it != MixerState.LOOP }.forEach { channel ->
            mixer.volume[channel] = preferences.getInt("${channel}_level", mixer.volume.getValue(channel))
        }
        soundPool = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .build()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_STOP -> stop()
        }
        return START_NOT_STICKY
    }

    fun setListener(value: Listener?) {
        listener = value
    }

    // ---------- música ----------
    /** Carrega sem tocar. O pad da música anterior sai em fade-out. */
    fun load(newSong: Song, newSections: List<Section>) {
        halt()
        releasePads()
        release(music)
        release(loopPlayer)
        song = newSong
        sections = newSections.sortedBy { it.startMs }
        bpm = newSong.bpm.takeIf { it > 0 }?.coerceIn(20, 300) ?: 120
        virtualOffset = 0L
        pendingSeek = -1L
        anchorSection = 0

        music = if (newSong.hasAudio) prepare(File(newSong.path), looping = false) else null
        music?.setOnCompletionListener { finishSong() }
        music?.setOnSeekCompleteListener { pendingSeek = -1L }
        mixer.setVisible(MixerState.FX, music != null)

        mixer.setVisible(MixerState.LOOP, newSong.loopPath.isNotBlank())
        mixer.volume[MixerState.LOOP] = newSong.loopVolume.coerceIn(0, 100)
        val loopFile = stage.loop(newSong)
        loopPlayer = loopFile?.let { prepare(it, looping = true) }
        if (newSong.loopPath.isNotBlank() && loopPlayer == null) {
            listener?.onError("Loop não encontrado. Sincronize novamente.")
        }

        padKey = StageFiles.rootKey(newSong.key)
        loadPads()
        stage.click()?.let { file -> if (clickId == 0) clickId = soundPool?.load(file.absolutePath, 1) ?: 0 }
        applyMix()
        updateNotification()
        listener?.onPlaybackChanged(false)
    }

    fun unload() {
        halt()
        releasePads()
        release(music)
        release(loopPlayer)
        music = null
        loopPlayer = null
        song = null
        sections = emptyList()
    }

    private fun prepare(file: File, looping: Boolean): MediaPlayer? {
        val player = MediaPlayer()
        return runCatching {
            player.setDataSource(file.absolutePath)
            player.isLooping = looping
            player.prepare()
            player
        }.getOrElse {
            player.release()
            listener?.onError("Áudio indisponível: ${file.name}")
            null
        }
    }

    private fun release(player: MediaPlayer?) {
        runCatching { player?.release() }
    }

    fun duration(): Long {
        val known = runCatching { music?.duration?.toLong() ?: 0L }.getOrDefault(0L)
            .coerceAtLeast(song?.durationMs ?: 0L)
        if (known > 0L) return known
        return ((sections.lastOrNull()?.startMs ?: 0L) + 30_000L).coerceAtLeast(180_000L)
    }

    fun position(): Long {
        val player = music
        if (player != null) {
            if (pendingSeek >= 0) return pendingSeek
            return runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
        }
        val elapsed = if (playing) SystemClock.elapsedRealtime() - virtualStartedAt else 0L
        return (virtualOffset + elapsed).coerceAtMost(duration())
    }

    fun sectionIndexAt(positionMs: Long): Int =
        if (sections.isEmpty()) -1 else sections.indexOfLast { it.startMs <= positionMs }.coerceAtLeast(0)

    // ---------- transporte ----------
    fun play() {
        if (song == null || playing) return
        playing = true
        acquireWakeLock()
        startService(Intent(this, LiveAudioService::class.java))
        ensureForeground()
        padsOn = true
        pads.values.forEach { runCatching { it.start() } }
        val player = music
        if (player != null) {
            runCatching { player.start() }
        } else {
            if (virtualOffset >= duration()) virtualOffset = 0L
            virtualStartedAt = SystemClock.elapsedRealtime()
        }
        runCatching { loopPlayer?.start() }
        anchorSection = sectionIndexAt(position())
        nextBeatAt = SystemClock.uptimeMillis()
        handler.post(beat)
        handler.post(ticker)
        updateNotification()
        listener?.onPlaybackChanged(true)
    }

    /** Pausa a música, o loop e o click; o pad continua soando. */
    fun pause() {
        if (!playing) return
        halt()
        updateNotification()
        listener?.onPlaybackChanged(false)
    }

    private fun halt() {
        if (!playing) return
        virtualOffset = position()
        playing = false
        handler.removeCallbacks(beat)
        handler.removeCallbacks(ticker)
        runCatching { music?.pause() }
        runCatching { loopPlayer?.pause() }
    }

    /** Para tudo, volta ao início e encerra o pad com fade-out. */
    fun stop() {
        halt()
        seekTo(0L)
        runCatching { loopPlayer?.seekTo(0) }
        releasePads()
        loadPads()
        releaseWakeLock()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
        listener?.onPlaybackChanged(false)
    }

    private fun finishSong() {
        halt()
        seekTo(0L)
        updateNotification()
        listener?.onPlaybackChanged(false)
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0L, duration())
        anchorSection = sectionIndexAt(target)
        val player = music
        if (player != null) {
            pendingSeek = target
            runCatching { player.seekTo(target, MediaPlayer.SEEK_CLOSEST) }.onFailure { pendingSeek = -1L }
        } else {
            virtualOffset = target
            virtualStartedAt = SystemClock.elapsedRealtime()
        }
    }

    fun setLoopSection(value: Boolean) {
        loopSection = value
        anchorSection = sectionIndexAt(position())
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!playing) return
            val position = position()
            if (loopSection && anchorSection >= 0) {
                val start = sections.getOrNull(anchorSection)?.startMs ?: 0L
                val end = sections.getOrNull(anchorSection + 1)?.startMs ?: duration()
                if (position >= end - 60L) seekTo(start)
            } else {
                anchorSection = sectionIndexAt(position)
            }
            if (music == null && position >= duration()) {
                finishSong()
                return
            }
            handler.postDelayed(this, 50L)
        }
    }

    // ---------- click ----------
    private val beat = object : Runnable {
        override fun run() {
            if (!playing) return
            val level = mixer.gain(MixerState.CLICK)
            if (level > 0f) soundPool?.play(clickId, level, level, 1, 0, 1f)
            // Agenda pelo horário ideal para o andamento não atrasar aos poucos.
            nextBeatAt += 60_000L / bpm
            handler.postAtTime(this, nextBeatAt)
        }
    }

    fun changeBpm(delta: Int) {
        bpm = (bpm + delta).coerceIn(20, 300)
    }

    // ---------- pads ----------
    private fun loadPads() {
        val name = StageFiles.padName(padKey)
        MixerState.PADS.forEach { layer ->
            stage.pad(layer, name)?.let { file -> prepare(file, looping = true)?.let { pads[layer] = it } }
        }
        applyMix()
    }

    fun hasPad(layer: String) = layer in pads

    private fun releasePads() {
        padsOn = false
        val leaving = pads.toMap()
        pads.clear()
        leaving.forEach { (layer, player) ->
            if (runCatching { player.isPlaying }.getOrDefault(false)) fadeOut(layer, player) else release(player)
        }
    }

    private fun fadeOut(layer: String, player: MediaPlayer) {
        val startedAt = SystemClock.uptimeMillis()
        fadingPads[player] = layer to 1f
        handler.post(object : Runnable {
            override fun run() {
                if (player !in fadingPads) return
                val envelope = 1f - (SystemClock.uptimeMillis() - startedAt) / PAD_FADE_MS.toFloat()
                if (envelope <= 0f) {
                    fadingPads.remove(player)
                    release(player)
                    return
                }
                fadingPads[player] = layer to envelope
                setLevel(player, mixer.gain(layer) * envelope)
                handler.postDelayed(this, 40L)
            }
        })
    }

    /** Muda o tom só dos pads, com troca suave se estiverem soando. */
    fun shiftPadKey(delta: Int) {
        padKey = Transpose.shiftKey(padKey, delta)
        val resume = padsOn
        releasePads()
        loadPads()
        if (resume) {
            padsOn = true
            pads.values.forEach { runCatching { it.start() } }
        }
    }

    // ---------- mixer ----------
    fun setVolume(channel: String, percent: Int) {
        mixer.volume[channel] = percent.coerceIn(0, 100)
        if (channel != MixerState.LOOP) preferences.edit().putInt("${channel}_level", percent).apply()
        applyMix()
    }

    fun setMuted(channel: String, muted: Boolean) {
        mixer.setMuted(channel, muted)
        applyMix()
    }

    fun setSolo(channel: String, solo: Boolean) {
        mixer.setSolo(channel, solo)
        applyMix()
    }

    private fun setLevel(player: MediaPlayer?, level: Float) {
        runCatching { player?.setVolume(level, level) }
    }

    private fun applyMix() {
        setLevel(music, mixer.gain(MixerState.FX))
        setLevel(loopPlayer, mixer.gain(MixerState.LOOP))
        pads.forEach { (layer, player) -> setLevel(player, mixer.gain(layer)) }
        fadingPads.forEach { (player, state) -> setLevel(player, mixer.gain(state.first) * state.second) }
    }

    // ---------- notificação ----------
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
            if (playing) 2 else 3,
            Intent(this, LiveAudioService::class.java).setAction(if (playing) ACTION_PAUSE else ACTION_PLAY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, LiveAudioService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val section = sections.getOrNull(sectionIndexAt(position()))?.name
        val subtitle = buildString {
            if (playing) append("Ao vivo") else append("Pausado")
            if (section != null) append(" • ").append(section)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(song?.title ?: "Live Setlists")
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pausar" else "Continuar",
                playPause
            )
            .addAction(android.R.drawable.ic_media_pause, "Parar", stopIntent)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        playing = false
        release(music)
        release(loopPlayer)
        pads.values.forEach { release(it) }
        fadingPads.keys.forEach { release(it) }
        soundPool?.release()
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
        private const val PAD_FADE_MS = 3000L
    }
}
