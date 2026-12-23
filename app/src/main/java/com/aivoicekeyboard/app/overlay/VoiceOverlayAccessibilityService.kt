package com.aivoicekeyboard.app.overlay

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.audio.ContinuousVoiceController
import com.aivoicekeyboard.app.databinding.OverlayVoiceBubbleBinding
import com.aivoicekeyboard.app.engine.SileroVadDetector
import com.aivoicekeyboard.app.engine.SttDispatcher
import com.aivoicekeyboard.app.engine.TextPostProcessor
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.MicUiState
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceLanguage
import com.aivoicekeyboard.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Wispr Flow-style floating voice dictation assistant.
 *
 * Keeps the user's DEFAULT keyboard (Gboard, Samsung Keyboard, etc.) completely intact!
 * - Auto-shows the floating voice bubble whenever the keyboard opens on a non-password text field
 * - Auto-hides when the keyboard closes (unless listening or "always show" is enabled)
 * - Drives [FloatingWaveOrbView] with REAL live AudioRecord amplitude (calm when silent!)
 * - Never requests AudioFocus, so background video/music keeps playing
 * - Inserts text directly via ACTION_SET_TEXT / ACTION_PASTE (with Clipboard fallback)
 */
class VoiceOverlayAccessibilityService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var binding: OverlayVoiceBubbleBinding? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var sttDispatcher: SttDispatcher
    private lateinit var voiceController: ContinuousVoiceController
    private var sileroVad: SileroVadDetector? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transcribeMutex = Mutex()
    private val postProcessor = TextPostProcessor()

    private var isListening = false
    private var isExpanded = false
    private var isBubbleAttached = false
    private var lastCheckMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        sttDispatcher = SttDispatcher(this, securePrefs)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager

        voiceController = ContinuousVoiceController(
            context = this,
            uiPrefs = uiPrefs,
            callbacks = object : ContinuousVoiceController.Callbacks {
                override fun onMicStateChanged(state: MicUiState, message: String?) {
                    updateOverlayUi(state, message)
                }

                override fun onAudioLevel(normalized: Float) {
                    binding?.waveOrbView?.setAudioLevel(normalized)
                }

                override fun onUtteranceReady(
                    pcm: ShortArray,
                    engine: SttEngine,
                    language: VoiceLanguage
                ) {
                    handleUtterance(pcm, engine, language)
                }

                override fun onIdleAutoOff() {
                    isListening = false
                    performDoubleTick()
                    stopForegroundSafely()
                    updateOverlayUi(MicUiState.IDLE, "Auto-Off")
                    mainHandler.postDelayed({
                        if (!isListening) {
                            setExpanded(false)
                            refreshVisibility()
                        }
                    }, 1200L)
                }
            }
        )

        attachSileroIfReady()
        refreshVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        if (now - lastCheckMs < VISIBILITY_THROTTLE_MS) return
        lastCheckMs = now
        refreshVisibility()
    }

    override fun onInterrupt() {
        stopListening()
    }

    override fun onDestroy() {
        stopListening()
        sileroVad?.release()
        sileroVad = null
        detachOverlay()
        serviceScope.launch {
            sttDispatcher.release()
        }.invokeOnCompletion {
            serviceScope.cancel()
        }
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun refreshVisibility() {
        if (!::uiPrefs.isInitialized) return
        if (!uiPrefs.overlayEnabled) {
            if (isListening) stopListening()
            detachOverlay()
            return
        }

        // Always keep visible while actively listening so user sees live waves & stop button.
        if (isListening) {
            ensureOverlayAttached()
            return
        }

        if (!uiPrefs.showOnlyWithKeyboard) {
            ensureOverlayAttached()
            return
        }

        val (keyboardOpen, editableNonPassword) = inspectKeyboardAndField()
        val shouldShow = keyboardOpen && editableNonPassword
        if (shouldShow) {
            ensureOverlayAttached()
        } else {
            if (uiPrefs.autoStopWhenBubbleHides && isListening) {
                stopListening()
            }
            setExpanded(false)
            detachOverlay()
        }
    }

    private fun inspectKeyboardAndField(): Pair<Boolean, Boolean> {
        val keyboardOpen = try {
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (_: Throwable) {
            false
        }
        if (!keyboardOpen) return false to false

        val focused = try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Throwable) {
            null
        } ?: return true to true // Keyboard is visible even if app hides node tree (e.g., WebView).

        return if (focused.isPassword) {
            true to false // Never show or inject into password fields!
        } else {
            true to (focused.isEditable || focused.className?.contains("EditText") == true)
        }
    }

    private fun attachSileroIfReady() {
        if (sileroVad != null) return
        if (sttDispatcher.modelManager.isSileroVadReady()) {
            SileroVadDetector.tryCreate(
                sttDispatcher.modelManager.getSileroVadFile().absolutePath
            )?.let { created ->
                sileroVad = created
                voiceController.setCustomVad(created)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayAttached() {
        if (isBubbleAttached && binding != null) return
        val wm = windowManager ?: return

        val vb = OverlayVoiceBubbleBinding.inflate(LayoutInflater.from(this))
        binding = vb

        val metrics = resources.displayMetrics
        val defaultX = (metrics.widthPixels - dp(72)).coerceAtLeast(16)
        val defaultY = (metrics.heightPixels * 0.54f).toInt()
        val savedX = uiPrefs.bubbleX
        val savedY = uiPrefs.bubbleY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX >= 0) savedX.coerceIn(0, metrics.widthPixels - dp(54)) else defaultX
            y = if (savedY >= 0) savedY.coerceIn(dp(40), metrics.heightPixels - dp(110)) else defaultY
        }
        layoutParams = params

        // Draggable collapsed orb; single tap immediately expands & starts listening!
        vb.bubbleCollapsed.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val p = layoutParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = p.x
                        startY = p.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 10 || abs(dy) > 10) {
                            moved = true
                            p.x = (startX + dx).coerceIn(0, metrics.widthPixels - dp(54))
                            p.y = (startY + dy).coerceIn(dp(36), metrics.heightPixels - dp(96))
                            try {
                                windowManager?.updateViewLayout(vb.root, p)
                            } catch (_: Throwable) {
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            uiPrefs.bubbleX = p.x
                            uiPrefs.bubbleY = p.y
                        } else {
                            performTick()
                            startListening()
                        }
                        return true
                    }
                }
                return false
            }
        })

        // Also allow dragging the expanded pill cleanly
        vb.panelExpanded.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val p = layoutParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = p.x
                        startY = p.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        p.x = (startX + (event.rawX - touchX).toInt()).coerceIn(0, metrics.widthPixels - dp(120))
                        p.y = (startY + (event.rawY - touchY).toInt()).coerceIn(dp(36), metrics.heightPixels - dp(96))
                        try {
                            windowManager?.updateViewLayout(vb.root, p)
                        } catch (_: Throwable) {
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        uiPrefs.bubbleX = p.x
                        uiPrefs.bubbleY = p.y
                        return true
                    }
                }
                return false
            }
        })

        vb.btnFloatMic.setOnClickListener {
            performTick()
            if (isListening) stopListening() else startListening()
        }

        vb.btnFloatClose.setOnClickListener {
            performTick()
            stopListening()
            setExpanded(false)
            if (uiPrefs.showOnlyWithKeyboard) {
                detachOverlay()
            }
        }

        try {
            wm.addView(vb.root, params)
            isBubbleAttached = true
            setExpanded(isExpanded || isListening)
        } catch (_: Throwable) {
            binding = null
            isBubbleAttached = false
        }
    }

    private fun detachOverlay() {
        val view = binding?.root ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
        }
        binding = null
        isBubbleAttached = false
    }

    private fun setExpanded(expand: Boolean) {
        isExpanded = expand
        val vb = binding ?: return
        vb.bubbleCollapsed.visibility = if (expand) View.GONE else View.VISIBLE
        vb.panelExpanded.visibility = if (expand) View.VISIBLE else View.GONE
    }

    private fun startListening() {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            Toast.makeText(this, R.string.mic_permission_needed, Toast.LENGTH_SHORT).show()
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            )
            return
        }

        attachSileroIfReady()
        voiceController.refreshSettings()
        postProcessor.reset()
        isListening = true
        setExpanded(true)
        startForegroundMicSafely()
        voiceController.onStartListening(uiPrefs.selectedEngine, uiPrefs.selectedLanguage)
    }

    private fun stopListening() {
        isListening = false
        if (::voiceController.isInitialized) {
            voiceController.onStopListening()
        }
        stopForegroundSafely()
        updateOverlayUi(MicUiState.IDLE, getString(R.string.status_idle))
        setExpanded(false)
    }

    private fun handleUtterance(
        pcm: ShortArray,
        engine: SttEngine,
        language: VoiceLanguage
    ) {
        serviceScope.launch {
            transcribeMutex.withLock {
                updateOverlayUi(MicUiState.PROCESSING, "${engine.label}…")
                val result = sttDispatcher.transcribeWithFallback(pcm, engine, language)
                if (result.text != null) {
                    val before = getTextBeforeCursor()
                    val cleaned = postProcessor.process(result.text, before)
                    if (cleaned != null) {
                        val inserted = insertIntoFocusedField(cleaned)
                        val statusLabel = when {
                            result.fellBackFrom != null -> "Offline"
                            inserted -> "✓ ${result.usedEngine.label}"
                            else -> "✓ Copied"
                        }
                        updateOverlayUi(
                            if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                            statusLabel
                        )
                    } else {
                        updateOverlayUi(
                            if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                            getString(R.string.status_listening)
                        )
                    }
                } else {
                    val err = result.errorMessage ?: "Error"
                    Toast.makeText(this@VoiceOverlayAccessibilityService, err, Toast.LENGTH_LONG).show()
                    updateOverlayUi(
                        if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                        err.take(18)
                    )
                }
            }
        }
    }

    private fun getTextBeforeCursor(): CharSequence? = try {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        node?.text?.takeLast(16)
    } catch (_: Throwable) {
        null
    }

    /**
     * Inserts transcribed text cleanly into the currently focused editable field
     * while the user keeps their default keyboard (Gboard, Samsung, etc.).
     * Falls back: ACTION_SET_TEXT → ACTION_PASTE → Clipboard copy.
     */
    private fun insertIntoFocusedField(textToInsert: String): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val focused = try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Throwable) {
            null
        }

        if (focused != null && !focused.isPassword) {
            // Strategy 1: ACTION_SET_TEXT splicing at current cursor/selection
            try {
                val existing = if (focused.isShowingHintText) "" else focused.text?.toString().orEmpty()
                val selStart = focused.textSelectionStart.coerceIn(0, existing.length)
                val selEnd = focused.textSelectionEnd.coerceIn(selStart, existing.length)
                val updated = if (focused.textSelectionStart >= 0) {
                    existing.substring(0, selStart) + textToInsert + existing.substring(selEnd)
                } else {
                    existing + textToInsert
                }
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                }
                if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    val newCursor = if (focused.textSelectionStart >= 0) selStart + textToInsert.length else updated.length
                    val selArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
                    }
                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    cm?.setPrimaryClip(ClipData.newPlainText("AI Voice", textToInsert.trim()))
                    return true
                }
            } catch (_: Throwable) {
            }

            // Strategy 2: Clipboard + ACTION_PASTE (works great in Chrome / WebViews / WhatsApp)
            try {
                cm?.setPrimaryClip(ClipData.newPlainText("AI Voice", textToInsert))
                if (focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                    return true
                }
            } catch (_: Throwable) {
            }
        }

        // Strategy 3: Safe fallback — copy to clipboard so spoken text is never lost.
        cm?.setPrimaryClip(ClipData.newPlainText("AI Voice", textToInsert.trim()))
        return false
    }

    private fun updateOverlayUi(state: MicUiState, message: String?) {
        val vb = binding ?: return
        vb.tvFloatStatus.text = message ?: when (state) {
            MicUiState.LISTENING -> getString(R.string.status_listening)
            MicUiState.PROCESSING -> getString(R.string.status_processing)
            MicUiState.PAUSED -> getString(R.string.status_paused)
            MicUiState.ERROR -> getString(R.string.status_error)
            else -> getString(R.string.status_idle)
        }

        when (state) {
            MicUiState.LISTENING -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_active)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic_off)
                vb.waveOrbView.setMode(FloatingWaveOrbView.Mode.LISTENING)
            }
            MicUiState.PROCESSING -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_processing)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic_off)
                vb.waveOrbView.setMode(FloatingWaveOrbView.Mode.PROCESSING)
            }
            MicUiState.ERROR -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_idle)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic)
                vb.waveOrbView.setMode(FloatingWaveOrbView.Mode.ERROR)
            }
            else -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_idle)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic)
                vb.waveOrbView.setMode(FloatingWaveOrbView.Mode.IDLE)
            }
        }
    }

    private fun startForegroundMicSafely() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.notif_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply { setShowBadge(false) }
                )
            }
            val openPending = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notif_listening_active))
                .setContentIntent(openPending)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
        } catch (_: Throwable) {
        }
    }

    private fun stopForegroundSafely() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    private fun performTick() {
        getVibrator()?.takeIf { it.hasVibrator() }?.vibrate(
            VibrationEffect.createOneShot(10L, VibrationEffect.DEFAULT_AMPLITUDE)
        )
    }

    private fun performDoubleTick() {
        getVibrator()?.takeIf { it.hasVibrator() }?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0L, 45L, 70L, 45L), -1)
        )
    }

    private fun getVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val CHANNEL_ID = "ai_voice_overlay_mic"
        private const val NOTIFICATION_ID = 4201
        private const val VISIBILITY_THROTTLE_MS = 180L

        @Volatile
        private var instance: VoiceOverlayAccessibilityService? = null

        fun isRunning(): Boolean = instance != null

        fun notifySettingsChanged() {
            instance?.mainHandler?.post {
                instance?.refreshVisibility()
            }
        }
    }
}
