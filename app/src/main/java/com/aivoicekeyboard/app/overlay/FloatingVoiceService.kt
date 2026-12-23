package com.aivoicekeyboard.app.overlay

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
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
import com.aivoicekeyboard.app.settings.VoiceHistoryStore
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
 * Play Protect-friendly Floating Voice Pill (NO AccessibilityService, NO keyboard replacement!).
 *
 * - Keeps the user's default keyboard (Gboard / Samsung) 100% untouched
 * - Single tap expands dark-glass pill with REAL live 9-bar glowing waveform
 * - Never requests AudioFocus, so background video/music keeps playing
 * - Auto-copies every transcript to Clipboard + saves to VoiceHistoryStore for 1-tap Paste
 * - Smooth edge-snap dragging with saved screen position
 */
class FloatingVoiceService : Service() {

    private var windowManager: WindowManager? = null
    private var binding: OverlayVoiceBubbleBinding? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var historyStore: VoiceHistoryStore
    private lateinit var sttDispatcher: SttDispatcher
    private lateinit var voiceController: ContinuousVoiceController
    private var sileroVad: SileroVadDetector? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transcribeMutex = Mutex()
    private val postProcessor = TextPostProcessor()

    private var isListening = false
    private var isExpanded = false
    private var lastCopiedText: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        historyStore = VoiceHistoryStore(this)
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
                    updateOverlayUi(MicUiState.IDLE, "Auto-Off")
                    mainHandler.postDelayed({
                        if (!isListening) setExpanded(false)
                    }, 1100L)
                }
            }
        )

        attachSileroIfReady()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            uiPrefs.overlayEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
            uiPrefs.overlayEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundSafely()
        ensureOverlayAttached()
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        isListening = false
        if (::voiceController.isInitialized) {
            voiceController.onStopListening()
        }
        sileroVad?.release()
        sileroVad = null
        detachOverlay()
        serviceScope.launch {
            sttDispatcher.release()
        }.invokeOnCompletion {
            serviceScope.cancel()
        }
        super.onDestroy()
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

    private fun startForegroundSafely() {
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
            val stopPending = PendingIntent.getService(
                this,
                1,
                Intent(this, FloatingVoiceService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.notif_pill_ready))
                .setContentIntent(openPending)
                .setOngoing(true)
                .addAction(R.drawable.ic_close, getString(R.string.btn_stop_pill), stopPending)
                .build()

            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMic) {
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

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayAttached() {
        if (binding != null) return
        val wm = windowManager ?: return

        val vb = OverlayVoiceBubbleBinding.inflate(LayoutInflater.from(this))
        binding = vb

        val metrics = resources.displayMetrics
        val defaultX = (metrics.widthPixels - dp(68)).coerceAtLeast(16)
        val defaultY = (metrics.heightPixels * 0.56f).toInt()
        val savedX = uiPrefs.bubbleX
        val savedY = uiPrefs.bubbleY

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX >= 0) savedX.coerceIn(0, metrics.widthPixels - dp(56)) else defaultX
            y = if (savedY >= 0) savedY.coerceIn(dp(40), metrics.heightPixels - dp(110)) else defaultY
        }
        layoutParams = params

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
                            p.x = (startX + dx).coerceIn(0, metrics.widthPixels - dp(56))
                            p.y = (startY + dy).coerceIn(dp(36), metrics.heightPixels - dp(96))
                            safeUpdateLayout(vb.root, p)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            snapBubbleToEdge(vb.root, p, metrics.widthPixels)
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
                        safeUpdateLayout(vb.root, p)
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

        vb.btnFloatCopy.setOnClickListener {
            performTick()
            if (lastCopiedText.isNotEmpty()) {
                copyToClipboard(lastCopiedText)
                Toast.makeText(this, R.string.toast_copied_paste, Toast.LENGTH_SHORT).show()
            } else {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                )
            }
        }

        vb.btnFloatClose.setOnClickListener {
            performTick()
            stopListening()
            setExpanded(false)
        }

        vb.btnFloatClose.setOnLongClickListener {
            performDoubleTick()
            uiPrefs.overlayEnabled = false
            stopSelf()
            true
        }

        try {
            wm.addView(vb.root, params)
        } catch (_: Throwable) {
            binding = null
            stopSelf()
        }
    }

    private fun snapBubbleToEdge(view: View, params: WindowManager.LayoutParams, screenWidth: Int) {
        val targetX = if (params.x + dp(28) < screenWidth / 2) {
            dp(10)
        } else {
            (screenWidth - dp(66)).coerceAtLeast(dp(10))
        }
        val anim = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                params.x = va.animatedValue as Int
                safeUpdateLayout(view, params)
            }
        }
        anim.start()
        uiPrefs.bubbleX = targetX
        uiPrefs.bubbleY = params.y
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            windowManager?.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun detachOverlay() {
        val view = binding?.root ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
        }
        binding = null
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
        voiceController.onStartListening(uiPrefs.selectedEngine, uiPrefs.selectedLanguage)
    }

    private fun stopListening() {
        isListening = false
        if (::voiceController.isInitialized) {
            voiceController.onStopListening()
        }
        updateOverlayUi(MicUiState.IDLE, getString(R.string.status_idle))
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
                    val cleaned = postProcessor.process(result.text, null)?.trim()
                    if (!cleaned.isNullOrEmpty()) {
                        lastCopiedText = cleaned
                        copyToClipboard(cleaned)
                        historyStore.add(cleaned, result.usedEngine.label)
                        val preview = if (cleaned.length > 36) "${cleaned.take(36)}…" else cleaned
                        Toast.makeText(
                            this@FloatingVoiceService,
                            "✓ कॉपी: $preview",
                            Toast.LENGTH_SHORT
                        ).show()
                        updateOverlayUi(
                            if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                            if (result.fellBackFrom != null) "✓ Offline" else "✓ Copied!"
                        )
                    } else {
                        updateOverlayUi(
                            if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                            getString(R.string.status_listening)
                        )
                    }
                } else {
                    val err = result.errorMessage ?: "Error"
                    Toast.makeText(this@FloatingVoiceService, err, Toast.LENGTH_LONG).show()
                    updateOverlayUi(
                        if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                        err.take(18)
                    )
                }
            }
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("AI Voice", text))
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
        const val ACTION_STOP = "com.aivoicekeyboard.app.action.STOP_PILL"
        private const val CHANNEL_ID = "ai_voice_floating_pill"
        private const val NOTIFICATION_ID = 4301

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, FloatingVoiceService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingVoiceService::class.java))
        }
    }
}
