package com.aivoicekeyboard.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.databinding.ActivityMainBinding
import com.aivoicekeyboard.app.settings.IdleTimeoutOption
import com.aivoicekeyboard.app.settings.NoiseGateLevel
import com.aivoicekeyboard.app.settings.PauseDurationOption
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceLanguage

/**
 * Setup & settings screen with 3-step onboarding and Step 3 voice/auto-off controls.
 * Step 4/5 will add Offline model download manager + 1-2 click Groq/Sarvam API key setup cards.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var uiPrefs: UiPrefs

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshSetupStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        uiPrefs = UiPrefs(this)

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

        // Engine & Language defaults
        binding.mainChipOffline.setOnClickListener { selectEngine(SttEngine.OFFLINE) }
        binding.mainChipGroq.setOnClickListener { selectEngine(SttEngine.GROQ) }
        binding.mainChipSarvam.setOnClickListener { selectEngine(SttEngine.SARVAM) }

        binding.mainChipHindi.setOnClickListener { selectLanguage(VoiceLanguage.HINDI) }
        binding.mainChipEnglish.setOnClickListener { selectLanguage(VoiceLanguage.ENGLISH) }
        binding.mainChipHinglish.setOnClickListener { selectLanguage(VoiceLanguage.HINGLISH) }

        // Step 3: Idle Auto-OFF timer
        binding.chipTimeout5m.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.FIVE_MIN) }
        binding.chipTimeout10m.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.TEN_MIN) }
        binding.chipTimeout20m.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.TWENTY_MIN) }
        binding.chipTimeoutNever.setOnClickListener { selectIdleTimeout(IdleTimeoutOption.NEVER) }

        // Step 3: Noise Gate sensitivity
        binding.chipGateLow.setOnClickListener { selectNoiseGate(NoiseGateLevel.LOW) }
        binding.chipGateMed.setOnClickListener { selectNoiseGate(NoiseGateLevel.MEDIUM) }
        binding.chipGateHigh.setOnClickListener { selectNoiseGate(NoiseGateLevel.HIGH) }

        // Step 3: Pause speed before finalizing utterance
        binding.chipPauseFast.setOnClickListener { selectPauseDuration(PauseDurationOption.FAST) }
        binding.chipPauseNormal.setOnClickListener { selectPauseDuration(PauseDurationOption.BALANCED) }
        binding.chipPauseSlow.setOnClickListener { selectPauseDuration(PauseDurationOption.PATIENT) }

        binding.switchAutoStopClose.isChecked = uiPrefs.autoStopOnKeyboardClose
        binding.switchAutoStopClose.setOnCheckedChangeListener { _, isChecked ->
            uiPrefs.autoStopOnKeyboardClose = isChecked
        }

        refreshChipStyles()
        refreshSetupStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshSetupStatus()
        refreshChipStyles()
    }

    private fun selectEngine(engine: SttEngine) {
        uiPrefs.selectedEngine = engine
        refreshChipStyles()
    }

    private fun selectLanguage(language: VoiceLanguage) {
        uiPrefs.selectedLanguage = language
        refreshChipStyles()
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

    private fun refreshChipStyles() {
        val engine = uiPrefs.selectedEngine
        val language = uiPrefs.selectedLanguage
        val timeout = uiPrefs.idleTimeout
        val gate = uiPrefs.noiseGate
        val pause = uiPrefs.pauseDuration

        applyChip(binding.mainChipOffline, engine == SttEngine.OFFLINE)
        applyChip(binding.mainChipGroq, engine == SttEngine.GROQ)
        applyChip(binding.mainChipSarvam, engine == SttEngine.SARVAM)

        applyChip(binding.mainChipHindi, language == VoiceLanguage.HINDI)
        applyChip(binding.mainChipEnglish, language == VoiceLanguage.ENGLISH)
        applyChip(binding.mainChipHinglish, language == VoiceLanguage.HINGLISH)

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
