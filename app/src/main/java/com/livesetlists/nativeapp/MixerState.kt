package com.livesetlists.nativeapp

/** Volume, mute e solo de cada canal. Canal oculto não participa do solo. */
class MixerState {
    val volume = mutableMapOf(
        CLICK to 80, SHIMMER to 70, GUITAR to 65, CUSTOM to 60, LOOP to 75, FX to 60
    )
    val pan = mutableMapOf<String, Int>()
    private val muted = mutableSetOf(CLICK, LOOP, FX)
    private val solo = mutableSetOf<String>()
    private val visible = volume.keys.toMutableSet()

    fun panOf(channel: String) = pan[channel] ?: 0

    /** Volume esquerdo e direito com o roteamento aplicado (-1=L, 0=C, 1=R). */
    fun stereo(channel: String, level: Float): Pair<Float, Float> =
        (if (panOf(channel) > 0) 0f else level) to (if (panOf(channel) < 0) 0f else level)

    /** Preset: "canal:volume:mute:solo" separados por ponto e vírgula. */
    fun encode(): String = ALL.joinToString(";") {
        "$it:${volume[it] ?: 0}:${if (isMuted(it)) 1 else 0}:${if (isSolo(it)) 1 else 0}"
    }

    fun decode(preset: String) {
        preset.split(";").forEach { item ->
            val parts = item.split(":")
            val channel = parts.first()
            if (parts.size != 4 || channel !in ALL) return@forEach
            volume[channel] = parts[1].toIntOrNull()?.coerceIn(0, 100) ?: return@forEach
            setMuted(channel, parts[2] == "1")
            setSolo(channel, parts[3] == "1")
        }
    }

    fun isMuted(channel: String) = channel in muted
    fun isSolo(channel: String) = channel in solo
    fun isVisible(channel: String) = channel in visible

    fun setMuted(channel: String, value: Boolean) {
        if (value) muted.add(channel) else muted.remove(channel)
    }

    fun setSolo(channel: String, value: Boolean) {
        if (value) solo.add(channel) else solo.remove(channel)
    }

    fun setVisible(channel: String, value: Boolean) {
        if (value) visible.add(channel) else visible.remove(channel)
    }

    fun gain(channel: String): Float {
        val soloed = solo.any { it in visible }
        if (channel !in visible || channel in muted || (soloed && channel !in solo)) return 0f
        return (volume[channel] ?: 0) / 100f
    }

    companion object {
        const val CLICK = "click"
        const val SHIMMER = "shimmer"
        const val GUITAR = "guitar"
        const val CUSTOM = "custom"
        const val LOOP = "loop"
        const val FX = "fx"
        val PADS = listOf(SHIMMER, GUITAR, CUSTOM)
        val ALL = listOf(CLICK, SHIMMER, GUITAR, CUSTOM, LOOP, FX)
    }
}
