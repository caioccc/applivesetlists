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
    private val off = Runnable {
        beat = -1
        invalidate()
    }

    fun pulse(value: Int, bpm: Int = 120) {
        removeCallbacks(off)
        beat = value
        invalidate()
        if (value in 0..3) {
            pulseMs = (30_000L / bpm.coerceIn(20, 300) / 2).coerceIn(90L, 220L)
            postDelayed(off, pulseMs)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val slot = width / 4f
        val base = minOf(slot, height.toFloat())
        val cy = height / 2f
        for (index in 0..3) {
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

/** Chave rotativa L · C · R: toque escolhe o lado de saída. */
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
        val cx = width / 2f
        val cy = height * 0.62f
        val radius = minOf(height * 0.30f, width * 0.18f)
        paint.style = Paint.Style.FILL
        paint.color = Palette.SURFACE_SOFT
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(2f).toFloat()
        paint.color = if (pan == 0) Palette.BORDER else Palette.ACCENT
        canvas.drawCircle(cx, cy, radius, paint)
        val angle = Math.toRadians(pan * 70.0)
        paint.color = Palette.TEXT
        paint.strokeWidth = context.dp(3f).toFloat()
        canvas.drawLine(
            cx, cy,
            cx + (kotlin.math.sin(angle) * radius).toFloat(),
            cy - (kotlin.math.cos(angle) * radius).toFloat(),
            paint
        )
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = minOf(height * 0.26f, context.dp(12f).toFloat())
        listOf(
            Triple("L", cx - radius * 2.1f, cy),
            Triple("C", cx, cy - radius - context.dp(3f)),
            Triple("R", cx + radius * 2.1f, cy)
        ).forEachIndexed { index, (label, x, y) ->
            paint.color = if (pan == index - 1) Palette.ACCENT else Palette.MUTED
            canvas.drawText(label, x, y, paint)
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
        paint.color = Palette.ACCENT
        canvas.drawRoundRect(inset, y - half, xOf(position), y + half, half, half, paint)
        sections.forEach {
            paint.color = context.sectionColor(it.name)
            canvas.drawCircle(xOf(it.startMs), y, context.dp(8f).toFloat(), paint)
        }
        paint.color = Palette.TEXT
        canvas.drawCircle(xOf(position), y, context.dp(11f).toFloat(), paint)
        paint.color = Palette.ACCENT
        canvas.drawCircle(xOf(position), y, context.dp(7f).toFloat(), paint)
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
