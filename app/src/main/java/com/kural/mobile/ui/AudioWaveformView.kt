package com.kural.mobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Sleek native-recorder style equalizer waveform bars driven by live mic amplitude.
 */
class AudioWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 16
    private val amplitudes = FloatArray(barCount) { 0.14f }
    private val targetAmplitudes = FloatArray(barCount) { 0.14f }
    private val rect = RectF()

    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        style = Paint.Style.FILL
    }

    private var isRecording = false

    fun setBarColor(color: Int) {
        activePaint.color = color
        invalidate()
    }

    fun setRecording(recording: Boolean) {
        isRecording = recording
        if (!recording) {
            for (i in 0 until barCount) {
                amplitudes[i] = 0.14f
                targetAmplitudes[i] = 0.14f
            }
        }
        invalidate()
    }

    fun pushAmplitude(rmsNormalized: Float) {
        val clamped = min(1.0f, max(0.08f, rmsNormalized))
        for (i in 0 until barCount - 1) {
            targetAmplitudes[i] = targetAmplitudes[i + 1]
        }
        targetAmplitudes[barCount - 1] = clamped

        for (i in 0 until barCount) {
            amplitudes[i] = amplitudes[i] * 0.35f + targetAmplitudes[i] * 0.65f
        }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val totalSlot = w / barCount
        val barWidth = max(3f, totalSlot * 0.52f)
        val corner = barWidth / 2f
        val centerY = h / 2f
        val paint = if (isRecording) activePaint else mutedPaint

        for (i in 0 until barCount) {
            val amp = if (isRecording) amplitudes[i] else 0.16f
            val barH = max(barWidth, amp * (h * 0.88f))
            val left = i * totalSlot + (totalSlot - barWidth) / 2f
            val top = centerY - barH / 2f
            rect.set(left, top, left + barWidth, top + barH)
            canvas.drawRoundRect(rect, corner, corner, paint)
        }
    }
}
