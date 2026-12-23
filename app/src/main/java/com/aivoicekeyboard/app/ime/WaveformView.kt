package com.aivoicekeyboard.app.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import kotlin.math.max
import kotlin.math.sin

/**
 * Compact 5-bar animated voice waveform inspired by ChatGPT / Gemini / Sarvam mic strips.
 * Accepts real normalized audio amplitude [0f..1f] in Step 3 via [setLevel].
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 5
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.status_idle)
        style = Paint.Style.FILL
    }
    private val barRect = RectF()
    private val barHeights = FloatArray(barCount) { 0.22f }
    private val phaseOffsets = floatArrayOf(0.0f, 0.9f, 1.8f, 2.7f, 3.6f)

    private var isListening = false
    private var isProcessing = false
    private var targetLevel = 0f

    private val idleColor = ContextCompat.getColor(context, R.color.status_idle)
    private val listeningColor = ContextCompat.getColor(context, R.color.status_listening)
    private val processingColor = ContextCompat.getColor(context, R.color.status_processing)

    fun setState(listening: Boolean, processing: Boolean) {
        isListening = listening
        isProcessing = processing
        barPaint.color = when {
            processing -> processingColor
            listening -> listeningColor
            else -> idleColor
        }
        if (!listening && !processing) {
            targetLevel = 0f
            for (i in 0 until barCount) barHeights[i] = 0.22f
            invalidate()
        } else {
            postInvalidateOnAnimation()
        }
    }

    /**
     * Feed normalized mic level (0f = silence, 1f = loud speech) from AudioRecord in Step 3.
     */
    fun setLevel(normalized: Float) {
        targetLevel = normalized.coerceIn(0f, 1f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val spacing = w * 0.11f
        val totalSpacing = spacing * (barCount - 1)
        val barWidth = max(4f, (w - totalSpacing) / barCount)
        val corner = barWidth / 2f

        val nowSec = SystemClock.uptimeMillis() / 1000f

        if (isListening || isProcessing) {
            val baseAmp = if (isProcessing) 0.45f else max(0.32f, targetLevel)
            val speed = if (isProcessing) 5.5f else 8.0f
            for (i in 0 until barCount) {
                val centerWeight = 1f - kotlin.math.abs(i - (barCount - 1) / 2f) * 0.18f
                val wave = (sin((nowSec * speed + phaseOffsets[i]).toDouble()).toFloat() + 1f) / 2f
                val desired = (0.18f + wave * 0.75f * baseAmp * centerWeight).coerceIn(0.18f, 0.96f)
                barHeights[i] += (desired - barHeights[i]) * 0.35f
            }
            postInvalidateOnAnimation()
        }

        for (i in 0 until barCount) {
            val left = i * (barWidth + spacing)
            val barH = max(barWidth, h * barHeights[i])
            val top = (h - barH) / 2f
            barRect.set(left, top, left + barWidth, top + barH)
            canvas.drawRoundRect(barRect, corner, corner, barPaint)
        }
    }
}
