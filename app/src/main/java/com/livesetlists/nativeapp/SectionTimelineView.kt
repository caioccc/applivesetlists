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
    private val thumbRect = RectF()
    private var durationMs = 0L
    private var positionMs = 0L
    private var markers: List<Section> = emptyList()
    private var scrubbing = false
    private var activeMarker: Section? = null
    private var activeMarkerOriginalStart = 0L

    var onSeek: ((Long) -> Unit)? = null
    var onMarkerMoved: ((Section, Long) -> Unit)? = null

    var emphasized: Boolean = false
        set(value) {
            field = value
            minimumHeight = context.dp(if (value) 72f else 34f)
            invalidate()
        }

    private val paddingDp: Float
        get() = if (emphasized) 16f else 8f

    private val trackHeightDp: Float
        get() = if (emphasized) 16f else 7f

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = context.dp(34f)
    }

    fun setData(totalMs: Long, sectionMarkers: List<Section>) {
        durationMs = totalMs.coerceAtLeast(1L)
        markers = sectionMarkers.sortedBy { it.startMs }
        invalidate()
    }

    fun updatePosition(ms: Long) {
        positionMs = ms.coerceIn(0L, durationMs)
        if (activeMarker == null && !scrubbing) invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val minHeight = context.dp(if (emphasized) 72f else 34f)
        setMeasuredDimension(width, resolveSize(minHeight, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padding = context.dp(paddingDp).toFloat()
        val left = padding
        val right = width - padding
        val centerY = height / 2f
        val trackHeight = context.dp(trackHeightDp).toFloat()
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
        markerStroke.strokeWidth = context.dp(if (emphasized) 2f else 1.5f).toFloat()
        markers.forEach { section ->
            val markerFraction = (section.startMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            val x = left + (right - left) * markerFraction
            val isDragging = section.id == activeMarker?.id
            val isActive = section.startMs == activeStart || isDragging
            val radius = context.dp(
                if (emphasized) {
                    if (isActive) 14f else 9f
                } else {
                    if (isActive) 8f else 5f
                }
            ).toFloat()
            markerPaint.color = context.sectionColor(section.name)
            markerStroke.color = if (isDragging) Palette.GOLD else Palette.TEXT
            canvas.drawCircle(x, centerY, radius, markerPaint)
            canvas.drawCircle(x, centerY, radius, markerStroke)
        }

        val thumbX = left + (right - left) * fraction
        if (emphasized) {
            val halfWidth = context.dp(14f).toFloat()
            val halfHeight = context.dp(17f).toFloat()
            thumbRect.set(
                thumbX - halfWidth,
                centerY - halfHeight,
                thumbX + halfWidth,
                centerY + halfHeight
            )
            markerPaint.color = Palette.TEXT
            canvas.drawRoundRect(thumbRect, halfWidth, halfWidth, markerPaint)
            markerStroke.strokeWidth = context.dp(2f).toFloat()
            markerStroke.color = Palette.ACCENT
            canvas.drawRoundRect(thumbRect, halfWidth, halfWidth, markerStroke)
        } else {
            markerPaint.color = Palette.TEXT
            canvas.drawCircle(thumbX, centerY, context.dp(4f).toFloat(), markerPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val marker = markerAt(event.x)
                if (marker != null) {
                    activeMarker = marker
                    activeMarkerOriginalStart = marker.startMs
                    invalidate()
                } else {
                    scrubbing = true
                    seekToTouch(event.x)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val marker = activeMarker
                if (marker != null) {
                    moveMarker(marker, event.x)
                } else if (scrubbing) {
                    seekToTouch(event.x)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val marker = activeMarker
                if (marker != null) {
                    val moved = marker.copy(startMs = msAt(event.x))
                    activeMarker = null
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        onMarkerMoved?.invoke(moved, moved.startMs)
                    } else {
                        markers = markers.map {
                            if (it.id == moved.id) it.copy(startMs = activeMarkerOriginalStart) else it
                        }.sortedBy { it.startMs }
                    }
                    invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                } else {
                    if (scrubbing && event.actionMasked == MotionEvent.ACTION_UP) seekToTouch(event.x)
                    scrubbing = false
                    invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun markerAt(x: Float): Section? {
        if (onMarkerMoved == null || markers.isEmpty()) return null
        val nearest = markers.minByOrNull { kotlin.math.abs(markerX(it) - x) } ?: return null
        val tolerance = context.dp(if (emphasized) 24f else 18f).toFloat()
        return nearest.takeIf { kotlin.math.abs(markerX(it) - x) <= tolerance }
    }

    private fun markerX(section: Section): Float {
        val padding = context.dp(paddingDp).toFloat()
        val left = padding
        val right = width - padding
        if (right <= left) return left
        val fraction = (section.startMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        return left + (right - left) * fraction
    }

    private fun moveMarker(marker: Section, x: Float) {
        val updated = marker.copy(startMs = msAt(x))
        val index = markers.indexOfFirst { it.id == marker.id }
        if (index < 0) return
        markers = markers.toMutableList().also { it[index] = updated }.sortedBy { it.startMs }
        activeMarker = updated
        invalidate()
    }

    private fun msAt(x: Float): Long {
        val padding = context.dp(paddingDp).toFloat()
        val left = padding
        val right = width - padding
        if (right <= left) return 0L
        val fraction = ((x - left) / (right - left)).coerceIn(0f, 1f)
        val raw = (durationMs * fraction).toLong()
        return ((raw + 50L) / 100L * 100L).coerceIn(0L, durationMs)
    }

    private fun seekToTouch(x: Float) {
        positionMs = msAt(x)
        onSeek?.invoke(positionMs)
        invalidate()
    }
}
