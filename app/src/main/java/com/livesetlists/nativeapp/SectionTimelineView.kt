package com.livesetlists.nativeapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

class SectionTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.SURFACE_SOFT }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.ACCENT }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1.5f).toFloat()
        color = Palette.TEXT
    }
    private val trackRect = RectF()
    private var durationMs = 0L
    private var positionMs = 0L
    private var markers: List<Section> = emptyList()
    private var dragging = false

    var onSeek: ((Long) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = context.dp(34f)
    }

    fun setData(totalMs: Long, sectionMarkers: List<Section>) {
        durationMs = totalMs.coerceAtLeast(1L)
        markers = sectionMarkers
        invalidate()
    }

    fun updatePosition(ms: Long) {
        positionMs = ms.coerceIn(0L, durationMs)
        if (!dragging) invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, resolveSize(context.dp(34f), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padding = context.dp(8f).toFloat()
        val left = padding
        val right = width - padding
        val centerY = height / 2f
        val trackHeight = context.dp(7f).toFloat()
        trackRect.set(left, centerY - trackHeight / 2f, right, centerY + trackHeight / 2f)
        canvas.drawRoundRect(trackRect, trackHeight, trackHeight, trackPaint)

        val fraction = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        val progressRight = left + (right - left) * fraction
        if (progressRight > left + 1f) {
            canvas.drawRoundRect(
                RectF(left, trackRect.top, progressRight, trackRect.bottom),
                trackHeight,
                trackHeight,
                progressPaint
            )
        }

        val activeStart = markers.lastOrNull { it.startMs <= positionMs }?.startMs
        markers.forEach { section ->
            val markerFraction = (section.startMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            val x = left + (right - left) * markerFraction
            val isActive = section.startMs == activeStart
            val radius = context.dp(if (isActive) 7f else 5f).toFloat()
            markerPaint.color = context.sectionColor(section.name)
            canvas.drawCircle(x, centerY, radius, markerPaint)
            canvas.drawCircle(x, centerY, radius, markerStroke)
        }

        val thumbX = left + (right - left) * fraction
        markerPaint.color = Palette.TEXT
        canvas.drawCircle(thumbX, centerY, context.dp(4f).toFloat(), markerPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                dragging = true
                seekToTouch(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) seekToTouch(event.x)
                dragging = false
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun seekToTouch(x: Float) {
        val padding = context.dp(8f).toFloat()
        val left = padding
        val right = width - padding
        if (right <= left) return
        val fraction = ((x - left) / (right - left)).coerceIn(0f, 1f)
        positionMs = (durationMs * fraction).toLong()
        onSeek?.invoke(positionMs)
        invalidate()
    }
}
