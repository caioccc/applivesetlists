package com.livesetlists.nativeapp

import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

private fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
private fun Context.line() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

private fun Context.key(label: String, size: Float = 16f, action: () -> Unit): TextView =
    text(label, size, bold = true).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        background = rounded(Palette.SURFACE_RAISED, 10f, Palette.BORDER)
        clickable(this) { action() }
    }

private fun TextView.highlight(on: Boolean) {
    background = context.rounded(
        if (on) Palette.ACCENT else Palette.SURFACE_RAISED, 10f, if (on) Palette.ACCENT else Palette.BORDER
    )
    setTextColor(if (on) Palette.BG else Palette.TEXT)
}

private fun Context.dialog(title: String, content: View): AlertDialog.Builder =
    AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(content) })

/** AJUSTAR: transposição, andamento, compasso. Só vale após Aplicar. */
fun showAdjustDialog(context: Context, live: LiveAudioService) {
    val song = live.song ?: return
    var steps = live.transposeSteps
    var bpm = live.bpm
    var beats = live.beatsPerBar
    val taps = mutableListOf<Long>()
    val renders = mutableListOf<() -> Unit>()
    fun render() = renders.forEach { it() }

    val layout = context.column().apply {
        setPadding(context.dp(20f), context.dp(8f), context.dp(20f), context.dp(8f))
    }
    fun heading(value: String) = layout.addView(
        context.text(value, 13f, Palette.TEXT_DIM, true),
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(12f); bottomMargin = context.dp(6f) }
    )
    fun stepper(value: () -> String, change: (Int) -> Unit, extra: View? = null) {
        val row = context.line()
        val shown = context.text("", 30f, Palette.ACCENT, true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }
        renders += { shown.text = value() }
        val size = context.dp(56f)
        row.addView(context.key("−", 24f) { change(-1); render() }, LinearLayout.LayoutParams(size, size))
        row.addView(shown, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(context.key("+", 24f) { change(1); render() }, LinearLayout.LayoutParams(size, size))
        if (extra != null) {
            row.addView(extra, LinearLayout.LayoutParams(context.dp(120f), size).apply { marginStart = context.dp(10f) })
        }
        layout.addView(row)
    }

    heading("TRANSPOSIÇÃO DE TOM • original ${song.originalKey.ifBlank { song.key.ifBlank { "—" } }}")
    stepper({
        val key = if (steps == 0) song.key else Transpose.shiftKey(song.key, steps)
        "${key.ifBlank { "—" }}  (${if (steps > 0) "+" else ""}$steps)"
    }, { steps = (steps + it).coerceIn(-11, 11) })
    layout.addView(context.text("Muda o tom dos pads. O MP3 não é transposto.", 12f, Palette.MUTED))

    heading("TEMPO (BPM)")
    val tap = context.key("TAP TEMPO") {
        val now = SystemClock.elapsedRealtime()
        if (taps.isNotEmpty() && now - taps.last() > 2500L) taps.clear()
        taps += now
        if (taps.size > 5) taps.removeAt(0)
        if (taps.size >= 2) {
            bpm = (60_000L * (taps.size - 1) / (taps.last() - taps.first()).coerceAtLeast(1L)).toInt().coerceIn(20, 300)
            render()
        }
    }
    stepper({ "$bpm" }, { bpm = (bpm + it).coerceIn(20, 300) }, tap)

    heading("FÓRMULA DE COMPASSO")
    val signatures = context.line()
    StageHeader.SIGNATURES.forEach { (count, label) ->
        val option = context.key(label) { beats = count; render() }
        renders += { option.highlight(beats == count) }
        signatures.addView(option, LinearLayout.LayoutParams(0, context.dp(52f), 1f).apply { marginEnd = context.dp(8f) })
    }
    layout.addView(signatures)

    layout.addView(context.key("Resetar para original") {
        steps = 0
        bpm = song.bpm.takeIf { it > 0 } ?: 120
        beats = 4
        render()
    }, LinearLayout.LayoutParams(-1, context.dp(48f)))
    render()

    context.dialog("AJUSTAR • Tom & BPM", layout)
        .setNegativeButton("Fechar", null)
        .setPositiveButton("APLICAR") { _, _ ->
            // A música pode ter sido trocada (fim ou controle externo) com o diálogo aberto.
            if (live.song?.id != song.id) return@setPositiveButton
            if (steps != live.transposeSteps) live.setTranspose(steps)
            live.setBpm(bpm)
            live.setBeatsPerBar(beats)
        }
        .show()
}

/** Pads contínuos: tom, camadas, tempo de transição e parada suave. */
fun showPadDialog(context: Context, live: LiveAudioService, onChange: () -> Unit) {
    val songKey = StageFiles.rootKey(live.toneKey)
    val renders = mutableListOf<() -> Unit>()
    fun render() {
        renders.forEach { it() }
        onChange()
    }
    val layout = context.column().apply {
        setPadding(context.dp(20f), context.dp(8f), context.dp(20f), context.dp(8f))
    }
    layout.addView(context.text("Toque um tom para sustentar o ambiente entre as músicas", 13f, Palette.TEXT_DIM))

    val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    names.chunked(6).forEach { group ->
        val row = context.line()
        group.forEach { name ->
            val root = StageFiles.rootKey(name)
            val option = context.key(name, 22f) { live.startPad(root); render() }
            renders += {
                val active = live.padsActive && live.padKey == root
                option.highlight(active)
                option.text = when {
                    active -> "$name\nATIVO"
                    root == songKey -> "$name\nda música"
                    else -> name
                }
            }
            row.addView(option, LinearLayout.LayoutParams(0, context.dp(72f), 1f).apply { marginEnd = context.dp(8f) })
        }
        layout.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(8f) })
    }

    val layers = context.line()
    layers.addView(context.text("Timbres:", 14f, Palette.TEXT_DIM), LinearLayout.LayoutParams(context.dp(80f), -2))
    listOf(MixerState.SHIMMER to "Shimmer", MixerState.GUITAR to "Guitar", MixerState.CUSTOM to "Custom")
        .forEach { (channel, label) ->
            // Cada chip é o mute da camada no mixer.
            val chip = context.key(label) { live.setMuted(channel, !live.mixer.isMuted(channel)); render() }
            renders += { chip.highlight(!live.mixer.isMuted(channel)) }
            layers.addView(chip, LinearLayout.LayoutParams(0, context.dp(48f), 1f).apply { marginEnd = context.dp(8f) })
        }
    layout.addView(layers, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(14f) })

    fun seconds(ms: Long) = "Crossfade: ${ms / 1000}.${ms % 1000 / 100}s"
    val fadeLabel = context.text(seconds(live.crossfadeMs), 14f, bold = true)
    layout.addView(fadeLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(14f) })
    layout.addView(SeekBar(context).apply {
        max = 8 // 1,0 s a 5,0 s em passos de 0,5
        progress = ((live.crossfadeMs - 1000L) / 500L).toInt()
        minimumHeight = context.dp(44f)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                live.crossfadeMs = 1000L + value * 500L
                fadeLabel.text = seconds(live.crossfadeMs)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
    })

    layout.addView(context.key("■  Parar Pad (Fade-out)") { live.stopPad(); render() }.apply {
        background = context.rounded(0x33EF4444, 10f, Palette.DANGER)
        setTextColor(Palette.DANGER)
    }, LinearLayout.LayoutParams(-1, context.dp(56f)).apply { topMargin = context.dp(8f) })
    render()

    context.dialog("Pads Contínuos • Tom Ambiente", layout).setPositiveButton("Fechar", null).show()
}
