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
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.databinding.ActivityMainBinding
import com.aivoicekeyboard.app.engine.DownloadState
import com.aivoicekeyboard.app.engine.GroqSttEngine
import com.aivoicekeyboard.app.engine.OfflineModelManager
import com.aivoicekeyboard.app.engine.OfflineModelSpec
import com.aivoicekeyboard.app.engine.SarvamSttEngine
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

/**
 * Main setup & settings screen:
 * - 3-step onboarding (Mic Permission → Enable Keyboard → Select Keyboard)
 * - 1-click Offline model downloader (Whisper Tiny/Base, Dolphin Indic + Silero VAD)
 * - 1-2 click Groq Whisper & Sarvam AI (saaras:v4) encrypted API key setup
 * - Voice & Smart Idle Auto-OFF controls
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var modelManager: OfflineModelManager
    private lateinit var groqEngine: GroqSttEngine
    private lateinit var sarvamEngine: SarvamSttEngine
    private lateinit var groqQuotaTracker: GroqQuotaTracker

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshSetupStatus()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startFloatingPopupIfAllowed()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        groqQuotaTracker = GroqQuotaTracker(this)
        modelManager = OfflineModelManager(this)
        groqEngine = GroqSttEngine(securePrefs, groqQuotaTracker)
        sarvamEngine = SarvamSttEngine(securePrefs)

        bindOnboardingControls()
        bindEngineAndLanguageControls()
        bindOfflineModelCard()
        bindGroqCard()
        bindSarvamCard()
        bindVoiceControls()
        bindFloatingPopupAndAbout()
        setupExitConfirmation()

        refreshAllUi()
    }

    override fun onResume() {
        super.onResume()
        refreshAllUi()
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        activityScope.cancel()
        super.onDestroy()
    }

    private fun bindOnboardingControls() {
        binding.btnGrantMic.setOnClickListener {
            if (!hasMicPermission()) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        binding.btnEnableKeyboard.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        binding.btnSelectKeyboard.setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
    }

    private fun bindEngineAndLanguageControls() {
        binding.mainChipOffline.setOnClickListener { selectEngine(SttEngine.OFFLINE) }
        binding.mainChipGroq.setOnClickListener { selectEngine(SttEngine.GROQ) }
        binding.mainChipSarvam.setOnClickListener { selectEngine(SttEngine.SARVAM) }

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
                    modelManager.downloadAndInstall(spec) { progress ->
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
            modelManager.deleteModel(spec)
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
        binding.btnGroqGetKey.setOnClickListener { openUrl(GroqSttEngine.CONSOLE_URL) }
        binding.btnGroqPaste.setOnClickListener { pasteClipboardInto(binding.etGroqKey) }
        binding.btnGroqClear.setOnClickListener {
            securePrefs.groqApiKey = ""
            binding.etGroqKey.setText("")
            refreshApiStatuses()
        }
        binding.btnGroqTestSave.setOnClickListener {
            val candidate = binding.etGroqKey.text?.toString().orEmpty().trim()
            if (candidate.isEmpty()) {
                binding.tvGroqStatus.text = "पहले API Key पेस्ट करें"
                return@setOnClickListener
            }
            binding.btnGroqTestSave.isEnabled = false
            binding.tvGroqStatus.text = "चेक हो रहा है…"
            activityScope.launch {
                val (ok, message) = groqEngine.testApiKey(candidate)
                if (ok) {
                    securePrefs.groqApiKey = candidate
                    binding.etGroqKey.setText("")
                }
                binding.tvGroqStatus.text = message
                binding.btnGroqTestSave.isEnabled = true
            }
        }
    }

    private fun bindSarvamCard() {
        binding.btnSarvamGetKey.setOnClickListener { openUrl(SarvamSttEngine.DASHBOARD_URL) }
        binding.btnSarvamPaste.setOnClickListener { pasteClipboardInto(binding.etSarvamKey) }
        binding.btnSarvamClear.setOnClickListener {
            securePrefs.sarvamApiKey = ""
            binding.etSarvamKey.setText("")
            refreshApiStatuses()
        }
        binding.btnSarvamTestSave.setOnClickListener {
            val candidate = binding.etSarvamKey.text?.toString().orEmpty().trim()
            if (candidate.isEmpty()) {
                binding.tvSarvamStatus.text = "पहले API Key पेस्ट करें"
                return@setOnClickListener
            }
            binding.btnSarvamTestSave.isEnabled = false
            binding.tvSarvamStatus.text = "चेक हो रहा है…"
            activityScope.launch {
                val (ok, message) = sarvamEngine.testApiKey(candidate)
                if (ok) {
                    securePrefs.sarvamApiKey = candidate
                    binding.etSarvamKey.setText("")
                }
                binding.tvSarvamStatus.text = message
                binding.btnSarvamTestSave.isEnabled = true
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

        binding.switchAutoStopClose.isChecked = uiPrefs.autoStopOnKeyboardClose
        binding.switchAutoStopClose.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.autoStopOnKeyboardClose = isChecked
        }

        binding.switchSmartMerge.isChecked = uiPrefs.smartPhraseMerge
        binding.switchSmartMerge.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.smartPhraseMerge = isChecked
        }
    }

    private fun bindFloatingPopupAndAbout() {
        binding.btnToggleFloatingPopup.setOnClickListener {
            if (uiPrefs.floatingPopupEnabled) {
                uiPrefs.floatingPopupEnabled = false
                FloatingMicService.stop(this)
                refreshPopupButton()
                return@setOnClickListener
            }

            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                try {
                    startActivity(intent)
                } catch (_: Throwable) {
                    Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
                }
                return@setOnClickListener
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startFloatingPopupIfAllowed()
            }
        }

        binding.btnReplayIntro.setOnClickListener {
            startActivity(
                Intent(this, IntroActivity::class.java).apply {
                    putExtra(IntroActivity.EXTRA_REPLAY, true)
                }
            )
        }
    }

    private fun startFloatingPopupIfAllowed() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
            refreshPopupButton()
            return
        }
        uiPrefs.floatingPopupEnabled = true
        FloatingMicService.start(this)
        refreshPopupButton()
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
        refreshPopupButton()
    }

    private fun refreshPopupButton() {
        val hasOverlay = Settings.canDrawOverlays(this)
        binding.btnToggleFloatingPopup.text = when {
            !hasOverlay -> getString(R.string.btn_popup_grant)
            uiPrefs.floatingPopupEnabled -> getString(R.string.btn_popup_stop)
            else -> getString(R.string.btn_popup_start)
        }
    }

    private fun refreshOfflineStatus() {
        if (downloadJob?.isActive == true) return
        val spec = OfflineModelSpec.fromId(securePrefs.selectedOfflineModelId)
        val ready = modelManager.isModelReady(spec)
        binding.tvOfflineStatus.text = if (ready) {
            getString(R.string.model_status_ready)
        } else {
            getString(R.string.model_status_missing)
        }
        binding.btnDeleteModel.isEnabled = ready
        binding.progressOfflineDownload.visibility = View.GONE
    }

    private fun refreshApiStatuses() {
        binding.tvGroqStatus.text = if (securePrefs.groqApiKey.isNotBlank()) {
            getString(R.string.key_saved_masked)
        } else {
            getString(R.string.key_not_set)
        }
        binding.tvGroqUsage.text = getString(
            R.string.groq_usage_fmt,
            groqQuotaTracker.getTodayCount(),
            GroqQuotaTracker.FREE_TIER_DAILY_HINT
        )
        binding.tvSarvamStatus.text = if (securePrefs.sarvamApiKey.isNotBlank()) {
            getString(R.string.key_saved_masked)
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

        binding.switchAutoStopClose.isChecked = uiPrefs.autoStopOnKeyboardClose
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

        val enabled = isKeyboardEnabled()
        binding.btnEnableKeyboard.text = getString(
            if (enabled) R.string.btn_keyboard_enabled else R.string.btn_enable_keyboard
        )

        val selected = isKeyboardSelected()
        binding.btnSelectKeyboard.text = getString(
            if (selected) R.string.btn_keyboard_selected else R.string.btn_select_keyboard
        )
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun isKeyboardEnabled(): Boolean {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
        return imm.enabledInputMethodList.any { it.packageName == packageName }
    }

    private fun isKeyboardSelected(): Boolean {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return current?.startsWith("$packageName/") == true
    }
}
