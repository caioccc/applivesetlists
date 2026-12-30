package com.livesetlists.nativeapp

/** Volume, mute e solo de cada canal. Canal oculto não participa do solo. */
class MixerState {
    val volume = mutableMapOf(
        CLICK to 80, SHIMMER to 70, GUITAR to 65, CUSTOM to 60, LOOP to 75, FX to 60
    )
    private val muted = mutableSetOf(CLICK, LOOP, FX)
    private val solo = mutableSetOf<String>()
    private val visible = volume.keys.toMutableSet()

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
