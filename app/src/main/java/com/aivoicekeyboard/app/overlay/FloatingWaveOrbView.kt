package com.aivoicekeyboard.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * Wispr Flow / ChatGPT / Sarvam-inspired real-time voice waveform view.
 *
 * Key UX behavior:
 * - IDLE: completely flat, still, muted bars
 * - LISTENING + SILENT: soft glowing tint, bars settle calmly to tiny resting dots
 * - LISTENING + SPEAKING: 7 organic bars + subtle aura pulse driven STRICTLY by real mic RMS level
 * - PROCESSING: smooth amber sweep wave while transcribing
 */
class FloatingWaveOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, LISTENING, PROCESSING, ERROR }

    private val barCount = 7
    private val barHeights = FloatArray(barCount) { REST_HEIGHT }
    private val phaseSeeds = floatArrayOf(0.0f, 0.7f, 1.4f, 2.1f, 2.8f, 3.5f, 4.2f)
    private val centerWeights = floatArrayOf(0.45f, 0.72f, 0.90f, 1.0f, 0.90f, 0.72f, 0.45f)

    private var mode = Mode.IDLE
    private var rawMicLevel = 0f
    private var smoothedLevel = 0f
    private var lastFrameMs = 0L

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_IDLE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_LISTENING_GLOW
    }
    private val barRect = RectF()

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        if (newMode == Mode.IDLE || newMode == Mode.ERROR) {
            rawMicLevel = 0f
            smoothedLevel = 0f
        }
        invalidate()
    }

    /**
     * Feed real normalized microphone amplitude [0f..1f] (0f = silence, 1f = loud speech).
     */
    fun setAudioLevel(normalized: Float) {
        rawMicLevel = normalized.coerceIn(0f, 1f)
        if (mode == Mode.LISTENING) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowMs = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 16f else (nowMs - lastFrameMs).coerceIn(8f, 64f).toFloat()
        lastFrameMs = nowMs
        val t = nowMs / 1000f

        when (mode) {
            Mode.IDLE -> {
                barPaint.color = COLOR_IDLE
                for (i in 0 until barCount) {
                    barHeights[i] = REST_HEIGHT
                }
            }
            Mode.ERROR -> {
                barPaint.color = COLOR_ERROR
                for (i in 0 until barCount) {
                    barHeights[i] = REST_HEIGHT
                }
            }
            Mode.PROCESSING -> {
                barPaint.color = COLOR_PROCESSING
                for (i in 0 until barCount) {
                    val sweep = (sin((t * 6.5f - phaseSeeds[i]).toDouble()).toFloat() + 1f) / 2f
                    val target = 0.16f + sweep * 0.42f * centerWeights[i]
                    barHeights[i] += (target - barHeights[i]) * 0.25f
                }
                postInvalidateOnAnimation()
            }
            Mode.LISTENING -> {
                // Fast attack when speaking, calm decay to flat stillness when silent!
                val attackRate = (dt / 55f).coerceIn(0.18f, 0.75f)
                val decayRate = (dt / 140f).coerceIn(0.08f, 0.35f)
                val gate = if (rawMicLevel < SILENCE_GATE) 0f else rawMicLevel
                smoothedLevel = if (gate > smoothedLevel) {
                    smoothedLevel + (gate - smoothedLevel) * attackRate
                } else {
                    smoothedLevel + (gate - smoothedLevel) * decayRate
                }

                val isActivelySpeaking = smoothedLevel > 0.04f
                barPaint.color = if (isActivelySpeaking) COLOR_SPEAKING else COLOR_LISTENING_CALM

                // Subtle soft pill glow behind bars strictly proportional to real voice energy
                if (isActivelySpeaking) {
                    val glowAlpha = (smoothedLevel * 70f).toInt().coerceIn(10, 75)
                    glowPaint.color = (glowAlpha shl 24) or (COLOR_SPEAKING and 0x00FFFFFF)
                    val cx = w / 2f
                    val cy = h / 2f
                    val glowRadius = (min(w, h) * (0.45f + smoothedLevel * 0.28f))
                    canvas.drawCircle(cx, cy, glowRadius, glowPaint)
                }

                for (i in 0 until barCount) {
                    val target = if (isActivelySpeaking) {
                        val ripple = 0.62f + 0.38f * abs(sin((t * 10.5f + phaseSeeds[i]).toDouble()).toFloat())
                        (REST_HEIGHT + smoothedLevel * 0.85f * centerWeights[i] * ripple)
                            .coerceIn(REST_HEIGHT, 0.96f)
                    } else {
                        // Almost completely calm flat line while listening in silence
                        val tinyBreath = 0.02f * ((sin((t * 2.2f + phaseSeeds[i]).toDouble()).toFloat() + 1f) / 2f)
                        REST_HEIGHT + tinyBreath
                    }
                    barHeights[i] += (target - barHeights[i]) * if (isActivelySpeaking) 0.42f else 0.18f
                }

                postInvalidateOnAnimation()
            }
        }

        val spacing = w * 0.075f
        val barWidth = max(4f, (w - spacing * (barCount - 1)) / barCount)
        val totalW = barCount * barWidth + (barCount - 1) * spacing
        val startX = (w - totalW) / 2f
        val corner = barWidth / 2f

        for (i in 0 until barCount) {
            val left = startX + i * (barWidth + spacing)
            val barH = max(barWidth, h * barHeights[i])
            val top = (h - barH) / 2f
            barRect.set(left, top, left + barWidth, top + barH)
            canvas.drawRoundRect(barRect, corner, corner, barPaint)
        }
    }

    private fun min(a: Float, b: Float): Float = if (a < b) a else b

    companion object {
        private const val REST_HEIGHT = 0.14f
        private const val SILENCE_GATE = 0.045f

        private const val COLOR_IDLE = 0xFF64748B.toInt()
        private const val COLOR_LISTENING_CALM = 0xFF5EEAD4.toInt()
        private const val COLOR_SPEAKING = 0xFF2DD4BF.toInt()
        private const val COLOR_LISTENING_GLOW = 0x332DD4BF
        private const val COLOR_PROCESSING = 0xFFFBBF24.toInt()
        private const val COLOR_ERROR = 0xFFF87171.toInt()
    }
}
