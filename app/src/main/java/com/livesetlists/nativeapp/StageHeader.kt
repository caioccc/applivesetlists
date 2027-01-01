package com.livesetlists.nativeapp

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Barra superior de palco: comandos grandes, relógio e bloco de andamento. */
class StageHeader(context: Context, compact: Boolean, private val actions: Actions) : LinearLayout(context) {
    interface Actions {
        fun exit()
        fun restart()
        fun togglePlay()
        fun ramp()
        fun openPads()
        fun openAdjust()
        fun openSettings()
        fun openMenu(anchor: View)
    }

    private val barHeight = context.dp(if (compact) 52f else 72f)
    private val iconSize = if (compact) 22f else 30f

    val setlistName: TextView = context.text("", 15f, Palette.TEXT_DIM, bold = true).apply { gravity = Gravity.END }
    val beat = BeatView(context).apply { contentDescription = "Metrônomo visual" }

    private val playIcon = IconView(context, Icon.PLAY, iconSize).apply { tint = Palette.BG }
    private val rampIcon = IconView(context, Icon.RAMP, iconSize)
    private val rampButton = button("Rampa: parar suavemente", rampIcon) { actions.ramp() }
    private val padButton = context.text("PAD", if (compact) 18f else 22f, bold = true).apply {
        gravity = Gravity.CENTER
        contentDescription = "Abrir o seletor de pads"
        clickable(this) { actions.openPads() }
    }
    private val clock = context.text("00:00", if (compact) 28f else 38f, bold = true).apply { gravity = Gravity.CENTER }
    private val clockDetail = context.text("0:00 / 0:00", 13f, Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }
    private val bpm = context.text("— BPM", if (compact) 18f else 24f, bold = true).apply { gravity = Gravity.CENTER }
    private val signature = context.text("", 12f, Palette.TEXT_DIM).apply { gravity = Gravity.CENTER }

    init {
        orientation = VERTICAL
        setPadding(dp(12f), dp(4f), dp(12f), dp(8f))

        val titleRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(
            context.text("≡♫  LIVE SETLISTS • PLAYER DE PALCO", 15f, bold = true),
            LayoutParams(0, -2, 1f)
        )
        titleRow.addView(setlistName, LayoutParams(0, -2, 1f))
        addView(titleRow, LayoutParams(-1, dp(if (compact) 22f else 28f)))

        val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.place(button("Voltar às setlists", IconView(context, Icon.BACK, 24f)) { actions.exit() }, dp(48f))
        bar.place(button("Voltar ao início da música", IconView(context, Icon.RESTART, iconSize)) { actions.restart() }, 0, 1.2f)
        bar.place(button("Reproduzir ou pausar", playIcon) { actions.togglePlay() }.apply {
            background = context.rounded(Palette.ACCENT, 14f)
        }, 0, 1.2f)
        bar.place(rampButton, 0, 1.2f)
        bar.place(padButton, 0, 0.8f)

        val time = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            addView(clock)
            addView(clockDetail)
        }
        bar.place(time, dp(if (compact) 110f else 140f))

        val tempo = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = context.rounded(Palette.SURFACE, 14f, Palette.BORDER)
            setPadding(dp(10f), dp(2f), dp(6f), dp(2f))
        }
        val values = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            addView(bpm)
            addView(beat, LayoutParams(-1, dp(if (compact) 10f else 16f)))
            addView(signature)
        }
        tempo.addView(values, LayoutParams(0, -2, 1f))
        tempo.addView(context.text("AJUSTAR", 15f, bold = true).apply {
            gravity = Gravity.CENTER
            contentDescription = "Ajustar tom, BPM e compasso"
            background = context.rounded(Palette.SURFACE_SOFT, 10f)
            clickable(this) { actions.openAdjust() }
        }, LayoutParams(dp(88f), -1))
        bar.place(tempo, dp(if (compact) 200f else 236f))

        val gear = context.text("⚙\uFE0E", 26f).apply { gravity = Gravity.CENTER }
        bar.place(button("Ajustes do mixer", gear) { actions.openSettings() }, dp(52f))
        lateinit var menu: View
        menu = button("Mais opções", IconView(context, Icon.MENU, 24f)) { actions.openMenu(menu) }
        bar.place(menu, dp(52f))
        addView(bar)
        renderPlaying(false)
        renderRamp(false)
        renderPad(false)
    }

    private fun dp(value: Float) = context.dp(value)

    private fun LinearLayout.place(view: View, width: Int, weight: Float = 0f) {
        addView(view, LayoutParams(width, barHeight, weight).apply { marginEnd = context.dp(8f) })
    }

    /** Área de toque grande envolvendo um ícone ou texto. */
    private fun button(description: String, content: View, action: () -> Unit): View =
        LinearLayout(context).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            background = context.rounded(Palette.SURFACE_RAISED, 14f, Palette.BORDER)
            addView(content, LayoutParams(-1, -1))
            clickable(this) { action() }
        }

    fun renderPlaying(playing: Boolean) {
        playIcon.icon = if (playing) Icon.PAUSE else Icon.PLAY
    }

    fun renderRamp(ramping: Boolean) {
        rampButton.background = context.rounded(
            if (ramping) Palette.GOLD else Palette.SURFACE_RAISED, 14f, if (ramping) Palette.GOLD else Palette.BORDER
        )
        rampIcon.tint = if (ramping) Palette.BG else Palette.TEXT
    }

    fun renderPad(active: Boolean) {
        padButton.background = context.rounded(
            if (active) Palette.ACCENT else Palette.SURFACE_RAISED, 14f, if (active) Palette.ACCENT else Palette.BORDER
        )
        padButton.setTextColor(if (active) Palette.BG else Palette.TEXT)
    }

    fun renderTempo(bpmValue: Int?, beats: Int, key: String) {
        bpm.text = "${bpmValue ?: "—"} BPM"
        signature.text = "${signatureLabel(beats)} • TOM: ${key.ifBlank { "—" }}"
        beat.beats = beats
    }

    fun renderTime(position: Long, duration: Long) {
        val seconds = position / 1000
        clock.text = "%02d:%02d".format(seconds / 60, seconds % 60)
        clockDetail.text = "${formatMs(position)} / ${formatMs(duration)}"
    }

    companion object {
        val SIGNATURES = listOf(4 to "4/4", 6 to "6/8", 3 to "3/4", 2 to "2/4")
        fun signatureLabel(beats: Int) = SIGNATURES.firstOrNull { it.first == beats }?.second ?: "$beats/4"
    }
}
