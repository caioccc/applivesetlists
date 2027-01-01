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
        /** Tempo dentro do compasso, de 0 (tempo 1) em diante; -1 apaga o indicador. */
        fun onBeat(beat: Int) {}
        fun onStageStateChanged() {}
        /** A música parou (Stop ou fim), e não apenas pausou. */
        fun onStopped() {}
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
    /** Seção travada em loop; -1 = nenhuma. */
    var loopIndex = -1
        private set
    /** True quando FX e pads estão no fade de emergência (ou voltando por ele). */
    var faded = false
        private set
    var globalMix = false
        private set
    /** Tom que vai tocar (com transposição). O pad pode sustentar outro entre músicas. */
    var toneKey = "C"
        private set
    var transposeSteps = 0
        private set
    var beatsPerBar = 4
        private set
    var ramping = false
        private set
    val padsActive get() = padsOn && pads.isNotEmpty()
    var crossfadeMs: Long
        get() = preferences.getLong(KEY_CROSSFADE, 3000L)
        set(value) = preferences.edit().putLong(KEY_CROSSFADE, value.coerceIn(1000L, 5000L)).apply()

    private var sections: List<Section> = emptyList()
    private var music: MediaPlayer? = null
    private var loopPlayer: MediaPlayer? = null
    private val pads = mutableMapOf<String, MediaPlayer>()
    private val fadingPads = mutableMapOf<MediaPlayer, Pair<String, Float>>()
    private var padsOn = false

    private var soundPool: SoundPool? = null
    private var clickId = 0
    private var nextBeatAt = 0L
    private var beatCount = 0

    private var virtualOffset = 0L
    private var virtualStartedAt = 0L
    private var pendingSeek = -1L
    private var ramp = 1f // multiplicador do fade de emergência sobre FX e pads
    private var fadeLastTick = 0L
    private var factoryPreset = ""
    private var master = 1f // rampa: cai a zero antes do stop
    private var padIn = 1f // entrada suave no crossfade entre tons
    private var padHold = false // pad escolhido à mão, sustentado entre músicas
    private var padFromPreviousSong = false
    private var fadeClick = false // o Stop baixa também o click; a Rampa mantém

    private var foregroundStarted = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        globalMix = preferences.getBoolean(KEY_GLOBAL, false)
        MixerState.ALL.forEach { channel ->
            mixer.volume[channel] = preferences.getInt("${channel}_level", mixer.volume.getValue(channel))
            mixer.pan[channel] = preferences.getInt("${channel}_pan", 0)
        }
        factoryPreset = mixer.encode()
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
        val keepPad = padHold && padsOn
        if (!keepPad) releasePads() // antes de cancelar a rampa, para o pad não subir
        cancelRamp()
        release(music)
        release(loopPlayer)
        song = newSong
        sections = newSections.sortedBy { it.startMs }
        bpm = newSong.bpm.takeIf { it > 0 }?.coerceIn(20, 300) ?: 120
        virtualOffset = 0L
        pendingSeek = -1L
        loopIndex = -1
        resetFade()
        beatCount = 0
        listener?.onBeat(-1)
        listener?.onStageStateChanged()

        music = if (newSong.hasAudio) prepare(File(newSong.path), looping = false) else null
        music?.setOnCompletionListener { finishSong() }
        music?.setOnSeekCompleteListener { pendingSeek = -1L }
        mixer.setVisible(MixerState.FX, music != null)

        mixer.setVisible(MixerState.LOOP, newSong.loopPath.isNotBlank())
        loadPreset(newSong)
        val loopFile = stage.loop(newSong)
        loopPlayer = loopFile?.let { prepare(it, looping = true) }
        if (newSong.loopPath.isNotBlank() && loopPlayer == null) {
            listener?.onError("Loop não encontrado. Sincronize novamente.")
        }

        toneKey = StageFiles.rootKey(newSong.key)
        transposeSteps = 0
        beatsPerBar = preferences.getInt(signatureKey(newSong), 4)
        padFromPreviousSong = keepPad
        if (!keepPad) {
            padKey = toneKey
            loadPads()
        }
        stage.click()?.let { file -> if (clickId == 0) clickId = soundPool?.load(file.absolutePath, 1) ?: 0 }
        applyMix()
        updateNotification()
        listener?.onPlaybackChanged(false)
    }

    fun unload() {
        halt()
        cancelRamp()
        padHold = false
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
        keepAlive()
        // Pad herdado da música anterior: troca para o tom da nova com crossfade.
        if (padFromPreviousSong && padKey != toneKey) changePadKey(toneKey)
        padFromPreviousSong = false
        padHold = false
        startPadPlayers()
        beatCount = 0
        startTracks()
        nextBeatAt = SystemClock.uptimeMillis()
        handler.post(beat)
        updateNotification()
        listener?.onPlaybackChanged(true)
    }

    private fun keepAlive() {
        acquireWakeLock()
        startService(Intent(this, LiveAudioService::class.java))
        ensureForeground()
    }

    private fun startPadPlayers() {
        padsOn = true
        pads.values.forEach { runCatching { it.start() } }
        listener?.onStageStateChanged()
    }

    private fun startTracks() {
        val player = music
        if (player != null) {
            runCatching { player.start() }
        } else {
            if (virtualOffset >= duration()) virtualOffset = 0L
            virtualStartedAt = SystemClock.elapsedRealtime()
        }
        runCatching { loopPlayer?.start() }
        handler.post(ticker)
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
        listener?.onBeat(-1)
        runCatching { music?.takeIf { it.isPlaying }?.pause() }
        runCatching { loopPlayer?.takeIf { it.isPlaying }?.pause() }
    }

    /** Fade-out de tudo e então para. Tocar Stop de novo para na hora. */
    fun stop() {
        if (ramping && fadeClick || !playing && !padsOn) {
            hardStop()
            return
        }
        handler.removeCallbacks(rampStep)
        fadeClick = true
        ramping = true
        handler.post(rampStep)
        listener?.onStageStateChanged()
    }

    private fun hardStop() {
        loopIndex = -1
        listener?.onStageStateChanged()
        halt()
        seekTo(0L)
        runCatching { loopPlayer?.seekTo(0) }
        padHold = false
        releasePads() // antes de desfazer os fades, para o pad não voltar a subir
        resetFade()
        cancelRamp()
        padKey = toneKey
        loadPads()
        releaseWakeLock()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
        listener?.onPlaybackChanged(false)
        listener?.onStopped()
    }

    private fun finishSong() {
        // Loop na última seção: o MP3 terminou antes do salto, então recomeça a seção.
        if (playing && loopIndex >= 0 && loopIndex == sections.lastIndex) {
            jump(sections[loopIndex].startMs)
            runCatching { music?.start() }
            return
        }
        loopIndex = -1
        listener?.onStageStateChanged()
        halt()
        seekTo(0L)
        updateNotification()
        listener?.onPlaybackChanged(false)
        listener?.onStopped()
    }

    /** Salto pedido pelo músico: solta o loop se sair da seção. */
    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0L, duration())
        if (loopIndex >= 0 && sectionIndexAt(target) != loopIndex) {
            loopIndex = -1
            listener?.onStageStateChanged()
        }
        jump(target)
    }

    private fun jump(target: Long) {
        val player = music
        if (player != null) {
            pendingSeek = target
            runCatching { player.seekTo(target, MediaPlayer.SEEK_CLOSEST) }.onFailure { pendingSeek = -1L }
        } else {
            virtualOffset = target
            virtualStartedAt = SystemClock.elapsedRealtime()
        }
    }

    fun sectionEnd(index: Int): Long = sections.getOrNull(index + 1)?.startMs ?: duration()

    /**
     * Trava ou solta o loop de uma seção. Se a posição atual estiver fora dela,
     * salta para o início da seção ao travar.
     */
    fun toggleSectionLoop(index: Int) {
        val section = sections.getOrNull(index) ?: return
        loopIndex = if (loopIndex == index) -1 else index
        if (loopIndex >= 0) {
            val pos = position()
            if (pos < section.startMs || pos >= sectionEnd(index)) seekTo(section.startMs)
        }
        listener?.onStageStateChanged()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!playing) return
            val section = sections.getOrNull(loopIndex)
            if (section != null) {
                val margin = if (loopIndex == sections.lastIndex) 150L else 60L
                if (position() >= sectionEnd(loopIndex) - margin) {
                    // O loop salta sem reiniciar o click, para o andamento não quebrar.
                    jump(section.startMs)
                    handler.postDelayed(this, 50L)
                    return
                }
            }
            if (music == null && position() >= duration()) {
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
            val level = mixer.gain(MixerState.CLICK) * if (fadeClick) master else 1f
            if (level > 0f) {
                val (left, right) = mixer.stereo(MixerState.CLICK, level)
                soundPool?.play(clickId, left, right, 1, 0, 1f)
            }
            listener?.onBeat(beatCount % beatsPerBar)
            beatCount++
            // Agenda pelo horário ideal para o andamento não atrasar aos poucos.
            nextBeatAt += 60_000L / bpm
            handler.postAtTime(this, nextBeatAt)
        }
    }

    fun setBpm(value: Int) {
        bpm = value.coerceIn(20, 300)
        listener?.onStageStateChanged()
    }

    private fun signatureKey(value: Song) = "sig_" + value.syncId.ifBlank { value.id.toString() }

    fun setBeatsPerBar(value: Int) {
        val current = song ?: return
        beatsPerBar = value.coerceIn(2, 12)
        preferences.edit().putInt(signatureKey(current), beatsPerBar).apply()
        listener?.onStageStateChanged()
    }

    /** Tom com a transposição, mantendo o sufixo (ex.: F#m). */
    val displayKey: String
        get() = song?.key.orEmpty().let { if (transposeSteps == 0) it else Transpose.shiftKey(it, transposeSteps) }

    /** Transposição ao vivo: muda o tom exibido e o dos pads (o MP3 não é alterado). */
    fun setTranspose(steps: Int) {
        val current = song ?: return
        transposeSteps = steps.coerceIn(-11, 11)
        toneKey = StageFiles.rootKey(Transpose.shiftKey(StageFiles.rootKey(current.key), transposeSteps))
        padFromPreviousSong = false
        changePadKey(toneKey)
        listener?.onStageStateChanged()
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
        handler.removeCallbacks(padInStep)
        padsOn = false
        val leaving = pads.toMap()
        pads.clear()
        leaving.forEach { (layer, player) ->
            if (runCatching { player.isPlaying }.getOrDefault(false)) fadeOut(layer, player) else release(player)
        }
        padIn = 1f
    }

    private fun fadeOut(layer: String, player: MediaPlayer) {
        val startedAt = SystemClock.uptimeMillis()
        val start = ramp * master * padIn
        val length = crossfadeMs.toFloat()
        fadingPads[player] = layer to start
        handler.post(object : Runnable {
            override fun run() {
                if (player !in fadingPads) return
                val envelope = 1f - (SystemClock.uptimeMillis() - startedAt) / length
                if (envelope <= 0f) {
                    fadingPads.remove(player)
                    release(player)
                    return
                }
                fadingPads[player] = layer to start * envelope
                setLevel(player, layer, mixer.gain(layer) * start * envelope)
                handler.postDelayed(this, 40L)
            }
        })
    }

    private fun changePadKey(key: String) {
        if (key == padKey) return
        padKey = key
        val resume = padsOn
        releasePads()
        loadPads()
        if (resume) {
            fadeInPads()
            startPadPlayers()
        }
    }

    /** Pad contínuo escolhido no seletor: sustenta o ambiente, inclusive entre músicas. */
    fun startPad(key: String) {
        val wasOn = padsOn
        padFromPreviousSong = false
        changePadKey(StageFiles.rootKey(key))
        padHold = true
        if (!wasOn) {
            keepAlive()
            fadeInPads()
            startPadPlayers()
        }
    }

    fun stopPad() {
        padHold = false
        releasePads()
        loadPads()
        if (!playing) releaseWakeLock()
        listener?.onStageStateChanged()
    }

    private val padInStep = object : Runnable {
        override fun run() {
            padIn = (padIn + 40f / crossfadeMs).coerceAtMost(1f)
            applyMix()
            if (padIn < 1f) handler.postDelayed(this, 40L)
        }
    }

    private fun fadeInPads() {
        handler.removeCallbacks(padInStep)
        padIn = 0f
        applyMix()
        handler.post(padInStep)
    }

    // ---------- rampa ----------
    private val rampStep = object : Runnable {
        override fun run() {
            master = (master - 40f / RAMP_MS).coerceAtLeast(0f)
            applyMix()
            if (master > 0f) handler.postDelayed(this, 40L) else hardStop()
        }
    }

    /** Stop progressivo de FX, loop e pads; tocar de novo cancela e restaura o volume. */
    fun toggleRamp() {
        if (ramping) {
            cancelRamp()
            return
        }
        if (!playing && !padsOn) return
        ramping = true
        handler.post(rampStep)
        listener?.onStageStateChanged()
    }

    private fun cancelRamp() {
        val changed = ramping
        handler.removeCallbacks(rampStep)
        ramping = false
        fadeClick = false
        master = 1f
        applyMix()
        if (changed) listener?.onStageStateChanged()
    }

    // ---------- mixer ----------
    fun setVolume(channel: String, percent: Int) {
        mixer.volume[channel] = percent.coerceIn(0, 100)
        if (channel != MixerState.LOOP) preferences.edit().putInt("${channel}_level", percent).apply()
        applyMix()
        savePreset()
    }

    fun setMuted(channel: String, muted: Boolean) {
        mixer.setMuted(channel, muted)
        applyMix()
        savePreset()
    }

    fun setSolo(channel: String, solo: Boolean) {
        mixer.setSolo(channel, solo)
        applyMix()
        savePreset()
    }

    private fun presetKey(value: Song) = "mix_" + value.syncId.ifBlank { value.id.toString() }

    /** Música sem preset próprio usa o mix padrão (e o volume de loop do desktop). */
    private fun loadPreset(value: Song) {
        val base = preferences.getString(KEY_DEFAULT, null) ?: factoryPreset
        val own = if (globalMix) null else preferences.getString(presetKey(value), null)
        mixer.decode(own ?: base)
        if (own == null && !globalMix) mixer.volume[MixerState.LOOP] = value.loopVolume.coerceIn(0, 100)
        applyMix()
    }

    private fun savePreset() {
        val current = song ?: return
        val key = if (globalMix) KEY_DEFAULT else presetKey(current)
        preferences.edit().putString(key, mixer.encode()).apply()
    }

    fun useGlobalMix(value: Boolean) {
        if (globalMix == value) return
        globalMix = value
        preferences.edit().putBoolean(KEY_GLOBAL, value).apply()
        if (value) {
            savePreset()
        } else {
            song?.let { loadPreset(it) }
        }
        listener?.onStageStateChanged()
    }

    /** O mix atual passa a valer para as músicas que ainda não têm preset próprio. */
    fun saveAsDefaultMix() {
        preferences.edit().putString(KEY_DEFAULT, mixer.encode()).apply()
        if (globalMix) savePreset()
    }

    fun setPan(channel: String, pan: Int) {
        mixer.pan[channel] = pan.coerceIn(-1, 1)
        preferences.edit().putInt("${channel}_pan", mixer.panOf(channel)).apply()
        applyMix()
    }

    // ---------- fade de emergência ----------
    private val fadeStep = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val elapsed = (now - fadeLastTick).coerceIn(1L, 200L)
            fadeLastTick = now
            val step = elapsed / EMERGENCY_FADE_MS.toFloat()
            ramp = if (faded) (ramp - step).coerceAtLeast(0f) else (ramp + step).coerceAtMost(1f)
            applyMix()
            if (ramp > 0f && ramp < 1f) handler.postDelayed(this, 40L)
        }
    }

    /** Baixa FX e pads suavemente em ~1,5 s; uma segunda chamada os traz de volta. */
    fun toggleFade() {
        faded = !faded
        fadeLastTick = SystemClock.uptimeMillis()
        handler.removeCallbacks(fadeStep)
        handler.post(fadeStep)
        listener?.onStageStateChanged()
    }

    private fun resetFade() {
        val wasFaded = faded
        handler.removeCallbacks(fadeStep)
        faded = false
        ramp = 1f
        if (wasFaded) listener?.onStageStateChanged()
    }

    private fun setLevel(player: MediaPlayer?, channel: String, level: Float) {
        val (left, right) = mixer.stereo(channel, level)
        runCatching { player?.setVolume(left, right) }
    }

    private fun applyMix() {
        setLevel(music, MixerState.FX, mixer.gain(MixerState.FX) * ramp * master)
        setLevel(loopPlayer, MixerState.LOOP, mixer.gain(MixerState.LOOP) * master)
        pads.forEach { (layer, player) -> setLevel(player, layer, mixer.gain(layer) * ramp * master * padIn) }
        // Pads já saindo têm volume atualizado só pelo seu próprio fadeOut (evita oscilação ao resetar o fade).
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
        private const val RAMP_MS = 4000f
        private const val KEY_CROSSFADE = "pad_crossfade"
        private const val EMERGENCY_FADE_MS = 1500f
        private const val KEY_GLOBAL = "mix_global"
        private const val KEY_DEFAULT = "mix_default"
    }
}
