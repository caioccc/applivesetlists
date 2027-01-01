package com.livesetlists.nativeapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.Executors

fun Context.text(value: String, size: Float, color: Int = Palette.TEXT, bold: Boolean = false): TextView =
    TextView(this).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

private object Thumbnails {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(path: String, target: ImageView, onLoaded: () -> Unit) {
        target.tag = path
        fun show(bitmap: Bitmap) {
            if (target.tag != path) return
            target.setImageBitmap(bitmap)
            onLoaded()
        }
        cache.get(path)?.let { show(it); return }
        executor.execute {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 480) sample *= 2
            val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@execute
            cache.put(path, bitmap)
            main.post { show(bitmap) }
        }
    }
}

/** Imagem da música ou, sem ela, o nome em branco sobre cinza escuro. */
fun Context.thumbnail(song: Song, textSize: Float): FrameLayout {
    val frame = FrameLayout(this).apply { setBackgroundColor(0xFF343940.toInt()) }
    val name = text(song.title.uppercase(), textSize, bold = true).apply {
        gravity = Gravity.CENTER
        maxLines = 3
        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
    }
    val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    frame.addView(image, FrameLayout.LayoutParams(-1, -1))
    frame.addView(name, FrameLayout.LayoutParams(-1, -1))
    if (song.thumbnailPath.isNotBlank()) {
        Thumbnails.load(song.thumbnailPath, image) { name.visibility = View.GONE }
    }
    return frame
}

/** Fader vertical com alvo de toque largo. */
class VerticalFader(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var onChange: ((Int) -> Unit)? = null
    var value: Int = 0
        set(new) {
            field = new.coerceIn(0, 100)
            invalidate()
        }

    private val inset get() = context.dp(14f).toFloat()

    override fun onDraw(canvas: Canvas) {
        val center = width / 2f
        val top = inset
        val bottom = height - inset
        if (bottom <= top) return
        val y = bottom - (bottom - top) * value / 100f
        val half = context.dp(3f).toFloat()
        paint.color = Palette.BORDER
        for (step in 0..10) {
            val tick = top + (bottom - top) * step / 10f
            canvas.drawRect(center - context.dp(22f), tick, center - context.dp(13f), tick + 2f, paint)
            canvas.drawRect(center + context.dp(13f), tick, center + context.dp(22f), tick + 2f, paint)
        }
        paint.color = Palette.SURFACE_SOFT
        canvas.drawRoundRect(center - half, top, center + half, bottom, half, half, paint)
        paint.color = if (isEnabled) Palette.ACCENT else Palette.MUTED
        canvas.drawRoundRect(center - half, y, center + half, bottom, half, half, paint)
        paint.color = 0xFFCBD2DC.toInt()
        canvas.drawCircle(center, y, context.dp(12f).toFloat(), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
            val span = height - 2 * inset
            if (span > 0) {
                value = ((height - inset - event.y) / span * 100).toInt()
                onChange?.invoke(value)
            }
        }
        return true
    }
}

/** Trilha com um ponto por seção e o cursor de progresso. */
/** Metrônomo visual 4/4: o tempo 1 acende maior e na cor de destaque. */
class BeatView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var beat = -1
    private var pulseMs = 130L
    var beats = 4
        set(value) {
            field = value.coerceIn(2, 12)
            invalidate()
        }
    private val off = Runnable {
        beat = -1
        invalidate()
    }

    fun pulse(value: Int, bpm: Int = 120) {
        removeCallbacks(off)
        beat = value
        invalidate()
        if (value >= 0) {
            pulseMs = (30_000L / bpm.coerceIn(20, 300) / 2).coerceIn(90L, 220L)
            postDelayed(off, pulseMs)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val slot = width.toFloat() / beats
        val base = minOf(slot, height.toFloat())
        val cy = height / 2f
        for (index in 0 until beats) {
            val lit = index == beat
            val cx = slot * index + slot / 2
            if (index == 0) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = context.dp(1.5f).toFloat()
                paint.color = if (lit) Palette.ACCENT else Palette.BORDER
                canvas.drawCircle(cx, cy, base * if (lit) 0.48f else 0.38f, paint)
                paint.style = Paint.Style.FILL
            }
            paint.color = when {
                !lit -> Palette.BEAT_OFF
                index == 0 -> Palette.ACCENT
                else -> Palette.TEXT
            }
            val size = when {
                !lit && index == 0 -> 0.28f
                !lit -> 0.22f
                index == 0 -> 0.40f
                else -> 0.32f
            }
            canvas.drawCircle(cx, cy, base * size, paint)
        }
    }
}

/** Seletor L · C · R: um toque escolhe o lado de saída. */
class PanKnob(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var onChange: ((Int) -> Unit)? = null
    var pan = 0
        set(value) {
            field = value.coerceIn(-1, 1)
            contentDescription = "Saída: " + listOf("esquerda", "centro", "direita")[field + 1]
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val slot = width / 3f
        val inset = context.dp(2f).toFloat()
        val corner = context.dp(6f).toFloat()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = minOf(height * 0.42f, context.dp(15f).toFloat())
        listOf("L", "C", "R").forEachIndexed { index, label ->
            val selected = index - 1 == pan
            if (selected) {
                paint.color = Palette.SURFACE_SOFT
                canvas.drawRoundRect(
                    slot * index + inset, inset, slot * (index + 1) - inset, height - inset, corner, corner, paint
                )
            }
            paint.color = if (!selected) Palette.MUTED else if (pan == 0) Palette.TEXT else Palette.ACCENT
            canvas.drawText(label, slot * index + slot / 2, height / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && width > 0) {
            pan = (event.x / width * 3).toInt().coerceIn(0, 2) - 1
            onChange?.invoke(pan)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

class TimelineView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var duration = 1L
    private var position = 0L
    private var sections: List<Section> = emptyList()
    var onSeek: ((Long) -> Unit)? = null

    fun setData(totalMs: Long, markers: List<Section>) {
        duration = totalMs.coerceAtLeast(1L)
        sections = markers
        invalidate()
    }

    fun setPosition(ms: Long) {
        position = ms.coerceIn(0L, duration)
        invalidate()
    }

    private val inset get() = context.dp(14f).toFloat()
    private fun xOf(ms: Long) = inset + (width - 2 * inset) * (ms.toFloat() / duration).coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        val half = context.dp(4f).toFloat()
        paint.color = Palette.SURFACE_SOFT
        canvas.drawRoundRect(inset, y - half, width - inset, y + half, half, half, paint)
        // Preenchimento e cursor assumem a cor da última bolinha ultrapassada.
        val current = sections.filter { it.startMs <= position }.maxByOrNull { it.startMs }
        val cursorColor = current?.let { context.sectionColor(it.name) } ?: Palette.ACCENT
        paint.color = cursorColor
        canvas.drawRoundRect(inset, y - half, xOf(position), y + half, half, half, paint)
        sections.forEach {
            paint.color = context.sectionColor(it.name)
            canvas.drawCircle(xOf(it.startMs), y, context.dp(8f).toFloat(), paint)
        }
        paint.color = Palette.TEXT
        canvas.drawCircle(xOf(position), y, context.dp(13f).toFloat(), paint)
        paint.color = cursorColor
        canvas.drawCircle(xOf(position), y, context.dp(10f).toFloat(), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && width > 2 * inset) {
            val touched = sections.minByOrNull { kotlin.math.abs(xOf(it.startMs) - event.x) }
                ?.takeIf { kotlin.math.abs(xOf(it.startMs) - event.x) <= context.dp(18f) }
            val fraction = ((event.x - inset) / (width - 2 * inset)).coerceIn(0f, 1f)
            onSeek?.invoke(touched?.startMs ?: (duration * fraction).toLong())
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

enum class Icon { BACK, RESTART, PREVIOUS, PLAY, PAUSE, STOP, NEXT, RAMP, LOOP, MENU }

/** Ícones desenhados, para não virarem emoji colorido conforme o aparelho. */
class IconView(context: Context, icon: Icon, private val iconDp: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    var icon = icon
        set(value) {
            field = value
            invalidate()
        }
    var tint = Palette.TEXT
        set(value) {
            field = value
            invalidate()
        }

    private fun Canvas.triangle(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        path.reset()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        path.lineTo(x3, y3)
        path.close()
        drawPath(path, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(context.dp(iconDp), width, height).toFloat()
        val l = (width - s) / 2
        val t = (height - s) / 2
        fun x(v: Float) = l + s * v
        fun y(v: Float) = t + s * v
        paint.color = tint
        paint.style = Paint.Style.FILL
        paint.strokeWidth = s * 0.1f
        paint.strokeCap = Paint.Cap.ROUND
        when (icon) {
            Icon.PLAY -> canvas.triangle(x(.2f), y(.08f), x(.92f), y(.5f), x(.2f), y(.92f))
            Icon.PAUSE -> {
                canvas.drawRect(x(.18f), y(.1f), x(.4f), y(.9f), paint)
                canvas.drawRect(x(.6f), y(.1f), x(.82f), y(.9f), paint)
            }
            Icon.STOP -> canvas.drawRect(x(.16f), y(.16f), x(.84f), y(.84f), paint)
            Icon.RESTART, Icon.PREVIOUS -> {
                canvas.drawRect(x(.1f), y(.14f), x(.22f), y(.86f), paint)
                canvas.triangle(x(.9f), y(.12f), x(.26f), y(.5f), x(.9f), y(.88f))
            }
            Icon.NEXT -> {
                canvas.triangle(x(.1f), y(.12f), x(.74f), y(.5f), x(.1f), y(.88f))
                canvas.drawRect(x(.78f), y(.14f), x(.9f), y(.86f), paint)
            }
            Icon.RAMP -> canvas.triangle(x(.05f), y(.18f), x(.95f), y(.82f), x(.05f), y(.82f))
            Icon.BACK -> {
                canvas.drawLine(x(.65f), y(.15f), x(.3f), y(.5f), paint)
                canvas.drawLine(x(.3f), y(.5f), x(.65f), y(.85f), paint)
            }
            Icon.MENU -> listOf(.18f, .5f, .82f).forEach { canvas.drawCircle(x(.5f), y(it), s * .09f, paint) }
            Icon.LOOP -> {
                paint.style = Paint.Style.STROKE
                canvas.drawRoundRect(x(.1f), y(.25f), x(.9f), y(.75f), s * .2f, s * .2f, paint)
                paint.style = Paint.Style.FILL
                canvas.triangle(x(.42f), y(.08f), x(.68f), y(.25f), x(.42f), y(.42f))
                canvas.triangle(x(.58f), y(.58f), x(.32f), y(.75f), x(.58f), y(.92f))
            }
        }
    }
}
