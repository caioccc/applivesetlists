package com.livesetlists.nativeapp

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.IOException
import java.util.Locale

class PadsLoopsScreen(context: Context) : LinearLayout(context) {
    private val preferences: SharedPreferences =
        context.getSharedPreferences("pads_loops_preferences", Context.MODE_PRIVATE)
    private val selectedOneShotsKey = "selected_one_shots"
    private val selectedLoopKey = "selected_loop"
    private var initialSelectionShown = false
    private data class Layer(
        val title: String,
        val folder: String,
        var volume: Float = 0.85f,
        var active: Boolean = true,
        var player: MediaPlayer? = null
    )

    private val layers = listOf(
        Layer("Shimmer (L1)", "shimmer_pads"),
        Layer("Guitar (L2)", "guitar_pads"),
        Layer("Custom (L3)", "pads_cont")
    )
    private val keys = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val padFiles = mutableMapOf<String, Map<String, String>>()
    private val loopFiles = mutableListOf<String>()
    private val oneShotFiles = mutableListOf<String>()
    private var loopPlayer: MediaPlayer? = null
    private var loopVolume = 0.8f
    private var padVolume = 1f
    private var oneShotVolume = 1f
    private var padMuted = false
    private var loopMuted = false
    private var oneShotsMuted = false
    private var loopPlaying = false
    private var loopSyncEnabled = false
    private var selectedLoopPath: String? = null
    private var songLoopPath: String? = null
    private var followingPlayback = false
    private val selectedOneShotPaths = mutableListOf<String>()
    private var previewPlayer: MediaPlayer? = null
    private var activePadButton: TextView? = null
    private var activePadKey: String? = null
    private val padButtons = mutableMapOf<String, TextView>()
    private var padPlaybackGeneration = 0
    private var padPlayersRemaining = 0
    private var soundPool: SoundPool? = null
    private val sounds = mutableMapOf<String, Int>()
    private val loadedSoundIds = mutableSetOf<Int>()
    private val pendingSoundButtons = mutableMapOf<Int, MutableList<TextView>>()
    private val streams = mutableSetOf<Int>()

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.BG)
        loadCatalog()
        build()
    }

    fun maybeShowInitialSelection() {
        if (initialSelectionShown || preferences.getBoolean("one_shots_configured", false)) return
        initialSelectionShown = true
        post { showOneShotSelection() }
    }

    fun openOneShotSettings() {
        initialSelectionShown = true
        showOneShotSelection()
    }

    /** Aplica o loop da música aberta sem alterar a preferência global do tablet. */
    fun setSongLoop(path: String, volume: Int) {
        val match = path.takeIf { it.isNotBlank() }?.let { wanted -> loopFiles.firstOrNull { it == wanted } }
        if (path.isNotBlank() && match == null) toast("Loop da música não está no app: ${path.substringAfterLast('/')}")
        stopLoop()
        followingPlayback = false
        songLoopPath = match
        selectedLoopPath = match
            ?: preferences.getString(selectedLoopKey, null)?.takeIf { it in loopFiles }
            ?: loopFiles.firstOrNull()
        if (match != null) loopVolume = volume.coerceIn(0, 100) / 100f
        refreshContent()
    }

    /** Liga e desliga o loop da música junto com o player. */
    fun followPlayback(playing: Boolean) {
        if (playing == followingPlayback) return
        followingPlayback = playing
        if (songLoopPath == null) return
        if (playing) playLoop() else stopLoop()
    }

    fun stopAll() {
        padPlaybackGeneration += 1
        layers.forEach { layer ->
            runCatching { layer.player?.stop() }
            runCatching { layer.player?.release() }
            layer.player = null
        }
        activePadButton?.background = defaultButtonBackground()
        activePadButton = null
        activePadKey = null
        stopLoop()
        streams.forEach { stream -> soundPool?.stop(stream) }
        streams.clear()
    }

    fun release() {
        stopAll()
        loopPlayer?.release()
        loopPlayer = null
        soundPool?.release()
        soundPool = null
        loadedSoundIds.clear()
        pendingSoundButtons.clear()
        previewPlayer?.release()
        previewPlayer = null
        streams.clear()
    }

    fun showOneShotSelection(onConfirmed: () -> Unit = {}) {
        val dialog = Dialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(16f), context.dp(12f), context.dp(16f), context.dp(18f))
            background = context.rounded(Palette.SURFACE, 22f, Palette.BORDER)
        }
        sheet.addView(title("Selecionar One-Shots", 21f))
        sheet.addView(title("Escolha até 16 espaços. Use prévia para ouvir antes de confirmar.", 12f))
        val slots = title("", 12f).apply { setTextColor(Palette.ACCENT) }
        sheet.addView(slots)
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val scroll = ScrollView(context).apply { addView(list) }
        sheet.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val confirm = button("CONFIRMAR SELEÇÃO", 14f) {
            previewPlayer?.release()
            previewPlayer = null
            dialog.dismiss()
            preferences.edit()
                .putStringSet(selectedOneShotsKey, selectedOneShotPaths.toSet())
                .putBoolean("one_shots_configured", true)
                .apply()
            rebuildOneShotGrid()
            onConfirmed()
        }
        sheet.addView(confirm, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(52f))

        fun render() {
            slots.text = "Selecionados: ${selectedOneShotPaths.size}/16"
            list.removeAllViews()
            oneShotFiles.forEach { path ->
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(8f), context.dp(5f), context.dp(8f), context.dp(5f))
                }
                val selected = path in selectedOneShotPaths
                val name = title(sampleName(path), 12f).apply {
                    setTextColor(if (selected) Palette.ACCENT else Palette.TEXT)
                }
                row.addView(name, LinearLayout.LayoutParams(0, context.dp(48f), 1f))
                row.addView(button("PRÉVIA", 10f) { preview(path) }, LinearLayout.LayoutParams(context.dp(86f), context.dp(44f)))
                row.addView(button(if (selected) "REMOVER" else "ADICIONAR", 10f) {
                    if (path in selectedOneShotPaths) {
                        selectedOneShotPaths.remove(path)
                    } else if (selectedOneShotPaths.size < 16) {
                        selectedOneShotPaths += path
                    } else {
                        toast("O limite é de 16 one-shots")
                    }
                    render()
                }, LinearLayout.LayoutParams(context.dp(100f), context.dp(44f)))
                list.addView(row)
            }
        }
        render()
        dialog.setOnDismissListener { previewPlayer?.release(); previewPlayer = null }
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.72f }
            setLayout((context.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                (context.resources.displayMetrics.heightPixels * 0.82f).toInt())
        }
    }

    private fun preview(path: String) {
        previewPlayer?.release()
        previewPlayer = createPlayer(path, 1f, false)
    }

    private fun showPadSelection() {
        val dialog = Dialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(18f), context.dp(16f), context.dp(18f), context.dp(18f))
            background = context.rounded(Palette.SURFACE, 22f, Palette.BORDER)
        }
        sheet.addView(title("Selecionar Pad", 22f))
        sheet.addView(title("Escolha o tom para as camadas ativas.", 12f))
        val grid = LinearLayout(context).apply { orientation = VERTICAL }
        keys.chunked(3).forEach { rowKeys ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            rowKeys.forEach { key ->
                val padButton = button(key, 18f) {
                    playPad(key, padButtons[key] ?: it)
                    dialog.dismiss()
                }
                row.addView(padButton, LinearLayout.LayoutParams(0, context.dp(68f), 1f).apply {
                    setMargins(context.dp(5f), context.dp(5f), context.dp(5f), context.dp(5f))
                })
            }
            grid.addView(row)
        }
        sheet.addView(grid)
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.72f }
            setLayout((context.resources.displayMetrics.widthPixels * 0.72f).toInt(),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun showLoopSelection() {
        val dialog = Dialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(18f), context.dp(16f), context.dp(18f), context.dp(18f))
            background = context.rounded(Palette.SURFACE, 22f, Palette.BORDER)
        }
        sheet.addView(title("Selecionar Loop", 22f))
        sheet.addView(title("Escolha um loop. Use PRÉVIA para ouvir antes de confirmar.", 12f))
        val selectedLabel = title("", 12f).apply { setTextColor(Palette.ACCENT) }
        sheet.addView(selectedLabel)
        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(list)
        }
        sheet.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val confirm = button("CONFIRMAR LOOP", 14f) {
            dialog.dismiss()
            refreshContent()
        }
        sheet.addView(confirm, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(56f))

        fun render() {
            selectedLabel.text = selectedLoopPath?.let { "Selecionado: ${loopName(it)}" } ?: "Nenhum loop selecionado"
            list.removeAllViews()
            loopFiles.forEach { path ->
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(8f), context.dp(5f), context.dp(8f), context.dp(5f))
                    background = context.rounded(
                        if (path == selectedLoopPath) Palette.ACCENT_DARK else Palette.SURFACE_RAISED,
                        14f,
                        if (path == selectedLoopPath) Palette.ACCENT else Palette.BORDER
                    )
                }
                row.addView(title(loopName(path), 12f), LinearLayout.LayoutParams(0, context.dp(54f), 1f))
                row.addView(button("PRÉVIA", 11f) { preview(path) },
                    LinearLayout.LayoutParams(context.dp(92f), context.dp(48f)))
                row.setOnClickListener {
                    selectedLoopPath = path
                            preferences.edit().putString(selectedLoopKey, path).apply()
                            render()
                }
                val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(64f))
                params.setMargins(0, context.dp(4f), 0, context.dp(4f))
                list.addView(row, params)
            }
        }
        render()
        dialog.setOnDismissListener { previewPlayer?.release(); previewPlayer = null }
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.72f }
            setLayout((context.resources.displayMetrics.widthPixels * 0.88f).toInt(),
                (context.resources.displayMetrics.heightPixels * 0.82f).toInt())
        }
    }

    private fun refreshContent() {
        val root = getChildAt(0) as? ScrollView ?: return
        val body = root.getChildAt(0) as? LinearLayout ?: return
        if (body.childCount < 2) return
        body.removeViewAt(1)
        body.addView(buildLoops(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(8f)
        })
    }

    private fun rebuildOneShotGrid() {
        val root = getChildAt(0) as? ScrollView ?: return
        val body = root.getChildAt(0) as? LinearLayout ?: return
        body.removeViews(1, body.childCount - 1)
        body.addView(buildLoops(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(8f)
        })
    }

    private fun loadCatalog() {
        layers.forEach { layer ->
            padFiles[layer.folder] = assetFiles("sounds/${layer.folder}")
                .filter { isAudio(it) }
                .associateBy { keyFor(it) }
        }
        loopFiles += assetFiles("sounds/loops").filter { isAudio(it) }
        oneShotFiles += assetFiles("sounds/drum_pads").filter { isAudio(it) }
        val savedLoop = preferences.getString(selectedLoopKey, null)
        selectedLoopPath = savedLoop?.takeIf { it in loopFiles } ?: loopFiles.firstOrNull()
        preferences.getStringSet(selectedOneShotsKey, emptySet())?.let { saved ->
            selectedOneShotPaths += oneShotFiles.filter { it in saved }.take(16)
        }
    }

    private fun assetFiles(path: String): List<String> {
        val result = mutableListOf<String>()
        fun visit(folder: String) {
            val entries = try {
                context.assets.list(folder)?.toList().orEmpty()
            } catch (_: IOException) {
                emptyList()
            }
            entries.forEach { entry ->
                val child = "$folder/$entry"
                val children = try { context.assets.list(child)?.toList().orEmpty() } catch (_: IOException) { emptyList() }
                if (children.isEmpty()) result += child else visit(child)
            }
        }
        visit(path)
        return result
    }

    private fun isAudio(path: String) =
        path.endsWith(".wav", true) || path.endsWith(".mp3", true) || path.endsWith(".m4a", true)

    private fun keyFor(path: String): String {
        val name = path.substringAfterLast('/').substringBeforeLast('.').lowercase(Locale.ROOT)
            .removePrefix("shimmer_")
            .removePrefix("guitar_")
            .removePrefix("custom_")
        return when (name.replace("-", "_")) {
            "csus", "csharp", "c_sharp", "c#" -> "c#"
            "dsus", "dsharp", "d_sharp", "d#" -> "d#"
            "fsus", "fsharp", "f_sharp", "f#" -> "f#"
            "gsus", "gsharp", "g_sharp", "g#" -> "g#"
            "asus", "asharp", "a_sharp", "a#" -> "a#"
            else -> name.substringBefore("_").replace("sharp", "#")
        }
    }

    private fun build() {
        val scroll = ScrollView(context).apply { isFillViewport = true }
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(12f), context.dp(8f), context.dp(12f), context.dp(16f))
        }
        val loops = buildLoops()
        body.addView(loops, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scroll.addView(body)
        addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun buildPads(): View {
        val panel = LinearLayout(context).apply { orientation = VERTICAL; asCard(Palette.SURFACE, 18f) }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(title("PADS MIXER • LAYERS"), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("⚙", 20f) { showPadSelection() },
            LinearLayout.LayoutParams(context.dp(54f), context.dp(50f)))
        panel.addView(header)
        val grid = LinearLayout(context).apply { orientation = VERTICAL }
        keys.chunked(4).forEach { rowKeys ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            rowKeys.forEach { key ->
                val button = button(key, 18f) { playPad(key, it) }
                padButtons[key] = button
                row.addView(button, LinearLayout.LayoutParams(0, context.dp(72f), 1f).apply {
                    setMargins(context.dp(4f), context.dp(4f), context.dp(4f), context.dp(4f))
                })
            }
            grid.addView(row)
        }
        panel.addView(grid)
        panel.addView(button("PAD: ATIVO", 12f) {
            padMuted = !padMuted
            it.text = if (padMuted) "PAD: MUDO" else "PAD: ATIVO"
            it.background = context.rounded(if (padMuted) Palette.SURFACE_SOFT else Palette.ACCENT_DARK, 14f)
            layers.forEach(::applyLayerVolume)
        }, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(52f))
        layers.forEach { layer ->
            panel.addView(layerCard(layer), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(10f)
            })
        }
        panel.addView(button("FADE OUT GLOBAL • 3s", 13f) { fadeOut() }.apply {
            background = context.rounded(Palette.DANGER, 14f)
            setTextColor(Palette.TEXT)
        }, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(58f))
        return panel
    }

    private fun layerCard(layer: Layer): View {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(14f), context.dp(10f), context.dp(14f), context.dp(10f))
            asCard(Palette.SURFACE_RAISED, 14f)
        }
        val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(title(layer.title, 15f), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val active = button(if (layer.active) "ATIVO" else "MUDO", 11f) {
            layer.active = !layer.active
            it.text = if (layer.active) "ATIVO" else "MUDO"
            it.background = context.rounded(if (layer.active) Palette.ACCENT_DARK else Palette.SURFACE_SOFT, 50f)
            applyLayerVolume(layer)
        }
        header.addView(active)
        card.addView(header)
        val seek = SeekBar(context).apply {
            max = 100
            progress = (layer.volume * 100).toInt()
            minHeight = context.dp(52f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    layer.volume = value / 100f
                    applyLayerVolume(layer)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        card.addView(seek)
        return card
    }

    private fun applyLayerVolume(layer: Layer) {
        val volume = if (padMuted || !layer.active) 0f else layer.volume * padVolume
        layer.player?.setVolume(volume, volume)
    }

    private fun buildLoops(): View {
        val panel = LinearLayout(context).apply { orientation = VERTICAL; asCard(Palette.SURFACE, 18f) }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(title("LOOPS & SAMPLES"), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("⚙", 20f) { openOneShotSettings() },
            LinearLayout.LayoutParams(context.dp(54f), context.dp(50f)))
        panel.addView(header)
        val selectedLoopLabel = title(
            selectedLoopPath?.let { "Loop atual: ${loopName(it)}" } ?: "Nenhum loop selecionado",
            13f
        ).apply { setTextColor(Palette.ACCENT) }
        panel.addView(selectedLoopLabel)
        panel.addView(button("SELECIONAR LOOP (${loopFiles.size})", 13f) {
            showLoopSelection()
        }, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(58f))
        panel.addView(spaceView(8f))
        val loopButtons = LinearLayout(context).apply { orientation = HORIZONTAL }
        loopButtons.addView(button("PLAY LOOP", 14f) { playLoop() }, LinearLayout.LayoutParams(0, context.dp(64f), 1f).apply {
            marginEnd = context.dp(6f)
        })
        loopButtons.addView(button("STOP", 14f) { stopLoop() }, LinearLayout.LayoutParams(0, context.dp(64f), 1f).apply {
            marginStart = context.dp(6f)
        })
        panel.addView(loopButtons, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(70f))
        panel.addView(spaceView(8f))
        panel.addView(button("SYNC BPM: OFF", 12f) {
            loopSyncEnabled = !loopSyncEnabled
            it.text = "SYNC BPM: ${if (loopSyncEnabled) "ON" else "OFF"}"
        }, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(58f))
        val loopSeek = SeekBar(context).apply {
            max = 100
            progress = (loopVolume * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { loopVolume = value / 100f; loopPlayer?.setVolume(loopVolume, loopVolume) }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        panel.addView(loopSeek, LinearLayout.LayoutParams.MATCH_PARENT, context.dp(58f))
        panel.addView(spaceView(4f))
        panel.addView(channelCard("LOOP", loopVolume, loopMuted) { volume, muted ->
            loopVolume = volume
            loopMuted = muted
            loopPlayer?.setVolume(if (loopMuted) 0f else loopVolume, if (loopMuted) 0f else loopVolume)
        })
        panel.addView(spaceView(10f))
        panel.addView(title("TRIGGER / ONE-SHOT", 13f))
        panel.addView(title("Toque nos botões para disparar quantos efeitos quiser", 11f))
        val samples = selectedOneShotPaths
        val sampleGrid = LinearLayout(context).apply { orientation = VERTICAL }
        samples.chunked(3).forEach { rowSamples ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            rowSamples.forEach { path ->
                val sampleButton = button(sampleName(path), 12f) {
                    trigger(path, it)
                }
                row.addView(sampleButton, LinearLayout.LayoutParams(0, context.dp(70f), 1f).apply {
                    setMargins(context.dp(4f), context.dp(4f), context.dp(4f), context.dp(4f))
                })
            }
            sampleGrid.addView(row)
        }
        panel.addView(sampleGrid)
        panel.addView(channelCard("ONE-SHOTS", oneShotVolume, oneShotsMuted) { volume, muted ->
            oneShotVolume = volume
            oneShotsMuted = muted
        })
        return panel
    }

    private fun channelCard(name: String, initialVolume: Float, initialMuted: Boolean, onChanged: (Float, Boolean) -> Unit): View {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(12f), context.dp(6f), context.dp(12f), context.dp(6f))
            asCard(Palette.SURFACE_RAISED, 14f)
        }
        val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(title("$name • VOLUME", 12f), LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        lateinit var seek: SeekBar
        val mute = button(if (initialMuted) "MUDO" else "ATIVO", 11f) {
            val muted = it.text == "ATIVO"
            it.text = if (muted) "MUDO" else "ATIVO"
            it.background = context.rounded(if (muted) Palette.SURFACE_SOFT else Palette.ACCENT_DARK, 50f)
            onChanged(seek.progress / 100f, muted)
        }
        header.addView(mute)
        card.addView(header)
        seek = SeekBar(context).apply {
            max = 100
            progress = (initialVolume * 100).toInt()
            minHeight = context.dp(38f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { onChanged(value / 100f, mute.text == "MUDO") }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        card.addView(seek)
        return card
    }

    private fun refreshLoopButtons(container: LinearLayout) {
        fun update(view: View) {
            val button = view as? TextView ?: return
            val selected = button.tag == selectedLoopPath
            button.background = context.rounded(
                if (selected) Palette.ACCENT_DARK else Palette.SURFACE_SOFT,
                14f,
                if (selected) Palette.ACCENT else Palette.BORDER,
                1f
            )
            button.setTextColor(if (selected) Palette.TEXT else Palette.TEXT_DIM)
        }
        for (index in 0 until container.childCount) {
            val child = container.getChildAt(index)
            if (child is TextView) update(child)
            else if (child is LinearLayout) {
                for (buttonIndex in 0 until child.childCount) update(child.getChildAt(buttonIndex))
            }
        }
    }

    private fun loopName(path: String) = path.substringAfterLast('/').substringBeforeLast('.')
        .replace(Regex("\\s+"), " ").take(32)

    private fun sampleName(path: String) = path.substringAfterLast('/').substringBeforeLast('.')
        .replace(Regex("\\s+"), " ").take(18)

    private fun playPad(key: String, button: TextView) {
        padPlaybackGeneration += 1
        val generation = padPlaybackGeneration
        val oldPlayers = layers.mapNotNull { layer ->
            layer.player?.let { player ->
                player to (if (padMuted || !layer.active) 0f else layer.volume * padVolume)
            }
        }
        if (activePadKey == key && oldPlayers.isNotEmpty()) {
            activePadButton?.background = defaultButtonBackground()
            activePadKey = null
            activePadButton = null
            fadePlayers(oldPlayers, emptyList()) {
                layers.forEach { it.player = null }
            }
            return
        }
        activePadButton?.background = defaultButtonBackground()
        activePadButton = button
        activePadKey = key
        button.background = activeButtonBackground()
        padPlayersRemaining = 0
        val newPlayers = mutableListOf<Triple<Layer, MediaPlayer, Float>>()
        layers.filter { it.active }.forEach { layer ->
            val path = padFiles[layer.folder]?.get(key.lowercase(Locale.ROOT))
            if (path == null) {
                toast("${layer.title}: tom $key não encontrado")
                return@forEach
            }
            padPlayersRemaining += 1
            val player = createPlayer(
                path,
                0f,
                false
            ) {
                if (generation == padPlaybackGeneration) {
                    padPlayersRemaining -= 1
                    if (padPlayersRemaining <= 0) {
                        activePadButton?.background = defaultButtonBackground()
                        activePadButton = null
                    }
                }
            }
            if (player == null) {
                padPlayersRemaining -= 1
            } else {
                newPlayers += Triple(layer, player, if (padMuted) 0f else layer.volume * padVolume)
            }
        }
        fadePlayers(oldPlayers, newPlayers) {
            layers.forEach { layer ->
                layer.player = newPlayers.firstOrNull { it.first == layer }?.second
            }
            if (newPlayers.isEmpty()) {
                activePadButton?.background = defaultButtonBackground()
                activePadButton = null
                activePadKey = null
            }
        }
    }

    private fun fadePlayers(
        oldPlayers: List<Pair<MediaPlayer, Float>>,
        newPlayers: List<Triple<Layer, MediaPlayer, Float>>,
        onEnd: () -> Unit
    ) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            addUpdateListener { animation ->
                val progress = animation.animatedValue as Float
                oldPlayers.forEach { (player, volume) ->
                    val level = volume * (1f - progress)
                    player.setVolume(level, level)
                }
                newPlayers.forEach { (_, player, volume) ->
                    val level = volume * progress
                    player.setVolume(level, level)
                }
            }
            doOnEnd {
                oldPlayers.forEach { (player, _) ->
                    runCatching { player.stop() }
                    player.release()
                }
                onEnd()
            }
            start()
        }
    }

    private fun playLoop() {
        val path = selectedLoopPath ?: run { toast("Nenhum loop encontrado em assets/sounds/loops"); return }
        stopLoop()
        loopPlayer = createPlayer(path, if (loopMuted) 0f else loopVolume, true)
        loopPlaying = true
    }

    private fun stopLoop() {
        loopPlaying = false
        loopPlayer?.stop()
        loopPlayer?.release()
        loopPlayer = null
    }

    private fun createPlayer(path: String, volume: Float, looping: Boolean, onFinished: () -> Unit = {}): MediaPlayer? {
        return try {
            val localPath = materializeAsset(path)
            MediaPlayer().apply {
                setDataSource(localPath)
                isLooping = looping
                setVolume(volume, volume)
                setOnCompletionListener {
                    if (!looping) release()
                    onFinished()
                }
                setOnErrorListener { player, _, _ ->
                    player.release()
                    onFinished()
                    true
                }
                prepare()
                start()
            }
        } catch (error: Exception) {
            toast("Falha ao carregar áudio: ${path.substringAfterLast('/')}")
            null
        }
    }

    private fun materializeAsset(path: String): String {
        val target = java.io.File(context.cacheDir, "audio-cache/${path.replace('/', '_')}")
        if (!target.exists() || target.length() == 0L) {
            target.parentFile?.mkdirs()
            context.assets.open(path).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return target.absolutePath
    }

    private fun trigger(path: String, button: TextView) {
        button.background = activeButtonBackground()
        fun resetButton() { button.background = defaultButtonBackground() }
        try {
            if (soundPool == null) {
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                soundPool = SoundPool.Builder().setMaxStreams(32).setAudioAttributes(attributes).build().apply {
                    setOnLoadCompleteListener { _, soundId, status ->
                        if (status != 0) return@setOnLoadCompleteListener
                        loadedSoundIds += soundId
                        pendingSoundButtons.remove(soundId).orEmpty().forEach { pendingButton ->
                            if (!oneShotsMuted) soundPool?.play(soundId, oneShotVolume, oneShotVolume, 1, 0, 1f)
                            postDelayed({ pendingButton.background = defaultButtonBackground() }, 800L)
                        }
                    }
                }
            }
            val id = sounds[path]
            if (id == null) {
                val loadedId = context.assets.openFd(path).use { soundPool!!.load(it, 1) }
                sounds[path] = loadedId
                pendingSoundButtons.getOrPut(loadedId) { mutableListOf() }.add(button)
            } else if (loadedSoundIds.contains(id)) {
                if (!oneShotsMuted) soundPool?.play(id, oneShotVolume, oneShotVolume, 1, 0, 1f)
                postDelayed(::resetButton, 800L)
            } else {
                pendingSoundButtons.getOrPut(id) { mutableListOf() }.add(button)
            }
        } catch (error: Exception) {
            resetButton()
            toast("Falha ao disparar sample: ${path.substringAfterLast('/')}")
        }
    }

    private fun fadeOut() {
        val players = layers.mapNotNull { it.player } + listOfNotNull(loopPlayer)
        if (players.isEmpty()) return
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 3000L
            addUpdateListener { animation ->
                val factor = animation.animatedValue as Float
                layers.forEach {
                    val volume = if (padMuted) 0f else it.volume * padVolume * factor
                    it.player?.setVolume(volume, volume)
                }
                val loopFadeVolume = if (loopMuted) 0f else loopVolume * factor
                loopPlayer?.setVolume(loopFadeVolume, loopFadeVolume)
            }
            doOnEnd {
                players.forEach { it.stop(); it.release() }
                layers.forEach { it.player = null }
                loopPlayer = null
                loopPlaying = false
            }
            start()
        }
    }

    private fun title(value: String, size: Float = 17f) = TextView(context).apply {
        text = value
        setTextColor(Palette.TEXT)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(context.dp(12f), context.dp(12f), context.dp(12f), context.dp(8f))
    }

    private fun spaceView(heightDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            context.dp(heightDp)
        )
    }

    private fun button(value: String, size: Float, action: (TextView) -> Unit) = TextView(context).apply {
        text = value
        gravity = Gravity.CENTER
        setTextColor(Palette.TEXT)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = defaultButtonBackground()
        isClickable = true
        setOnClickListener { action(this) }
    }

    private fun defaultButtonBackground() = context.rounded(Palette.SURFACE_SOFT, 14f, Palette.BORDER)

    private fun activeButtonBackground() = context.rounded(Palette.ACCENT_DARK, 14f, Palette.ACCENT, 1f)

    private fun toast(message: String) {
        post { android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show() }
    }

    private fun ValueAnimator.doOnEnd(action: () -> Unit) = addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) = action()
    })
}
