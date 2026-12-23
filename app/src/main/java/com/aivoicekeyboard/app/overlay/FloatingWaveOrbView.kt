package com.aivoicekeyboard.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Premium dark-glass glowing soundwave view inspired by Wispr Flow / ChatGPT Voice.
 *
 * - IDLE: calm flat dots in muted slate
 * - LISTENING + SILENT: soft glowing teal baseline dots (visually proves mic is ready & quiet)
 * - LISTENING + SPEAKING: 9 glowing gradient bars + ambient aura strictly driven by live mic RMS
 * - PROCESSING: smooth amber shimmer wave while transcribing
 */
class FloatingWaveOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, LISTENING, PROCESSING, ERROR }

    private val barCount = 9
    private val barHeights = FloatArray(barCount) { REST_HEIGHT }
    private val phaseSeeds = floatArrayOf(0.0f, 0.55f, 1.1f, 1.65f, 2.2f, 2.75f, 3.3f, 3.85f, 4.4f)
    private val centerWeights = floatArrayOf(0.32f, 0.52f, 0.72f, 0.90f, 1.0f, 0.90f, 0.72f, 0.52f, 0.32f)

    private var mode = Mode.IDLE
    private var rawMicLevel = 0f
    private var smoothedLevel = 0f
    private var lastFrameMs = 0L
    private var lastWidth = 0
    private var lastHeight = 0

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_IDLE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_AURA
    }
    private val barRect = RectF()
    private var activeGradient: Shader? = null

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        if (newMode == Mode.IDLE || newMode == Mode.ERROR) {
            rawMicLevel = 0f
            smoothedLevel = 0f
        }
        invalidate()
    }

    /** Feed real normalized mic amplitude [0f..1f] (0f = silence, 1f = loud speech). */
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

        if (width != lastWidth || height != lastHeight) {
            lastWidth = width
            lastHeight = height
            activeGradient = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(0xFF06B6D4.toInt(), 0xFF2DD4BF.toInt(), 0xFF34D399.toInt(), 0xFF06B6D4.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
        }

        val nowMs = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 16f else (nowMs - lastFrameMs).coerceIn(8L, 64L).toFloat()
        lastFrameMs = nowMs
        val t = nowMs / 1000f

        when (mode) {
            Mode.IDLE -> {
                barPaint.shader = null
                barPaint.color = COLOR_IDLE
                for (i in 0 until barCount) barHeights[i] = REST_HEIGHT
            }
            Mode.ERROR -> {
                barPaint.shader = null
                barPaint.color = COLOR_ERROR
                for (i in 0 until barCount) barHeights[i] = REST_HEIGHT
            }
            Mode.PROCESSING -> {
                barPaint.shader = null
                barPaint.color = COLOR_PROCESSING
                for (i in 0 until barCount) {
                    val sweep = (sin((t * 6.8f - phaseSeeds[i]).toDouble()).toFloat() + 1f) / 2f
                    val target = 0.16f + sweep * 0.46f * centerWeights[i]
                    barHeights[i] += (target - barHeights[i]) * 0.28f
                }
                postInvalidateOnAnimation()
            }
            Mode.LISTENING -> {
                val attackRate = (dt / 50f).coerceIn(0.20f, 0.78f)
                val decayRate = (dt / 135f).coerceIn(0.08f, 0.36f)
                val gate = if (rawMicLevel < SILENCE_GATE) 0f else rawMicLevel
                smoothedLevel = if (gate > smoothedLevel) {
                    smoothedLevel + (gate - smoothedLevel) * attackRate
                } else {
                    smoothedLevel + (gate - smoothedLevel) * decayRate
                }

                val isSpeaking = smoothedLevel > 0.04f
                if (isSpeaking) {
                    barPaint.shader = activeGradient
                    val glowAlpha = (smoothedLevel * 85f).toInt().coerceIn(14, 90)
                    glowPaint.color = (glowAlpha shl 24) or (0x002DD4BF)
                    val cx = w / 2f
                    val cy = h / 2f
                    val radius = min(w, h) * (0.48f + smoothedLevel * 0.30f)
                    canvas.drawCircle(cx, cy, radius, glowPaint)
                } else {
                    barPaint.shader = null
                    barPaint.color = COLOR_LISTENING_CALM
                }

                for (i in 0 until barCount) {
                    val target = if (isSpeaking) {
                        val ripple = 0.58f + 0.42f * abs(sin((t * 11.2f + phaseSeeds[i]).toDouble()).toFloat())
                        (REST_HEIGHT + smoothedLevel * 0.88f * centerWeights[i] * ripple)
                            .coerceIn(REST_HEIGHT, 0.96f)
                    } else {
                        val tinyBreath = 0.018f * ((sin((t * 2.0f + phaseSeeds[i]).toDouble()).toFloat() + 1f) / 2f)
                        REST_HEIGHT + tinyBreath
                    }
                    barHeights[i] += (target - barHeights[i]) * if (isSpeaking) 0.45f else 0.18f
                }

                postInvalidateOnAnimation()
            }
        }

        val spacing = w * 0.055f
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

    companion object {
        private const val REST_HEIGHT = 0.14f
        private const val SILENCE_GATE = 0.045f

        private const val COLOR_IDLE = 0xFF64748B.toInt()
        private const val COLOR_LISTENING_CALM = 0xFF5EEAD4.toInt()
        private const val COLOR_AURA = 0x332DD4BF
        private const val COLOR_PROCESSING = 0xFFFBBF24.toInt()
        private const val COLOR_ERROR = 0xFFF87171.toInt()
    }
}
