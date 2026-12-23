package com.aivoicekeyboard.app.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.audio.ContinuousVoiceController
import com.aivoicekeyboard.app.databinding.KeyboardViewBinding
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

/**
 * Custom InputMethodService with an AI Voice Strip (ChatGPT / Gemini / Sarvam style),
 * one-tap engine/language switching, Undo stack, and a full QWERTY / Symbols keyboard.
 *
 * Step 3 will attach the continuous no-AudioFocus AudioRecord + VAD pipeline to [voiceHook].
 */
class AiVoiceImeService : InputMethodService() {

    interface VoiceSessionHook {
        fun onStartListening(engine: SttEngine, language: VoiceLanguage)
        fun onStopListening()
        fun onConfigChanged(engine: SttEngine, language: VoiceLanguage)
    }

    private var binding: KeyboardViewBinding? = null
    private lateinit var uiPrefs: UiPrefs

    private var isSymbolsMode = false
    private var isShifted = false
    private var isCapsLock = false
    private var lastShiftTapMs = 0L

    private var micUiState = MicUiState.IDLE
    private var currentImeAction = EditorInfo.IME_ACTION_NONE
    private var enterKeyButton: ImageButton? = null
    private var shiftKeyButton: ImageButton? = null

    /** Tracks committed text lengths for field-safe Undo Last. */
    private val undoStack = ArrayDeque<Int>()
    private val maxUndoEntries = 30

    private val handler = Handler(Looper.getMainLooper())
    private var isBackspaceHeld = false
    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (!isBackspaceHeld) return
            deleteOneChar()
            handler.postDelayed(this, BACKSPACE_REPEAT_MS)
        }
    }

    /** Optional hook populated by the audio + VAD controller. */
    var voiceHook: VoiceSessionHook? = null
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var sttDispatcher: SttDispatcher
    private lateinit var voiceController: ContinuousVoiceController
    private var sileroVad: SileroVadDetector? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transcribeMutex = Mutex()
    private val textPostProcessor = TextPostProcessor()
    private var inputSessionToken = 0L

    override fun onCreate() {
        super.onCreate()
        ImeTextBridge.attach(this)
        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        sttDispatcher = SttDispatcher(this, securePrefs)

        voiceController = ContinuousVoiceController(
            context = this,
            uiPrefs = uiPrefs,
            callbacks = object : ContinuousVoiceController.Callbacks {
                override fun onMicStateChanged(state: MicUiState, message: String?) {
                    updateMicUi(state, message)
                }

                override fun onAudioLevel(normalized: Float) {
                    updateAudioLevel(normalized)
                }

                override fun onUtteranceReady(
                    pcm: ShortArray,
                    engine: SttEngine,
                    language: VoiceLanguage
                ) {
                    handleUtterance(pcm, engine, language)
                }

                override fun onIdleAutoOff() {
                    performDoubleTick()
                }
            }
        )
        voiceHook = voiceController
        maybeAttachSileroVad()
    }

    private fun maybeAttachSileroVad() {
        if (sileroVad != null) return
        val vadFile = sttDispatcher.modelManager.getSileroVadFile()
        if (sttDispatcher.modelManager.isSileroVadReady()) {
            SileroVadDetector.tryCreate(vadFile.absolutePath)?.let { created ->
                sileroVad = created
                voiceController.setCustomVad(created)
            }
        }
    }

    private fun handleUtterance(
        pcm: ShortArray,
        engine: SttEngine,
        language: VoiceLanguage
    ) {
        val capturedToken = inputSessionToken
        serviceScope.launch {
            transcribeMutex.withLock {
                updateMicUi(MicUiState.PROCESSING, "Processing (${engine.label})…")
                val result = sttDispatcher.transcribeWithFallback(pcm, engine, language)

                if (result.text != null) {
                    if (capturedToken == inputSessionToken) {
                        commitVoicePhrase(result.text)
                    }
                    if (result.fellBackFrom != null) {
                        Toast.makeText(
                            this@AiVoiceImeService,
                            "${result.fellBackFrom.label} → Offline (${result.errorMessage ?: "fallback"})",
                            Toast.LENGTH_SHORT
                        ).show()
                        updateMicUi(MicUiState.LISTENING, "Offline (Fallback)")
                    } else {
                        updateMicUi(MicUiState.LISTENING, "Listening…")
                    }
                } else {
                    val errText = result.errorMessage ?: "Error"
                    Toast.makeText(this@AiVoiceImeService, errText, Toast.LENGTH_SHORT).show()
                    updateMicUi(MicUiState.LISTENING, errText)
                }
            }
        }
    }

    private fun commitVoicePhrase(rawPhrase: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(16, 0)
        val processed = textPostProcessor.process(rawPhrase, before) ?: return
        commitTrackedText(processed)
    }

    override fun onCreateInputView(): View {
        val viewBinding = KeyboardViewBinding.inflate(layoutInflater)
        binding = viewBinding
        bindVoiceStrip(viewBinding)
        renderKeys(viewBinding.keysContainer)
        refreshChipStyles()
        updateMicUi(micUiState)
        return viewBinding.root
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        if (!restarting) {
            inputSessionToken++
            undoStack.clear()
            textPostProcessor.reset()
        }
        currentImeAction = (attribute?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        currentImeAction = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        maybeAttachSileroVad()
        voiceController.refreshSettings()
        refreshChipStyles()
        updateEnterKeyIcon()
        updateMicUi(micUiState)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopBackspaceRepeat()
        if (uiPrefs.autoStopOnKeyboardClose &&
            (micUiState == MicUiState.LISTENING || micUiState == MicUiState.PROCESSING)
        ) {
            voiceHook?.onStopListening()
        }
    }

    override fun onFinishInput() {
        super.onFinishInput()
        stopBackspaceRepeat()
        undoStack.clear()
    }

    override fun onDestroy() {
        ImeTextBridge.detach(this)
        stopBackspaceRepeat()
        voiceHook?.onStopListening()
        sileroVad?.release()
        sileroVad = null
        serviceScope.launch {
            sttDispatcher.release()
        }.invokeOnCompletion {
            serviceScope.cancel()
        }
        binding = null
        super.onDestroy()
    }

    private fun bindVoiceStrip(vb: KeyboardViewBinding) {
        vb.btnMicToggle.setOnClickListener {
            performTick()
            toggleMic()
        }

        vb.btnUndo.setOnClickListener {
            performTick()
            undoLastCommit()
        }

        vb.btnSettings.setOnClickListener {
            performTick()
            openSettings()
        }

        // Engine chips (1-tap switch)
        vb.chipOffline.setOnClickListener { selectEngine(SttEngine.OFFLINE) }
        vb.chipGroq.setOnClickListener { selectEngine(SttEngine.GROQ) }
        vb.chipSarvam.setOnClickListener { selectEngine(SttEngine.SARVAM) }

        // Language chips (1-tap switch)
        vb.chipLangHindi.setOnClickListener { selectLanguage(VoiceLanguage.HINDI) }
        vb.chipLangEnglish.setOnClickListener { selectLanguage(VoiceLanguage.ENGLISH) }
        vb.chipLangHinglish.setOnClickListener { selectLanguage(VoiceLanguage.HINGLISH) }

        // Quick punctuation chips for dictation
        vb.chipPuncDanda.setOnClickListener { commitTrackedText("। ") }
        vb.chipPuncComma.setOnClickListener { commitTrackedText(", ") }
        vb.chipPuncQuestion.setOnClickListener { commitTrackedText("? ") }
        vb.chipPuncPeriod.setOnClickListener { commitTrackedText(". ") }
    }

    private fun toggleMic() {
        if (micUiState == MicUiState.LISTENING || micUiState == MicUiState.PROCESSING) {
            voiceHook?.onStopListening()
            updateMicUi(MicUiState.IDLE)
            return
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPerm) {
            Toast.makeText(this, R.string.mic_permission_needed, Toast.LENGTH_SHORT).show()
            updateMicUi(MicUiState.ERROR)
            openSettings()
            return
        }

        updateMicUi(MicUiState.LISTENING)
        if (voiceHook != null) {
            voiceHook?.onStartListening(uiPrefs.selectedEngine, uiPrefs.selectedLanguage)
        } else {
            Toast.makeText(this, R.string.step3_audio_hint, Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectEngine(engine: SttEngine) {
        performTick()
        uiPrefs.selectedEngine = engine
        refreshChipStyles()
        voiceHook?.onConfigChanged(engine, uiPrefs.selectedLanguage)
    }

    private fun selectLanguage(language: VoiceLanguage) {
        performTick()
        uiPrefs.selectedLanguage = language
        refreshChipStyles()
        voiceHook?.onConfigChanged(uiPrefs.selectedEngine, language)
    }

    private fun refreshChipStyles() {
        val vb = binding ?: return
        val engine = uiPrefs.selectedEngine
        val language = uiPrefs.selectedLanguage

        applyChipStyle(vb.chipOffline, engine == SttEngine.OFFLINE)
        applyChipStyle(vb.chipGroq, engine == SttEngine.GROQ)
        applyChipStyle(vb.chipSarvam, engine == SttEngine.SARVAM)

        applyChipStyle(vb.chipLangHindi, language == VoiceLanguage.HINDI)
        applyChipStyle(vb.chipLangEnglish, language == VoiceLanguage.ENGLISH)
        applyChipStyle(vb.chipLangHinglish, language == VoiceLanguage.HINGLISH)
    }

    private fun applyChipStyle(chip: TextView, selected: Boolean) {
        chip.setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        chip.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.accent_on_primary else R.color.chip_text
            )
        )
        chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    fun updateMicUi(state: MicUiState, customMessage: String? = null) {
        micUiState = state
        val vb = binding ?: return

        val statusText = customMessage ?: when (state) {
            MicUiState.IDLE -> getString(R.string.status_idle)
            MicUiState.LISTENING -> getString(R.string.status_listening)
            MicUiState.PROCESSING -> getString(R.string.status_processing)
            MicUiState.PAUSED -> getString(R.string.status_paused)
            MicUiState.OFFLINE_READY -> getString(R.string.status_offline_ready)
            MicUiState.ERROR -> getString(R.string.status_error)
        }
        vb.tvStatus.text = statusText

        val dotColorRes = when (state) {
            MicUiState.IDLE, MicUiState.OFFLINE_READY -> R.color.status_idle
            MicUiState.LISTENING -> R.color.status_listening
            MicUiState.PROCESSING -> R.color.status_processing
            MicUiState.PAUSED -> R.color.status_paused
            MicUiState.ERROR -> R.color.status_error
        }
        (vb.statusDot.background?.mutate() as? GradientDrawable)?.setColor(
            ContextCompat.getColor(this, dotColorRes)
        )

        when (state) {
            MicUiState.LISTENING -> {
                vb.btnMicToggle.setBackgroundResource(R.drawable.bg_mic_active)
                vb.btnMicToggle.setImageResource(R.drawable.ic_mic_off)
                vb.waveformView.setState(listening = true, processing = false)
            }
            MicUiState.PROCESSING -> {
                vb.btnMicToggle.setBackgroundResource(R.drawable.bg_mic_processing)
                vb.btnMicToggle.setImageResource(R.drawable.ic_mic_off)
                vb.waveformView.setState(listening = false, processing = true)
            }
            else -> {
                vb.btnMicToggle.setBackgroundResource(R.drawable.bg_mic_idle)
                vb.btnMicToggle.setImageResource(R.drawable.ic_mic)
                vb.waveformView.setState(listening = false, processing = false)
            }
        }
    }

    /** Public helper for Step 3 to push normalized audio amplitude into the live waveform. */
    fun updateAudioLevel(normalized: Float) {
        binding?.waveformView?.setLevel(normalized)
    }

    /** Commits text and tracks its length so Undo Last can remove it safely. */
    fun commitTrackedText(text: String) {
        val ic = currentInputConnection ?: return
        if (text.isEmpty()) return
        ic.commitText(text, 1)
        if (undoStack.size >= maxUndoEntries) {
            undoStack.removeFirst()
        }
        undoStack.addLast(text.length)
    }

    private fun undoLastCommit() {
        val ic = currentInputConnection ?: return
        val length = undoStack.removeLastOrNull() ?: return
        if (length > 0) {
            ic.deleteSurroundingText(length, 0)
        }
    }

    private fun openSettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun renderKeys(container: LinearLayout) {
        container.removeAllViews()
        enterKeyButton = null
        shiftKeyButton = null

        val rows = if (isSymbolsMode) SYMBOL_ROWS else QWERTY_ROWS

        // Row 1
        container.addView(buildCharRow(rows[0], sidePaddingDp = 0))
        // Row 2
        val row2Pad = if (isSymbolsMode) 0 else 16
        container.addView(buildCharRow(rows[1], sidePaddingDp = row2Pad))
        // Row 3: Shift / Symbol-page + chars + Backspace
        container.addView(buildThirdRow(rows[2]))
        // Row 4: ?123/ABC + Globe + , + Space + . + Enter
        container.addView(buildBottomRow())
        updateShiftIcon()
        updateEnterKeyIcon()
    }

    private fun buildCharRow(keys: List<String>, sidePaddingDp: Int): LinearLayout {
        val row = createKeyRow(sidePaddingDp)
        for (raw in keys) {
            val label = if (!isSymbolsMode && (isShifted || isCapsLock)) raw.uppercase() else raw
            val btn = createTextKey(label, weight = 1f, isAction = false) {
                performTick()
                commitTrackedText(label)
                if (!isSymbolsMode && isShifted && !isCapsLock) {
                    isShifted = false
                    binding?.keysContainer?.let { renderKeys(it) }
                }
            }
            row.addView(btn)
        }
        return row
    }

    private fun buildThirdRow(keys: List<String>): LinearLayout {
        val row = createKeyRow(sidePaddingDp = 0)

        if (!isSymbolsMode) {
            val shiftBtn = createIconKey(
                iconRes = R.drawable.ic_shift,
                contentDesc = getString(R.string.cd_shift),
                weight = 1.45f,
                isAction = true
            ) {
                performTick()
                val now = SystemClock.uptimeMillis()
                if (isShifted && (now - lastShiftTapMs) < DOUBLE_TAP_MS) {
                    isCapsLock = true
                    isShifted = true
                } else if (isCapsLock) {
                    isCapsLock = false
                    isShifted = false
                } else {
                    isShifted = !isShifted
                }
                lastShiftTapMs = now
                binding?.keysContainer?.let { renderKeys(it) }
            }
            shiftKeyButton = shiftBtn
            row.addView(shiftBtn)
        } else {
            row.addView(
                createTextKey("~", weight = 1.45f, isAction = true) {
                    performTick()
                    commitTrackedText("~")
                }
            )
        }

        for (raw in keys) {
            val label = if (!isSymbolsMode && (isShifted || isCapsLock)) raw.uppercase() else raw
            val btn = createTextKey(label, weight = 1f, isAction = false) {
                performTick()
                commitTrackedText(label)
                if (!isSymbolsMode && isShifted && !isCapsLock) {
                    isShifted = false
                    binding?.keysContainer?.let { renderKeys(it) }
                }
            }
            row.addView(btn)
        }

        val backspaceBtn = createBackspaceKey(weight = 1.45f)
        row.addView(backspaceBtn)
        return row
    }

    private fun buildBottomRow(): LinearLayout {
        val row = createKeyRow(sidePaddingDp = 0)

        // Toggle ABC / ?123
        row.addView(
            createTextKey(
                label = if (isSymbolsMode) "ABC" else "?123",
                weight = 1.35f,
                isAction = true,
                textSizeSp = 13f
            ) {
                performTick()
                isSymbolsMode = !isSymbolsMode
                binding?.keysContainer?.let { renderKeys(it) }
            }
        )

        // Globe / Keyboard Switcher
        row.addView(
            createIconKey(
                iconRes = R.drawable.ic_globe,
                contentDesc = getString(R.string.cd_globe),
                weight = 1.0f,
                isAction = true
            ) {
                performTick()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showInputMethodPicker()
            }
        )

        row.addView(
            createTextKey(if (isSymbolsMode) "!" else ",", weight = 0.9f, isAction = false) {
                performTick()
                commitTrackedText(if (isSymbolsMode) "!" else ",")
            }
        )

        row.addView(
            createTextKey("AI Voice", weight = 3.8f, isAction = false, textSizeSp = 12f) {
                performTick()
                commitTrackedText(" ")
            }
        )

        row.addView(
            createTextKey(if (isSymbolsMode) "?" else ".", weight = 0.9f, isAction = false) {
                performTick()
                commitTrackedText(if (isSymbolsMode) "?" else ".")
            }
        )

        val enterBtn = createIconKey(
            iconRes = R.drawable.ic_enter,
            contentDesc = getString(R.string.cd_enter),
            weight = 1.45f,
            isAction = true,
            isAccent = true
        ) {
            performTick()
            handleEnterAction()
        }
        enterKeyButton = enterBtn
        row.addView(enterBtn)
        return row
    }

    private fun updateShiftIcon() {
        val btn = shiftKeyButton ?: return
        val tintColor = when {
            isCapsLock -> ContextCompat.getColor(this, R.color.accent_primary)
            isShifted -> ContextCompat.getColor(this, R.color.text_primary)
            else -> ContextCompat.getColor(this, R.color.text_secondary)
        }
        btn.setColorFilter(tintColor)
    }

    private fun updateEnterKeyIcon() {
        val btn = enterKeyButton ?: return
        val iconRes = when (currentImeAction) {
            EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_search
            EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send
            else -> R.drawable.ic_enter
        }
        btn.setImageResource(iconRes)
    }

    private fun handleEnterAction() {
        val ic = currentInputConnection ?: return
        val handled = when (currentImeAction) {
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_NEXT,
            EditorInfo.IME_ACTION_DONE -> ic.performEditorAction(currentImeAction)
            else -> false
        }
        if (!handled) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun deleteOneChar() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBackspaceKey(weight: Float): ImageButton {
        val btn = createIconKey(
            iconRes = R.drawable.ic_backspace,
            contentDesc = getString(R.string.cd_backspace),
            weight = weight,
            isAction = true,
            onClick = {}
        )
        btn.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    performTick()
                    deleteOneChar()
                    isBackspaceHeld = true
                    handler.postDelayed(backspaceRepeatRunnable, BACKSPACE_INITIAL_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    stopBackspaceRepeat()
                    true
                }
                else -> false
            }
        }
        return btn
    }

    private fun stopBackspaceRepeat() {
        isBackspaceHeld = false
        handler.removeCallbacks(backspaceRepeatRunnable)
    }

    private fun createKeyRow(sidePaddingDp: Int): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply {
                bottomMargin = dp(5)
            }
            val pad = dp(sidePaddingDp)
            setPadding(pad, 0, pad, 0)
        }
    }

    private fun createTextKey(
        label: String,
        weight: Float,
        isAction: Boolean,
        textSizeSp: Float = 18f,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            setTextColor(ContextCompat.getColor(this@AiVoiceImeService, R.color.key_text))
            setBackgroundResource(if (isAction) R.drawable.bg_key_action else R.drawable.bg_key)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                weight
            ).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createIconKey(
        iconRes: Int,
        contentDesc: String,
        weight: Float,
        isAction: Boolean,
        isAccent: Boolean = false,
        onClick: () -> Unit
    ): ImageButton {
        return ImageButton(this).apply {
            setImageResource(iconRes)
            contentDescription = contentDesc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(10)
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(
                when {
                    isAccent -> R.drawable.bg_key_accent
                    isAction -> R.drawable.bg_key_action
                    else -> R.drawable.bg_key
                }
            )
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                weight
            ).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun performTick() {
        val vibrator: Vibrator? = getVibrator()
        if (vibrator?.hasVibrator() == true) {
            vibrator.vibrate(VibrationEffect.createOneShot(10L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun performDoubleTick() {
        val vibrator: Vibrator? = getVibrator()
        if (vibrator?.hasVibrator() == true) {
            val timings = longArrayOf(0L, 45L, 70L, 45L)
            vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
    }

    private fun getVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val DOUBLE_TAP_MS = 350L
        private const val BACKSPACE_INITIAL_DELAY_MS = 400L
        private const val BACKSPACE_REPEAT_MS = 55L

        private val QWERTY_ROWS = listOf(
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
            listOf("z", "x", "c", "v", "b", "n", "m")
        )

        private val SYMBOL_ROWS = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("@", "#", "$", "%", "&", "-", "+", "(", ")"),
            listOf("=", "/", ":", ";", "\"", "'", "_")
        )
    }
}
