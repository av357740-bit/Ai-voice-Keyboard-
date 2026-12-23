package com.aivoicekeyboard.app.ui

import android.Manifest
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
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.audio.ContinuousVoiceController
import com.aivoicekeyboard.app.databinding.OverlayFloatingMicBinding
import com.aivoicekeyboard.app.engine.SileroVadDetector
import com.aivoicekeyboard.app.engine.SttDispatcher
import com.aivoicekeyboard.app.engine.TextPostProcessor
import com.aivoicekeyboard.app.ime.ImeTextBridge
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.MicUiState
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Optional draggable Floating Mic Popup overlay.
 * Tap bubble → expands compact mic pill → tap Mic to speak continuously anywhere
 * (video stays playing because ContinuousVoiceController never requests AudioFocus).
 *
 * Inserts text directly into the active field via ImeTextBridge when AI Voice Keyboard is open;
 * otherwise copies cleanly to clipboard so nothing spoken is lost.
 */
class FloatingMicService : Service() {

    private var windowManager: WindowManager? = null
    private var binding: OverlayFloatingMicBinding? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var sttDispatcher: SttDispatcher
    private lateinit var voiceController: ContinuousVoiceController
    private var sileroVad: SileroVadDetector? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transcribeMutex = Mutex()
    private val postProcessor = TextPostProcessor()

    private var isExpanded = false
    private var isListening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        sttDispatcher = SttDispatcher(this, securePrefs)

        voiceController = ContinuousVoiceController(
            context = this,
            uiPrefs = uiPrefs,
            callbacks = object : ContinuousVoiceController.Callbacks {
                override fun onMicStateChanged(state: MicUiState, message: String?) {
                    updatePopupUi(state, message)
                }

                override fun onAudioLevel(normalized: Float) {
                    // Compact popup shows color/state rather than full waveform bars.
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
                    updatePopupUi(MicUiState.IDLE, "Auto-Off")
                }
            }
        )

        if (sttDispatcher.modelManager.isSileroVadReady()) {
            SileroVadDetector.tryCreate(
                sttDispatcher.modelManager.getSileroVadFile().absolutePath
            )?.let {
                sileroVad = it
                voiceController.setCustomVad(it)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            uiPrefs.floatingPopupEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
            uiPrefs.floatingPopupEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundSafely()
        ensureOverlayAdded()
        return START_STICKY
    }

    override fun onDestroy() {
        isListening = false
        voiceController.onStopListening()
        sileroVad?.release()
        sileroVad = null
        removeOverlay()
        serviceScope.launch {
            sttDispatcher.release()
        }.invokeOnCompletion {
            serviceScope.cancel()
        }
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        ensureNotificationChannel()
        val notif = buildNotification()
        try {
            val hasMicPerm = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMicPerm) {
                startForeground(
                    NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
        } catch (_: Throwable) {
            // Avoid crash if ROM restricts microphone FGS before tap; user can still open app.
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingMicService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_popup_active))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(R.drawable.ic_close, getString(R.string.btn_stop_popup), stopIntent)
            .build()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayAdded() {
        if (binding != null) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val vb = OverlayFloatingMicBinding.inflate(LayoutInflater.from(this))
        binding = vb

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 320
        }
        layoutParams = params

        // Draggable collapsed bubble; short tap expands popup panel.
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
                            p.x = startX + dx
                            p.y = startY + dy
                            try {
                                windowManager?.updateViewLayout(vb.root, p)
                            } catch (_: Throwable) {
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            setExpanded(true)
                        }
                        return true
                    }
                }
                return false
            }
        })

        vb.btnFloatMic.setOnClickListener { toggleFloatingMic() }
        vb.btnFloatCollapse.setOnClickListener {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            )
            setExpanded(false)
        }
        vb.btnFloatClose.setOnClickListener {
            if (isExpanded) {
                setExpanded(false)
            } else {
                uiPrefs.floatingPopupEnabled = false
                stopSelf()
            }
        }
        vb.btnFloatClose.setOnLongClickListener {
            uiPrefs.floatingPopupEnabled = false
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

    private fun setExpanded(expand: Boolean) {
        isExpanded = expand
        val vb = binding ?: return
        vb.bubbleCollapsed.visibility = if (expand) View.GONE else View.VISIBLE
        vb.panelExpanded.visibility = if (expand) View.VISIBLE else View.GONE
    }

    private fun toggleFloatingMic() {
        if (isListening) {
            isListening = false
            voiceController.onStopListening()
            updatePopupUi(MicUiState.IDLE, getString(R.string.float_tap_to_speak))
            return
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPerm) {
            Toast.makeText(this, R.string.mic_permission_needed, Toast.LENGTH_SHORT).show()
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            return
        }

        isListening = true
        postProcessor.reset()
        voiceController.onStartListening(uiPrefs.selectedEngine, uiPrefs.selectedLanguage)
    }

    private fun handleUtterance(pcm: ShortArray, engine: SttEngine, language: VoiceLanguage) {
        serviceScope.launch {
            transcribeMutex.withLock {
                updatePopupUi(MicUiState.PROCESSING, "Processing…")
                val result = sttDispatcher.transcribeWithFallback(pcm, engine, language)
                if (result.text != null) {
                    val before = ImeTextBridge.getTextBeforeCursor(16)
                    val processed = postProcessor.process(result.text, before)
                    if (processed != null) {
                        val inserted = ImeTextBridge.commitFromPopup(processed)
                        if (!inserted) {
                            copyToClipboard(processed.trim())
                            Toast.makeText(
                                this@FloatingMicService,
                                "कॉपी हो गया: ${processed.trim().take(30)}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    updatePopupUi(
                        if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                        if (result.fellBackFrom != null) "Offline (Fallback)" else "Listening…"
                    )
                } else {
                    updatePopupUi(
                        if (isListening) MicUiState.LISTENING else MicUiState.IDLE,
                        result.errorMessage ?: "Error"
                    )
                }
            }
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("AI Voice", text))
    }

    private fun updatePopupUi(state: MicUiState, message: String?) {
        val vb = binding ?: return
        vb.tvFloatStatus.text = message ?: when (state) {
            MicUiState.LISTENING -> getString(R.string.status_listening)
            MicUiState.PROCESSING -> getString(R.string.status_processing)
            MicUiState.PAUSED -> getString(R.string.status_paused)
            MicUiState.ERROR -> getString(R.string.status_error)
            else -> getString(R.string.float_tap_to_speak)
        }

        when (state) {
            MicUiState.LISTENING -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_active)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic_off)
            }
            MicUiState.PROCESSING -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_processing)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic_off)
            }
            else -> {
                vb.btnFloatMic.setBackgroundResource(R.drawable.bg_mic_idle)
                vb.btnFloatMic.setImageResource(R.drawable.ic_mic)
            }
        }
    }

    private fun removeOverlay() {
        val view = binding?.root ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Throwable) {
        }
        binding = null
    }

    companion object {
        const val ACTION_STOP = "com.aivoicekeyboard.app.action.STOP_POPUP"
        private const val CHANNEL_ID = "ai_voice_floating_mic"
        private const val NOTIFICATION_ID = 4101

        fun start(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingMicService::class.java))
        }
    }
}
