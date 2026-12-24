package com.aivoicekeyboard.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.aivoicekeyboard.app.R
import com.aivoicekeyboard.app.audio.NoFocusAudioRecorder
import com.aivoicekeyboard.app.audio.ContinuousVoiceController
import com.aivoicekeyboard.app.data.LocalDictionaryStore
import com.aivoicekeyboard.app.data.LocalNotesStore
import com.aivoicekeyboard.app.data.LocalSnippetsStore
import com.aivoicekeyboard.app.data.LocalStyleStore
import com.aivoicekeyboard.app.data.NoteItem
import com.aivoicekeyboard.app.data.StyleTone
import com.aivoicekeyboard.app.databinding.ActivityMainBinding
import com.aivoicekeyboard.app.engine.DownloadState
import com.aivoicekeyboard.app.engine.OfflineModelSpec
import com.aivoicekeyboard.app.engine.SttDispatcher
import com.aivoicekeyboard.app.overlay.FloatingVoiceService
import com.aivoicekeyboard.app.overlay.FloatingWaveOrbView
import com.aivoicekeyboard.app.settings.GroqQuotaTracker
import com.aivoicekeyboard.app.settings.IdleTimeoutOption
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.MicUiState
import com.aivoicekeyboard.app.settings.NoiseGateLevel
import com.aivoicekeyboard.app.settings.PauseDurationOption
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceHistoryStore
import com.aivoicekeyboard.app.settings.VoiceLanguage
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 5-tab openwhispr-inspired local-first voice dictation app (v0.5.0):
 * - NO login, NO paywall, NO cloud sync, NO AccessibilityService, NO keyboard replacement
 * - Tabs: Dictate (Brand Glass Hero + Live Wave), Notes, History, Smart (Dict/Snippets/Style), Settings
 * - Developer: Pravej Ahmad
 */
class MainActivity : AppCompatActivity() {

    private enum class AppTab { DICTATE, NOTES, HISTORY, SMART, SETTINGS }

    private lateinit var binding: ActivityMainBinding
    private lateinit var uiPrefs: UiPrefs
    private lateinit var securePrefs: KeystoreSecurePrefs
    private lateinit var historyStore: VoiceHistoryStore
    private lateinit var notesStore: LocalNotesStore
    private lateinit var dictionaryStore: LocalDictionaryStore
    private lateinit var snippetsStore: LocalSnippetsStore
    private lateinit var styleStore: LocalStyleStore
    private lateinit var sttDispatcher: SttDispatcher

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var downloadJob: Job? = null
    private var currentTab = AppTab.DICTATE

    private var testRecorder: NoFocusAudioRecorder? = null
    private var testVoiceController: ContinuousVoiceController? = null
    private val liveTranscriptMutex = Mutex()
    private val testSamplesLock = Any()
    private var testSamples = ShortArray(TEST_MAX_SAMPLES)
    private var testSampleCount = 0
    private var isLiveTesting = false
    private var lastLiveTranscript = ""
    private var lastLiveEngineLabel = "Offline"

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshSetupStatus()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        startFloatingPillIfAllowed()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        uiPrefs = UiPrefs(this)
        securePrefs = KeystoreSecurePrefs(this)
        historyStore = VoiceHistoryStore(this)
        notesStore = LocalNotesStore(this)
        dictionaryStore = LocalDictionaryStore(this)
        snippetsStore = LocalSnippetsStore(this)
        styleStore = LocalStyleStore(this)
        sttDispatcher = SttDispatcher(this, securePrefs)

        bindTabs()
        bindOnboardingControls()
        bindLiveMicTest()
        bindNotesTab()
        bindHistoryTab()
        bindSmartTab()
        bindEngineAndLanguageControls()
        bindOfflineModelCard()
        bindGroqCard()
        bindSarvamCard()
        bindCustomAiCard()
        bindVoiceControls()
        bindAboutCard()
        setupExitConfirmation()

        selectTab(AppTab.DICTATE)
        refreshAllUi()
    }

    override fun onResume() {
        super.onResume()
        refreshAllUi()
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

    // ==================== NAVIGATION ====================

    private fun bindTabs() {
        binding.tabBtnDictate.setOnClickListener { selectTab(AppTab.DICTATE) }
        binding.tabBtnNotes.setOnClickListener { selectTab(AppTab.NOTES) }
        binding.tabBtnHistory.setOnClickListener { selectTab(AppTab.HISTORY) }
        binding.tabBtnSmart.setOnClickListener { selectTab(AppTab.SMART) }
        binding.tabBtnSettings.setOnClickListener { selectTab(AppTab.SETTINGS) }
    }

    private fun selectTab(tab: AppTab) {
        currentTab = tab
        binding.pageDictate.visibility = if (tab == AppTab.DICTATE) View.VISIBLE else View.GONE
        binding.pageNotes.visibility = if (tab == AppTab.NOTES) View.VISIBLE else View.GONE
        binding.pageHistory.visibility = if (tab == AppTab.HISTORY) View.VISIBLE else View.GONE
        binding.pageSmart.visibility = if (tab == AppTab.SMART) View.VISIBLE else View.GONE
        binding.pageSettings.visibility = if (tab == AppTab.SETTINGS) View.VISIBLE else View.GONE

        styleTab(binding.ivTabDictate, binding.tvTabDictate, tab == AppTab.DICTATE)
        styleTab(binding.ivTabNotes, binding.tvTabNotes, tab == AppTab.NOTES)
        styleTab(binding.ivTabHistory, binding.tvTabHistory, tab == AppTab.HISTORY)
        styleTab(binding.ivTabSmart, binding.tvTabSmart, tab == AppTab.SMART)
        styleTab(binding.ivTabSettings, binding.tvTabSettings, tab == AppTab.SETTINGS)

        when (tab) {
            AppTab.NOTES -> refreshNotesList()
            AppTab.HISTORY -> refreshHistoryList()
            AppTab.SMART -> refreshSmartTab()
            AppTab.SETTINGS -> {
                refreshOfflineStatus()
                refreshApiStatuses()
            }
            AppTab.DICTATE -> refreshSetupStatus()
        }
    }

    private fun styleTab(icon: ImageView, label: TextView, selected: Boolean) {
        val color = ContextCompat.getColor(
            this,
            if (selected) R.color.ow_brand_solid else R.color.ow_text_secondary
        )
        ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(color))
        label.setTextColor(color)
        label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun setupExitConfirmation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != AppTab.DICTATE) {
                    selectTab(AppTab.DICTATE)
                    return
                }
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(R.string.exit_dialog_title)
                    .setMessage(R.string.exit_dialog_msg)
                    .setNegativeButton(R.string.exit_no, null)
                    .setPositiveButton(R.string.exit_yes) { _, _ -> finish() }
                    .show()
            }
        })
    }

    // ==================== TAB 1: DICTATE & PILL ====================

    private fun bindOnboardingControls() {
        binding.btnGrantMic.setOnClickListener {
            if (!hasMicPermission()) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            try {
                startActivity(intent)
            } catch (_: Throwable) {
                Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnTogglePill.setOnClickListener {
            if (FloatingVoiceService.isRunning) {
                uiPrefs.overlayEnabled = false
                FloatingVoiceService.stop(this)
                refreshSetupStatus()
                return@setOnClickListener
            }

            if (!hasMicPermission()) {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                Toast.makeText(this, R.string.mic_permission_needed, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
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
                startFloatingPillIfAllowed()
            }
        }
    }

    private fun startFloatingPillIfAllowed() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_SHORT).show()
            refreshSetupStatus()
            return
        }
        uiPrefs.overlayEnabled = true
        FloatingVoiceService.start(this)
        refreshSetupStatus()
    }

    private fun bindLiveMicTest() {
        binding.btnLiveTest.setOnClickListener {
            if (!isLiveTesting) {
                startLiveTest()
            } else {
                stopAndTranscribeLiveTest()
            }
        }
        binding.btnCopyLiveResult.setOnClickListener {
            if (lastLiveTranscript.isNotBlank()) copyText(lastLiveTranscript)
        }
        binding.btnPolishLiveResult.setOnClickListener {
            if (lastLiveTranscript.isBlank()) return@setOnClickListener
            binding.btnPolishLiveResult.isEnabled = false
            binding.tvLiveTestResult.text = "✨ Polish हो रहा है…"
            activityScope.launch {
                val res = sttDispatcher.polishText(lastLiveTranscript, forceAiPolish = true)
                binding.btnPolishLiveResult.isEnabled = true
                if (res.text.isNotBlank()) {
                    lastLiveTranscript = res.text
                }
                val note = if (res.warningMessage != null) {
                    "ℹ️ ${res.warningMessage}\n"
                } else {
                    "✨ ${res.providerLabel} (${styleStore.load().tone.label}):\n"
                }
                binding.tvLiveTestResult.text = "$note${lastLiveTranscript}"
            }
        }
        binding.btnShareLiveResult.setOnClickListener {
            if (lastLiveTranscript.isNotBlank()) shareText(lastLiveTranscript)
        }
        binding.btnSaveLiveToNote.setOnClickListener {
            if (lastLiveTranscript.isNotBlank()) {
                notesStore.add(content = lastLiveTranscript, engineLabel = lastLiveEngineLabel)
                Toast.makeText(this, R.string.toast_saved_note, Toast.LENGTH_SHORT).show()
                refreshNotesList()
            }
        }
    }

    private fun startLiveTest() {
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            binding.tvLiveTestResult.text = getString(R.string.mic_permission_needed)
            return
        }

        lastLiveTranscript = ""
        binding.layoutLiveActions.visibility = View.GONE

        val controller = ContinuousVoiceController(
            context = this,
            uiPrefs = uiPrefs,
            callbacks = object : ContinuousVoiceController.Callbacks {
                override fun onMicStateChanged(state: MicUiState, message: String?) {
                    if (state == MicUiState.ERROR) {
                        isLiveTesting = false
                        binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
                    }
                    binding.tvLiveTestResult.text = message ?: when (state) {
                        MicUiState.LISTENING -> "बोलिए…"
                        MicUiState.PROCESSING -> "लिख रहा हूँ…"
                        MicUiState.PAUSED -> "रुका"
                        MicUiState.ERROR -> "Mic error"
                        MicUiState.IDLE -> "तैयार"
                        MicUiState.OFFLINE_READY -> "Offline तैयार"
                    }
                }

                override fun onAudioLevel(normalized: Float) {
                    if (isLiveTesting) binding.testWaveOrb.setAudioLevel(normalized)
                }

                override fun onUtteranceReady(
                    pcm: ShortArray,
                    engine: SttEngine,
                    language: VoiceLanguage
                ) {
                    activityScope.launch {
                        liveTranscriptMutex.withLock {
                            val result = sttDispatcher.transcribeWithFallback(pcm, engine, language)
                            val chunk = result.text?.trim().orEmpty()
                            if (chunk.isNotEmpty()) {
                                lastLiveTranscript = if (lastLiveTranscript.isEmpty()) {
                                    chunk
                                } else {
                                    "$lastLiveTranscript $chunk"
                                }
                                lastLiveEngineLabel = result.usedEngine.label
                                binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.LISTENING)
                                binding.tvLiveTestResult.text =
                                    "✅ ${result.usedEngine.label}: $lastLiveTranscript"
                                binding.layoutLiveActions.visibility = View.VISIBLE
                                historyStore.add(chunk, result.usedEngine.label)
                                refreshHistoryList()
                            }
                        }
                    }
                }

                override fun onIdleAutoOff() {
                    isLiveTesting = false
                    binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
                    binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.IDLE)
                }
            }
        )

        testVoiceController = controller
        isLiveTesting = true
        controller.onStartListening(uiPrefs.selectedEngine, uiPrefs.selectedLanguage)
        if (isLiveTesting) {
            binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.LISTENING)
            binding.btnLiveTest.text = getString(R.string.btn_live_test_stop)
            binding.tvLiveTestResult.text = "बोलिए… (वेव चलती दिखेगी; चुप रहने पर शांत रहेगी)"
        } else {
            testVoiceController = null
            binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.ERROR)
            binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
        }
    }

    private fun stopAndTranscribeLiveTest() {
        isLiveTesting = false
        testVoiceController?.onStopListening()
        testVoiceController = null
        testRecorder?.stop()
        testRecorder = null
        binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
        binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.IDLE)
    }

    private fun stopAndCancelLiveTest() {
        isLiveTesting = false
        testVoiceController?.onStopListening()
        testVoiceController = null
        testRecorder?.stop()
        testRecorder = null
        if (::binding.isInitialized) {
            binding.testWaveOrb.setMode(FloatingWaveOrbView.Mode.IDLE)
            binding.btnLiveTest.text = getString(R.string.btn_live_test_start)
            binding.btnLiveTest.isEnabled = true
        }
    }

    // ==================== TAB 2: NOTES ====================

    private fun bindNotesTab() {
        binding.btnNewNote.setOnClickListener {
            showNoteEditorDialog(null)
        }
        binding.etNotesSearch.addTextChangedListener(simpleWatcher {
            refreshNotesList()
        })
    }

    private fun refreshNotesList() {
        val container = binding.layoutNotesList
        container.removeAllViews()
        val query = binding.etNotesSearch.text?.toString().orEmpty()
        val items = notesStore.list(query)
        binding.tvNotesEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val dateFmt = SimpleDateFormat("dd MMM, HH:mm", Locale.US)
        for (note in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_ow_card)
                val pad = dp(14)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                setOnClickListener { showNoteEditorDialog(note) }
            }

            val titlePrefix = if (note.pinned) "📌 " else ""
            card.addView(TextView(this).apply {
                text = "$titlePrefix${note.title}"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
            })

            card.addView(TextView(this).apply {
                text = note.enhancedContent ?: note.content
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 3
                setPadding(0, dp(4), 0, dp(6))
            })

            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val timeStr = if (note.updatedAtMs > 0L) dateFmt.format(Date(note.updatedAtMs)) else ""
            footer.addView(TextView(this).apply {
                text = "${note.engineLabel}  •  $timeStr"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_tertiary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            footer.addView(smallActionButton("कॉपी") { copyText(note.enhancedContent ?: note.content) })
            footer.addView(smallActionButton("शेयर") { shareText(note.enhancedContent ?: note.content) })
            card.addView(footer)
            container.addView(card)
        }
    }

    private fun showNoteEditorDialog(existing: NoteItem?) {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(18)
            setPadding(pad, dp(8), pad, dp(4))
        }
        val etTitle = EditText(this).apply {
            hint = "Title (optional)"
            setText(existing?.title.orEmpty())
            setBackgroundResource(R.drawable.bg_ow_input)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_primary))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_tertiary))
        }
        val etContent = EditText(this).apply {
            hint = "नोट लिखें…"
            setText(existing?.content.orEmpty())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
            setBackgroundResource(R.drawable.bg_ow_input)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_primary))
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_tertiary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        wrapper.addView(etTitle)
        wrapper.addView(etContent)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "नया नोट" else "नोट एडिट करें")
            .setView(wrapper)
            .setNegativeButton("रद्द करें", null)
            .setPositiveButton("सेव करें") { _, _ ->
                val content = etContent.text?.toString().orEmpty().trim()
                if (content.isEmpty()) return@setPositiveButton
                val title = etTitle.text?.toString().orEmpty().trim()
                if (existing == null) {
                    notesStore.add(content = content, title = title.ifBlank { null }, engineLabel = "Manual")
                } else {
                    notesStore.update(existing.id, title, content)
                }
                refreshNotesList()
            }

        if (existing != null) {
            builder.setNeutralButton("विकल्प…") { _, _ ->
                val pinLabel = if (existing.pinned) "📌 Unpin करें" else "📌 Pin करें"
                MaterialAlertDialogBuilder(this)
                    .setTitle(existing.title)
                    .setItems(arrayOf("✨ AI Polish करें", pinLabel, "🗑 डिलीट करें")) { _, which ->
                        when (which) {
                            0 -> {
                                Toast.makeText(this, "✨ Note Polish हो रहा है…", Toast.LENGTH_SHORT).show()
                                activityScope.launch {
                                    val res = sttDispatcher.polishText(existing.content, forceAiPolish = true)
                                    notesStore.update(
                                        id = existing.id,
                                        title = existing.title,
                                        content = existing.content,
                                        enhancedContent = res.text
                                    )
                                    refreshNotesList()
                                    val msg = res.warningMessage ?: "✨ ${res.providerLabel} से Polish हो गया!"
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                            1 -> {
                                notesStore.update(
                                    existing.id,
                                    existing.title,
                                    existing.content,
                                    pinned = !existing.pinned
                                )
                                refreshNotesList()
                            }
                            2 -> {
                                notesStore.delete(existing.id)
                                refreshNotesList()
                            }
                        }
                    }
                    .show()
            }
        }
        builder.show()
    }

    // ==================== TAB 3: HISTORY ====================

    private fun bindHistoryTab() {
        binding.btnClearHistory.setOnClickListener {
            if (historyStore.list().isEmpty()) return@setOnClickListener
            MaterialAlertDialogBuilder(this)
                .setTitle("History साफ़ करें?")
                .setMessage("क्या आप सभी सेव हुई आवाज़ें हटाना चाहते हैं?")
                .setNegativeButton(R.string.exit_no, null)
                .setPositiveButton("हाँ, हटाएँ") { _, _ ->
                    historyStore.clearAll()
                    refreshHistoryList()
                }
                .show()
        }
        binding.etHistorySearch.addTextChangedListener(simpleWatcher {
            refreshHistoryList()
        })
    }

    private fun refreshHistoryList() {
        val container = binding.layoutHistoryList
        container.removeAllViews()
        val query = binding.etHistorySearch.text?.toString().orEmpty().trim().lowercase(Locale.ROOT)
        val allItems = historyStore.list()
        val items = if (query.isEmpty()) {
            allItems
        } else {
            allItems.filter {
                it.text.lowercase(Locale.ROOT).contains(query) ||
                    it.engineLabel.lowercase(Locale.ROOT).contains(query)
            }
        }
        binding.tvHistoryEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.btnClearHistory.visibility = if (allItems.isEmpty()) View.GONE else View.VISIBLE

        val timeFmt = SimpleDateFormat("dd MMM, HH:mm", Locale.US)
        for (item in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_ow_card)
                val pad = dp(12)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            card.addView(TextView(this).apply {
                text = item.text
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            })

            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            val timeLabel = if (item.timestampMs > 0L) timeFmt.format(Date(item.timestampMs)) else ""
            footer.addView(TextView(this).apply {
                text = "${item.engineLabel}  •  $timeLabel"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            footer.addView(smallActionButton("कॉपी") { copyText(item.text) })
            footer.addView(smallActionButton("Note") {
                notesStore.add(content = item.text, engineLabel = item.engineLabel)
                Toast.makeText(this@MainActivity, R.string.toast_saved_note, Toast.LENGTH_SHORT).show()
            })
            footer.addView(smallActionButton("हटाएँ") {
                historyStore.delete(item.id)
                refreshHistoryList()
            })

            card.addView(footer)
            container.addView(card)
        }
    }

    // ==================== TAB 4: SMART HUB ====================

    private fun bindSmartTab() {
        binding.btnAddDictWord.setOnClickListener {
            val word = binding.etDictWord.text?.toString().orEmpty().trim()
            if (word.isEmpty()) return@setOnClickListener
            dictionaryStore.add(word)
            binding.etDictWord.setText("")
            refreshSmartTab()
        }

        binding.btnAddSnippet.setOnClickListener {
            val trigger = binding.etSnippetTrigger.text?.toString().orEmpty().trim()
            val replacement = binding.etSnippetReplacement.text?.toString().orEmpty()
            if (trigger.isEmpty() || replacement.isEmpty()) {
                Toast.makeText(this, "Trigger और पूरा टेक्स्ट दोनों भरें", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            snippetsStore.upsert(trigger, replacement)
            binding.etSnippetTrigger.setText("")
            binding.etSnippetReplacement.setText("")
            refreshSmartTab()
        }

        binding.chipToneClean.setOnClickListener { setStyleTone(StyleTone.CLEAN) }
        binding.chipToneFormal.setOnClickListener { setStyleTone(StyleTone.FORMAL) }
        binding.chipToneCasual.setOnClickListener { setStyleTone(StyleTone.CASUAL) }
        binding.chipToneBullets.setOnClickListener { setStyleTone(StyleTone.BULLETS) }
        binding.chipToneHinglish.setOnClickListener { setStyleTone(StyleTone.HINGLISH) }
        binding.chipToneCustom.setOnClickListener { setStyleTone(StyleTone.CUSTOM) }

        val initialStyle = styleStore.load()
        binding.etStyleCustomPrompt.setText(initialStyle.customInstruction)
        binding.etStyleCustomPrompt.addTextChangedListener(simpleWatcher {
            val current = styleStore.load()
            val text = binding.etStyleCustomPrompt.text?.toString().orEmpty()
            if (current.customInstruction != text) {
                styleStore.save(current.copy(customInstruction = text))
            }
        })

        binding.switchRemoveFillers.isChecked = initialStyle.removeFillers
        binding.switchRemoveFillers.setOnCheckedChangeListener { _, checked ->
            styleStore.save(styleStore.load().copy(removeFillers = checked))
        }

        binding.switchExpandSnippets.isChecked = initialStyle.expandSnippets
        binding.switchExpandSnippets.setOnCheckedChangeListener { _, checked ->
            styleStore.save(styleStore.load().copy(expandSnippets = checked))
        }

        binding.switchAiCleanup.isChecked = initialStyle.aiCleanupEnabled
        binding.switchAiCleanup.setOnCheckedChangeListener { _, checked ->
            styleStore.save(styleStore.load().copy(aiCleanupEnabled = checked))
        }

        binding.btnRunSmartPreview.setOnClickListener {
            val sample = binding.etSmartPreviewInput.text?.toString().orEmpty().trim()
            if (sample.isEmpty()) {
                binding.tvSmartPreviewOutput.text = "पहले ऊपर कुछ उदाहरण टेक्स्ट लिखें"
                return@setOnClickListener
            }
            binding.btnRunSmartPreview.isEnabled = false
            binding.tvSmartPreviewOutput.text = "✨ टेस्ट चल रहा है…"
            activityScope.launch {
                val res = sttDispatcher.polishText(sample, forceAiPolish = styleStore.load().aiCleanupEnabled)
                binding.btnRunSmartPreview.isEnabled = true
                val header = if (res.warningMessage != null) {
                    "ℹ️ ${res.warningMessage}"
                } else {
                    "✅ ${res.providerLabel} (${styleStore.load().tone.label})"
                }
                binding.tvSmartPreviewOutput.text = "$header:\n${res.text}"
            }
        }
    }

    private fun setStyleTone(tone: StyleTone) {
        val current = styleStore.load()
        styleStore.save(current.copy(tone = tone))
        refreshStyleToneChips()
    }

    private fun refreshSmartTab() {
        val words = dictionaryStore.list()
        binding.tvSmartDictTitle.text = "Personal Dictionary (${words.size})"
        binding.layoutDictList.removeAllViews()
        for (entry in words) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_ow_input)
                setPadding(dp(10), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5) }
            }
            row.addView(TextView(this).apply {
                text = entry.word
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(smallActionButton("✕") {
                dictionaryStore.delete(entry.id)
                refreshSmartTab()
            })
            binding.layoutDictList.addView(row)
        }

        val snippets = snippetsStore.list()
        binding.tvSmartSnippetsTitle.text = "Snippets (${snippets.size})"
        binding.layoutSnippetsList.removeAllViews()
        for (snip in snippets) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_ow_input)
                setPadding(dp(10), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5) }
            }
            row.addView(TextView(this).apply {
                text = "\"${snip.trigger}\" → ${snip.replacement}"
                maxLines = 2
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ow_text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(smallActionButton("✕") {
                snippetsStore.delete(snip.id)
                refreshSmartTab()
            })
            binding.layoutSnippetsList.addView(row)
        }

        refreshStyleToneChips()
    }

    private fun refreshStyleToneChips() {
        val profile = styleStore.load()
        val tone = profile.tone
        applyChip(binding.chipToneClean, tone == StyleTone.CLEAN)
        applyChip(binding.chipToneFormal, tone == StyleTone.FORMAL)
        applyChip(binding.chipToneCasual, tone == StyleTone.CASUAL)
        applyChip(binding.chipToneBullets, tone == StyleTone.BULLETS)
        applyChip(binding.chipToneHinglish, tone == StyleTone.HINGLISH)
        applyChip(binding.chipToneCustom, tone == StyleTone.CUSTOM)
        binding.etStyleCustomPrompt.visibility = if (tone == StyleTone.CUSTOM) View.VISIBLE else View.GONE
        binding.switchRemoveFillers.isChecked = profile.removeFillers
        binding.switchExpandSnippets.isChecked = profile.expandSnippets
        binding.switchAiCleanup.isChecked = profile.aiCleanupEnabled
    }

    // ==================== TAB 5: SETTINGS & ENGINES ====================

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
        binding.btnOpenLicenses.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.licenses_title)
                .setMessage(R.string.licenses_body)
                .setPositiveButton("ठीक है", null)
                .show()
        }
    }

    // ==================== HELPERS ====================

    private fun smallActionButton(label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(dp(8), 0, dp(8), 0)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(30)
            ).apply { marginStart = dp(4) }
            setOnClickListener { onClick() }
        }

    private fun simpleWatcher(onChanged: () -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = onChanged()
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("AI Voice", text))
        Toast.makeText(this, R.string.toast_copied_paste, Toast.LENGTH_SHORT).show()
    }

    private fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.btn_share_result)))
        } catch (_: Throwable) {
            Toast.makeText(this, "Share नहीं खुल सका", Toast.LENGTH_SHORT).show()
        }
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
        refreshNotesList()
        refreshHistoryList()
        refreshSmartTab()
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

        binding.tvHeaderEngineBadge.text = engine.label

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

        binding.switchAutoFallback.isChecked = securePrefs.autoFallbackToOffline
        binding.switchSmartMerge.isChecked = uiPrefs.smartPhraseMerge
    }

    private fun applyChip(chip: TextView, selected: Boolean) {
        chip.setBackgroundResource(if (selected) R.drawable.bg_ow_chip_selected else R.drawable.bg_ow_chip)
        chip.setTextColor(
            ContextCompat.getColor(
                this,
                if (selected) R.color.ow_text_on_solid else R.color.ow_text_primary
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

        val overlayOk = Settings.canDrawOverlays(this)
        binding.btnGrantOverlay.text = getString(
            if (overlayOk) R.string.btn_overlay_granted else R.string.btn_grant_overlay
        )

        binding.btnTogglePill.text = getString(
            if (FloatingVoiceService.isRunning) R.string.btn_stop_floating_pill else R.string.btn_start_pill
        )
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    companion object {
        private const val TEST_MAX_SAMPLES = 16_000 * 20
    }
}
