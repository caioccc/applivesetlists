package com.livesetlists.nativeapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView

object Palette {
    const val BG = 0xFF141519.toInt()
    const val SURFACE = 0xFF1C1E23.toInt()
    const val SURFACE_RAISED = 0xFF24272E.toInt()
    const val SURFACE_SOFT = 0xFF2E323B.toInt()
    const val BORDER = 0xFF363B45.toInt()
    const val TEXT = 0xFFF8FAFC.toInt()
    const val TEXT_DIM = 0xFFB6C2D4.toInt()
    const val MUTED = 0xFF7C8CA3.toInt()
    const val ACCENT = 0xFF00E0B8.toInt()
    const val ACCENT_DARK = 0xFF00796B.toInt()
    const val GOLD = 0xFFFBBF24.toInt()
    const val DANGER = 0xFFEF4444.toInt()
    const val SECTION_DEFAULT = 0xFF475569.toInt()
    const val BEAT_OFF = 0xFF334155.toInt()
}

fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

fun Context.rounded(
    color: Int,
    radiusDp: Float,
    strokeColor: Int? = null,
    strokeDp: Float = 1f
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
    if (strokeColor != null) setStroke(dp(strokeDp).coerceAtLeast(1), strokeColor)
}

fun stateList(selected: Int, normal: Int) = ColorStateList(
    arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
    intArrayOf(selected, normal)
)

fun Context.sectionColor(name: String): Int {
    val normalized = name.trim().lowercase()
    return when {
        "intro" in normalized -> 0xFF2563EB.toInt()
        "pré-refrão" in normalized || "pre-refrao" in normalized || "pre refrao" in normalized -> 0xFFCA8A04.toInt()
        "verso" in normalized -> 0xFF16A34A.toInt()
        "refrão" in normalized || "refrao" in normalized -> 0xFFDC2626.toInt()
        "ponte" in normalized || "bridge" in normalized -> 0xFF9333EA.toInt()
        "interlúdio" in normalized || "interludio" in normalized || "interlude" in normalized -> 0xFF0891B2.toInt()
        "solo" in normalized -> 0xFFEA580C.toInt()
        "final" in normalized || "outro" in normalized || "ending" in normalized -> 0xFF475569.toInt()
        else -> Palette.SECTION_DEFAULT
    }
}

fun formatMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0)
    val total = safe / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

fun TextView.applyLabel(color: Int = Palette.MUTED, size: Float = 11f, spacing: Float = 0.12f) {
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    letterSpacing = spacing
    gravity = Gravity.CENTER_VERTICAL
}

fun Context.pill(textValue: String, color: Int = Palette.SURFACE_SOFT, textColor: Int = Palette.TEXT_DIM): TextView =
    TextView(this).apply {
        text = textValue
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
        background = rounded(color, 50f)
    }

fun View.asCard(color: Int = Palette.SURFACE, radiusDp: Float = 20f, strokeColor: Int? = Palette.BORDER) =
    apply {
        background = context.rounded(color, radiusDp, strokeColor, 1f)
    }

fun clickable(view: View, action: () -> Unit) {
    view.isClickable = true
    view.setOnClickListener { action() }
}

fun accentTint() = ColorStateList.valueOf(Palette.ACCENT)
fun dimTint() = ColorStateList.valueOf(Palette.TEXT_DIM)
