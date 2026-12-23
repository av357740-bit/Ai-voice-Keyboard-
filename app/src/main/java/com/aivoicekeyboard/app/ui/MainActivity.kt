package com.aivoicekeyboard.app.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.audio.NoFocusAudioRecorder
import com.aivoicekeyboard.app.databinding.ActivityMainBinding
import com.aivoicekeyboard.app.engine.DownloadState
import com.aivoicekeyboard.app.engine.OfflineModelSpec
import com.aivoicekeyboard.app.engine.SttDispatcher
import com.aivoicekeyboard.app.overlay.FloatingWaveOrbView
import com.aivoicekeyboard.app.overlay.VoiceOverlayAccessibilityService
import com.aivoicekeyboard.app.settings.GroqQuotaTracker
import com.aivoicekeyboard.app.settings.IdleTimeoutOption
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.NoiseGateLevel
import com.aivoicekeyboard.app.settings.PauseDurationOption
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceLanguage
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Wispr Flow-style setup & settings screen (NO keyboard replacement!).
 * - Keeps the user's default keyboard (Gboard / Samsung) completely intact
 * - Sets up Mic + Accessibility floating voice bubble (auto-show/hide with keyboard)
 * - Real live in-app Mic & AI test with [FloatingWaveOrbView]
 * - Offline (sherpa-onnx) + Groq + Sarvam (saaras:v4) + ANY OpenAI-compatible Custom AI
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var sttDispatcher: SttDispatcher

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null

    // Live in-app mic test state
    private var testRecorder: NoFocusAudioRecorder? = null
    private val testSamplesLock = Any()
    private var testSamples = ShortArray(TEST_MAX_SAMPLES)
    private var testSampleCount = 0
    private var isLiveTesting = false

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshSetupStatus()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshSetupStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        sttDispatcher = SttDispatcher(this, securePrefs)

        bindOnboardingControls()
        bindLiveMicTest()
        bindEngineAndLanguageControls()
        bindOfflineModelCard()
        bindGroqCard()
        bindSarvamCard()
        bindCustomAiCard()
        bindVoiceControls()
        bindAboutCard()
        setupExitConfirmation()

        refreshAllUi()
    }

    override fun onResume() {
        super.onResume()
        refreshAllUi()
        VoiceOverlayAccessibilityService.notifySettingsChanged()
    }

    override fun onPause() {
        if (isLiveTesting) {
            stopAndCancelLiveTest()
        }
        super.onPause()
    }

    override fun onDestroy() {
        stopAndCancelLiveTest()
        downloadJob?.cancel()
        activityScope.launch { sttDispatcher.release() }
            .invokeOnCompletion { activityScope.cancel() }
        super.onDestroy()
    }

    private fun bindOnboardingControls() {
        binding.btnGrantMic.setOnClickListener {
            if (!hasMicPermission()) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        binding.btnEnableOverlay.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Throwable) {
                Toast.makeText(this, "Accessibility Settings नहीं खुल सकी", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnOpenAppInfo.setOnClickListener {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Throwable) {
                Toast.makeText(this, "App Info नहीं खुल सकी", Toast.LENGTH_SHORT).show()
            }
        }

        binding.switchOverlayEnabled.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.overlayEnabled = isChecked
            VoiceOverlayAccessibilityService.notifySettingsChanged()
        }
        binding.switchOnlyWithKeyboard.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.showOnlyWithKeyboard = isChecked
            VoiceOverlayAccessibilityService.notifySettingsChanged()
        }
        binding.switchAutoStopHide.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.autoStopWhenBubbleHides = isChecked
        }
    }

    private fun bindLiveMicTest() {
        binding.btnLiveTest.setOnClickListener {
            if (!isLiveTesting) {
                startLiveTest()
            } else {
                stopAndTranscribeLiveTest()
            }
        }
    }

    private fun startLiveTest() {
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            binding.tvLiveTestResult.text = getString(R.string.mic_permission_needed)
            return
        }

        synchronized(testSamplesLock) {
            testSampleCount = 0
        }

        val recorder = NoFocusAudioRecorder(
            context = this,
            onFrame = { frame, count, rms ->
                synchronized(testSamplesLock) {
                    val room = testSamples.size - testSampleCount
                    val toCopy = if (count < room) count else room
                    if (toCopy > 0) {
                        System.arraycopy(frame, 0, testSamples, testSampleCount, toCopy)
                        testSampleCount += toCopy
                    }
                }
                val visual = (rms * 10f).coerceIn(0f, 1f)
                runOnUiThread {
                    if (isLiveTesting) {
                        binding.testWaveOrb.setAudioLevel(visual)
                    }
                }
            },
            onError = { err ->
                runOnUiThread {
                    isLiveTesting = false
                    binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.ERROR)
                    binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
                    binding.tvLiveTestResult.text = "Mic error: $err"
                }
            }
        )

        if (recorder.start()) {
            testRecorder = recorder
            isLiveTesting = true
            binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.LISTENING)
            binding.btnLiveTest.text = getString(R.string.btn_live_test_stop)
            binding.tvLiveTestResult.text = "बोलिए… (वेव चलती दिखेगी; चुप रहने पर शांत रहेगी)"
        }
    }

    private fun stopAndTranscribeLiveTest() {
        isLiveTesting = false
        testRecorder?.stop()
        testRecorder = null

        val pcm = synchronized(testSamplesLock) {
            testSamples.copyOf(testSampleCount)
        }

        if (pcm.size < 4000) {
            binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.IDLE)
            binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
            binding.tvLiveTestResult.text = "बहुत छोटा ऑडियो — कम से कम 1–2 सेकंड बोलें"
            return
        }

        val engine = uiPrefs.selectedEngine
        val language = uiPrefs.selectedLanguage
        val seconds = pcm.size / 16000f
        binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.PROCESSING)
        binding.btnLiveTest.isEnabled = false
        binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
        binding.tvLiveTestResult.text = String.format(
            Locale.US,
            "%s से %.1fs ऑडियो ट्रांसक्राइब हो रहा है…",
            engine.label,
            seconds
        )

        activityScope.launch {
            val result = sttDispatcher.transcribeWithFallback(pcm, engine, language)
            binding.btnLiveTest.isEnabled = true
            if (result.text != null) {
                binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.IDLE)
                val prefix = if (result.fellBackFrom != null) {
                    "⚠️ ${result.fellBackFrom.label} फेल (${result.errorMessage}) → Offline नतीजा:\n"
                } else {
                    "✅ ${result.usedEngine.label} काम कर रहा है:\n"
                }
                binding.tvLiveTestResult.text = "$prefix\"${result.text.ifBlank { "(कोई शब्द नहीं मिला)" }}\""
            } else {
                binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.ERROR)
                binding.tvLiveTestResult.text = "❌ ${result.usedEngine.label} फेल: ${result.errorMessage ?: "Unknown error"}"
            }
            refreshApiStatuses()
        }
    }

    private fun stopAndCancelLiveTest() {
        isLiveTesting = false
        testRecorder?.stop()
        testRecorder = null
        if (::binding.isInitialized) {
            binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.IDLE)
            binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
            binding.btnLiveTest.isEnabled = true
        }
    }

    private fun bindEngineAndLanguageControls() {
        binding.mainChipOffline.setOnClickListener { selectEngine(SttEngine.OFFLINE) }
        binding.mainChipGroq.setOnClickListener { selectEngine(SttEngine.GROQ) }
        binding.mainChipSarvam.setOnClickListener { selectEngine(SttEngine.SARVAM) }
        binding.mainChipCustom.setOnClickListener { selectEngine(SttEngine.CUSTOM) }

        binding.mainChipHindi.setOnClickListener { selectLanguage(VoiceLanguage.HINDI) }
        binding.mainChipEnglish.setOnClickListener { selectLanguage(VoiceLanguage.ENGLISH) }
        binding.mainChipHinglish.setOnClickListener { selectLanguage(VoiceLanguage.HINGLISH) }

        binding.switchAutoFallback.isChecked = securePrefs.autoFallbackToOffline
        binding.switchAutoFallback.setOnCheckedChangeListener { _, isChecked ->
            securePrefs.autoFallbackToOffline = isChecked
        }
    }

    private fun bindOfflineModelCard() {
        binding.chipModelTiny.setOnClickListener { selectOfflineModel(OfflineModelSpec.WHISPER_TINY) }
        binding.chipModelBase.setOnClickListener { selectOfflineModel(OfflineModelSpec.WHISPER_BASE) }
        binding.chipModelDolphin.setOnClickListener { selectOfflineModel(OfflineModelSpec.DOLPHIN_INDIC) }

        binding.btnDownloadModel.setOnClickListener {
            if (downloadJob?.isActive == true) {
                downloadJob?.cancel()
                downloadJob = null
                binding.progressOfflineDownload.visibility = View.GONE
                binding.btnDownloadModel.text = getString(R.string.btn_download_model)
                refreshOfflineStatus()
                return@setOnClickListener
            }

            val spec = OfflineModelSpec.fromId(securePrefs.selectedOfflineModelId)
            binding.progressOfflineDownload.visibility = View.VISIBLE
            binding.progressOfflineDownload.progress = 0
            binding.btnDownloadModel.text = getString(R.string.btn_cancel_download)
            binding.btnDeleteModel.isEnabled = false

            downloadJob = activityScope.launch {
                val result = try {
                    sttDispatcher.modelManager.downloadAndInstall(spec) { progress ->
                        runOnUiThread {
                            binding.progressOfflineDownload.progress = progress.percent
                            binding.tvOfflineStatus.text = progress.statusText
                        }
                    }
                } catch (_: CancellationException) {
                    DownloadState.Failed("डाउनलोड रोक दिया गया")
                }

                binding.btnDownloadModel.text = getString(R.string.btn_download_model)
                binding.btnDeleteModel.isEnabled = true

                when (result) {
                    is DownloadState.Completed -> {
                        binding.progressOfflineDownload.progress = 100
                        Toast.makeText(
                            this@MainActivity,
                            "${result.spec.displayName} तैयार है ✅",
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshOfflineStatus()
                    }
                    is DownloadState.Failed -> {
                        binding.progressOfflineDownload.visibility = View.GONE
                        binding.tvOfflineStatus.text = result.message
                    }
                    else -> Unit
                }
            }
        }

        binding.btnDeleteModel.setOnClickListener {
            val spec = OfflineModelSpec.fromId(securePrefs.selectedOfflineModelId)
            sttDispatcher.modelManager.deleteModel(spec)
            Toast.makeText(this, "${spec.displayName} हटाया गया", Toast.LENGTH_SHORT).show()
            refreshOfflineStatus()
        }
    }

    private fun bindGroqCard() {
        binding.chipGroqTurbo.setOnClickListener {
            securePrefs.groqModel = KeystoreSecurePrefs.DEFAULT_GROQ_MODEL
            refreshChipStyles()
        }
        binding.chipGroqLarge.setOnClickListener {
            securePrefs.groqModel = KeystoreSecurePrefs.GROQ_MODEL_ACCURATE
            refreshChipStyles()
        }
        binding.btnGroqGetKey.setOnClickListener { openUrl("https://console.groq.com/keys") }
        binding.btnGroqPaste.setOnClickListener { pasteClipboardInto(binding.etGroqKey) }
        binding.btnGroqClear.setOnClickListener {
            securePrefs.groqApiKey = ""
            binding.etGroqKey.setText("")
            refreshApiStatuses()
        }
        binding.btnGroqTestSave.setOnClickListener {
            val candidate = KeystoreSecurePrefs.sanitizeKey(binding.etGroqKey.text?.toString().orEmpty())
            if (candidate.isEmpty()) {
                binding.tvGroqStatus.text = "पहले API Key पेस्ट करें"
                return@setOnClickListener
            }
            binding.btnGroqTestSave.isEnabled = false
            binding.tvGroqStatus.text = "Groq से जाँच हो रही है…"
            activityScope.launch {
                val (ok, message) = sttDispatcher.groqEngine.testApiKey(candidate)
                if (ok) {
                    val saved = securePrefs.saveGroqKeyVerified(candidate)
                    if (saved) {
                        uiPrefs.selectedEngine = SttEngine.GROQ
                        binding.etGroqKey.setText("")
                        refreshChipStyles()
                        binding.tvGroqStatus.text = "$message (${KeystoreSecurePrefs.maskKey(candidate)})"
                    } else {
                        binding.tvGroqStatus.text = getString(R.string.key_save_failed)
                    }
                } else {
                    binding.tvGroqStatus.text = "❌ $message"
                }
                binding.btnGroqTestSave.isEnabled = true
            }
        }
    }

    private fun bindSarvamCard() {
        binding.btnSarvamGetKey.setOnClickListener { openUrl("https://dashboard.sarvam.ai/") }
        binding.btnSarvamPaste.setOnClickListener { pasteClipboardInto(binding.etSarvamKey) }
        binding.btnSarvamClear.setOnClickListener {
            securePrefs.sarvamApiKey = ""
            binding.etSarvamKey.setText("")
            refreshApiStatuses()
        }
        binding.btnSarvamTestSave.setOnClickListener {
            val candidate = KeystoreSecurePrefs.sanitizeKey(binding.etSarvamKey.text?.toString().orEmpty())
            if (candidate.isEmpty()) {
                binding.tvSarvamStatus.text = "पहले API Key पेस्ट करें"
                return@setOnClickListener
            }
            binding.btnSarvamTestSave.isEnabled = false
            binding.tvSarvamStatus.text = "Sarvam saaras:v4 से जाँच हो रही है…"
            activityScope.launch {
                val (ok, message) = sttDispatcher.sarvamEngine.testApiKey(candidate)
                if (ok) {
                    val saved = securePrefs.saveSarvamKeyVerified(candidate)
                    if (saved) {
                        uiPrefs.selectedEngine = SttEngine.SARVAM
                        binding.etSarvamKey.setText("")
                        refreshChipStyles()
                        binding.tvSarvamStatus.text = "$message (${KeystoreSecurePrefs.maskKey(candidate)})"
                    } else {
                        binding.tvSarvamStatus.text = getString(R.string.key_save_failed)
                    }
                } else {
                    binding.tvSarvamStatus.text = "❌ $message"
                }
                binding.btnSarvamTestSave.isEnabled = true
            }
        }
    }

    private fun bindCustomAiCard() {
        binding.etCustomBaseUrl.setText(securePrefs.customBaseUrl)
        binding.etCustomModel.setText(securePrefs.customModel)

        binding.btnCustomPaste.setOnClickListener { pasteClipboardInto(binding.etCustomKey) }
        binding.btnCustomClear.setOnClickListener {
            securePrefs.customApiKey = ""
            binding.etCustomKey.setText("")
            refreshApiStatuses()
        }
        binding.btnCustomTestSave.setOnClickListener {
            val baseUrl = binding.etCustomBaseUrl.text?.toString().orEmpty().trim()
            val model = binding.etCustomModel.text?.toString().orEmpty().trim()
                .ifEmpty { KeystoreSecurePrefs.DEFAULT_CUSTOM_MODEL }
            val candidate = KeystoreSecurePrefs.sanitizeKey(binding.etCustomKey.text?.toString().orEmpty())
            if (candidate.isEmpty()) {
                binding.tvCustomStatus.text = "पहले API Key पेस्ट करें"
                return@setOnClickListener
            }
            binding.btnCustomTestSave.isEnabled = false
            binding.tvCustomStatus.text = "Custom AI से जाँच हो रही है…"
            activityScope.launch {
                val (ok, message) = sttDispatcher.customEngine.testApiKey(baseUrl, candidate, model)
                if (ok) {
                    securePrefs.customBaseUrl = baseUrl
                    securePrefs.customModel = model
                    val saved = securePrefs.saveCustomKeyVerified(candidate)
                    if (saved) {
                        uiPrefs.selectedEngine = SttEngine.CUSTOM
                        binding.etCustomKey.setText("")
                        refreshChipStyles()
                        binding.tvCustomStatus.text = "$message (${KeystoreSecurePrefs.maskKey(candidate)})"
                    } else {
                        binding.tvCustomStatus.text = getString(R.string.key_save_failed)
                    }
                } else {
                    binding.tvCustomStatus.text = "❌ $message"
                }
                binding.btnCustomTestSave.isEnabled = true
            }
        }
    }

    private fun bindVoiceControls() {
        binding.chipTimeout5m.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.FIVE_MIN) }
        binding.chipTimeout10m.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.TEN_MIN) }
        binding.chipTimeout20m.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.TWENTY_MIN) }
        binding.chipTimeoutNever.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.NEVER) }

        binding.chipGateLow.setOnClickListener { selectNoiseGate(NoiseGateLevel.LOW) }
        binding.chipGateMed.setOnClickListener { selectNoiseGate(NoiseGateLevel.MEDIUM) }
        binding.chipGateHigh.setOnClickListener { selectNoiseGate(NoiseGateLevel.HIGH) }

        binding.chipPauseFast.setOnClickListener { selectPauseDuration(PauseDurationOption.FAST) }
        binding.chipPauseNormal.setOnClickListener { selectPauseDuration(PauseDurationOption.BALANCED) }
        binding.chipPauseSlow.setOnClickListener { selectPauseDuration(PauseDurationOption.PATIENT) }

        binding.switchSmartMerge.isChecked = uiPrefs.smartPhraseMerge
        binding.switchSmartMerge.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.smartPhraseMerge = isChecked
        }
    }

    private fun bindAboutCard() {
        binding.btnReplayIntro.setOnClickListener {
            startActivity(
                Intent(this, IntroActivity::class.java).apply {
                    putExtra(IntroActivity.EXTRA_REPLAY, true)
                }
            )
        }
    }

    private fun setupExitConfirmation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.exit_dialog_title)
                    .setMessage(R.string.exit_dialog_msg)
                    .setNegativeButton(R.string.exit_no, null)
                    .setPositiveButton(R.string.exit_yes) { _, _ -> finish() }
                    .show()
            }
        })
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
            Toast.makeText(this, "Browser नहीं खुल सका", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pasteClipboardInto(target: EditText) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = clipboard?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        if (!clipText.isNullOrEmpty()) {
            target.setText(clipText)
            target.setSelection(clipText.length)
        } else {
            Toast.makeText(this, "क्लिपबोर्ड खाली है", Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectEngine(engine: SttEngine) {
        uiPrefs.selectedEngine = engine
        refreshChipStyles()
    }

    private fun selectLanguage(language: VoiceLanguage) {
        uiPrefs.selectedLanguage = language
        refreshChipStyles()
    }

    private fun selectOfflineModel(spec: OfflineModelSpec) {
        if (downloadJob?.isActive == true) return
        securePrefs.selectedOfflineModelId = spec.id
        refreshChipStyles()
        refreshOfflineStatus()
    }

    private fun selectIdleTimeout(option: IdleTimeoutOption) {
        uiPrefs.idleTimeout = option
        refreshChipStyles()
    }

    private fun selectNoiseGate(level: NoiseGateLevel) {
        uiPrefs.noiseGate = level
        refreshChipStyles()
    }

    private fun selectPauseDuration(option: PauseDurationOption) {
        uiPrefs.pauseDuration = option
        refreshChipStyles()
    }

    private fun refreshAllUi() {
        refreshSetupStatus()
        refreshChipStyles()
        refreshOfflineStatus()
        refreshApiStatuses()
    }

    private fun refreshOfflineStatus() {
        if (downloadJob?.isActive == true) return
        val spec = OfflineModelSpec.fromId(securePrefs.selectedOfflineModelId)
        val ready = sttDispatcher.modelManager.isModelReady(spec)
        binding.tvOfflineStatus.text = if (ready) {
            getString(R.string.model_status_ready)
        } else {
            getString(R.string.model_status_missing)
        }
        binding.btnDeleteModel.isEnabled = ready
        binding.progressOfflineDownload.visibility = View.GONE
    }

    private fun refreshApiStatuses() {
        val groqKey = securePrefs.groqApiKey
        binding.tvGroqStatus.text = if (groqKey.isNotBlank()) {
            getString(R.string.key_saved_fmt, KeystoreSecurePrefs.maskKey(groqKey))
        } else {
            getString(R.string.key_not_set)
        }
        binding.tvGroqUsage.text = getString(
            R.string.groq_usage_fmt,
            sttDispatcher.quotaTracker.getTodayCount(),
            GroqQuotaTracker.FREE_TIER_DAILY_HINT
        )

        val sarvamKey = securePrefs.sarvamApiKey
        binding.tvSarvamStatus.text = if (sarvamKey.isNotBlank()) {
            getString(R.string.key_saved_fmt, KeystoreSecurePrefs.maskKey(sarvamKey))
        } else {
            getString(R.string.key_not_set)
        }

        val customKey = securePrefs.customApiKey
        binding.tvCustomStatus.text = if (customKey.isNotBlank()) {
            getString(R.string.key_saved_fmt, KeystoreSecurePrefs.maskKey(customKey))
        } else {
            getString(R.string.key_not_set)
        }
    }

    private fun refreshChipStyles() {
        val engine = uiPrefs.selectedEngine
        val language = uiPrefs.selectedLanguage
        val modelSpec = OfflineModelSpec.fromId(securePrefs.selectedOfflineModelId)
        val timeout = uiPrefs.idleTimeout
        val gate = uiPrefs.noiseGate
        val pause = uiPrefs.pauseDuration

        applyChip(binding.mainChipOffline, engine == SttEngine.OFFLINE)
        applyChip(binding.mainChipGroq, engine == SttEngine.GROQ)
        applyChip(binding.mainChipSarvam, engine == SttEngine.SARVAM)
        applyChip(binding.mainChipCustom, engine == SttEngine.CUSTOM)

        applyChip(binding.mainChipHindi, language == VoiceLanguage.HINDI)
        applyChip(binding.mainChipEnglish, language == VoiceLanguage.ENGLISH)
        applyChip(binding.mainChipHinglish, language == VoiceLanguage.HINGLISH)

        applyChip(binding.chipModelTiny, modelSpec == OfflineModelSpec.WHISPER_TINY)
        applyChip(binding.chipModelBase, modelSpec == OfflineModelSpec.WHISPER_BASE)
        applyChip(binding.chipModelDolphin, modelSpec == OfflineModelSpec.DOLPHIN_INDIC)

        val isTurbo = securePrefs.groqModel == KeystoreSecurePrefs.DEFAULT_GROQ_MODEL
        applyChip(binding.chipGroqTurbo, isTurbo)
        applyChip(binding.chipGroqLarge, !isTurbo)

        applyChip(binding.chipTimeout5m, timeout == IdleTimeoutOption.FIVE_MIN)
        applyChip(binding.chipTimeout10m, timeout == IdleTimeoutOption.TEN_MIN)
        applyChip(binding.chipTimeout20m, timeout == IdleTimeoutOption.TWENTY_MIN)
        applyChip(binding.chipTimeoutNever, timeout == IdleTimeoutOption.NEVER)

        applyChip(binding.chipGateLow, gate == NoiseGateLevel.LOW)
        applyChip(binding.chipGateMed, gate == NoiseGateLevel.MEDIUM)
        applyChip(binding.chipGateHigh, gate == NoiseGateLevel.HIGH)

        applyChip(binding.chipPauseFast, pause == PauseDurationOption.FAST)
        applyChip(binding.chipPauseNormal, pause == PauseDurationOption.BALANCED)
        applyChip(binding.chipPauseSlow, pause == PauseDurationOption.PATIENT)

        binding.switchOverlayEnabled.isChecked = uiPrefs.overlayEnabled
        binding.switchOnlyWithKeyboard.isChecked = uiPrefs.showOnlyWithKeyboard
        binding.switchAutoStopHide.isChecked = uiPrefs.autoStopWhenBubbleHides
        binding.switchAutoFallback.isChecked = securePrefs.autoFallbackToOffline
        binding.switchSmartMerge.isChecked = uiPrefs.smartPhraseMerge
    }

    private fun applyChip(chip: TextView, selected: Boolean) {
        chip.setBackgroundResource(if (selected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        chip.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.accent_on_primary else R.color.chip_text
            )
        )
        chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun refreshSetupStatus() {
        val micOk = hasMicPermission()
        binding.btnGrantMic.text = getString(
            if (micOk) R.string.btn_mic_granted else R.string.btn_grant_mic
        )
        binding.btnGrantMic.isEnabled = !micOk

        val overlayRunning = isAccessibilityEnabled() || VoiceOverlayAccessibilityService.isRunning()
        binding.btnEnableOverlay.text = getString(
            if (overlayRunning) R.string.btn_overlay_enabled else R.string.btn_enable_overlay
        )
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.contains(packageName)
    }

    companion object {
        private const val TEST_MAX_SAMPLES = 16_000 * 20 // up to 20s live test clip
    }
}
