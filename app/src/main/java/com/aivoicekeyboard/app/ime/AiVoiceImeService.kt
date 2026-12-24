package com.aivoicekeyboard.app.ime

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.InputConnection
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.audio.ContinuousVoiceController
import com.aivoicekeyboard.app.engine.SttDispatcher
import com.aivoicekeyboard.app.engine.TextPostProcessor
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.MicUiState
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AiVoiceImeService : InputMethodService() {

    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var sttDispatcher: SttDispatcher
    private lateinit var voiceController: ContinuousVoiceController
    private val postProcessor = TextPostProcessor()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var listening = false
    private var transcriptionJob: Job? = null
    private val transcriptionMutex = Mutex()
    private var statusView: TextView? = null
    private var micButton: Button? = null
    private var languageButton: Button? = null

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
                    if (state == MicUiState.ERROR || state == MicUiState.IDLE) {
                        listening = false
                        micButton?.text = "🎤"
                    }
                    val text = message ?: when (state) {
                        MicUiState.LISTENING -> "सुन रहा हूँ…"
                        MicUiState.PROCESSING -> "लिख रहा हूँ…"
                        MicUiState.PAUSED -> "रुका"
                        MicUiState.ERROR -> "Mic error"
                        MicUiState.IDLE -> "तैयार"
                        MicUiState.OFFLINE_READY -> "Offline ready"
                    }
                    statusView?.text = text
                    micButton?.text = if (listening) "■" else "🎤"
                }

                override fun onAudioLevel(normalized: Float) = Unit

                override fun onUtteranceReady(
                    pcm: ShortArray,
                    engine: SttEngine,
                    language: VoiceLanguage
                ) {
                    val origin = currentInputConnection
                    val before = origin?.getTextBeforeCursor(64, 0)
                    transcribeAndCommit(pcm, engine, language, origin, before)
                }

                override fun onIdleAutoOff() {
                    listening = false
                    micButton?.text = "🎤"
                }
            }
        )
    }

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.input_method_voice, null)
        statusView = view.findViewById(R.id.imeStatus)
        micButton = view.findViewById(R.id.imeMic)
        languageButton = view.findViewById(R.id.imeLanguage)

        micButton?.setOnClickListener {
            if (listening) {
                listening = false
                voiceController.onStopListening()
            } else {
                listening = true
                voiceController.onStartListening(uiPrefs.selectedEngine, uiPrefs.selectedLanguage)
            }
        }

        languageButton?.setOnClickListener {
            val next = when (uiPrefs.selectedLanguage) {
                VoiceLanguage.HINDI -> VoiceLanguage.ENGLISH
                VoiceLanguage.ENGLISH -> VoiceLanguage.HINGLISH
                VoiceLanguage.HINGLISH -> VoiceLanguage.HINDI
            }
            uiPrefs.selectedLanguage = next
            languageButton?.text = next.label
            voiceController.onConfigChanged(uiPrefs.selectedEngine, next)
        }

        languageButton?.text = uiPrefs.selectedLanguage.label
        statusView?.text = "तैयार"
        return view
    }

    override fun onStartInputView(info: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        postProcessor.reset()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (listening) {
            listening = false
            voiceController.onStopListening()
        }
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        voiceController.onStopListening()
        transcriptionJob?.cancel()
        serviceScope.launch { sttDispatcher.release() }.invokeOnCompletion { serviceScope.cancel() }
        super.onDestroy()
    }

    private fun transcribeAndCommit(
        pcm: ShortArray,
        engine: SttEngine,
        language: VoiceLanguage,
        origin: InputConnection?,
        before: CharSequence?
    ) {
        transcriptionJob = serviceScope.launch(Dispatchers.IO) {
            transcriptionMutex.withLock {
                val result = sttDispatcher.transcribeWithFallback(pcm, engine, language)
                val text = result.text ?: return@withLock
                serviceScope.launch(Dispatchers.Main) {
                    val ic = currentInputConnection
                    if (ic == null || ic !== origin) return@launch
                    val cleaned = postProcessor.process(text, before) ?: return@launch
                    ic.commitText(cleaned, 1)
                    statusView?.text = "✓ ${result.usedEngine.label}"
                }
            }
        }
    }
}
