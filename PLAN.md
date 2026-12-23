# AI Voice Keyboard — 6-Step Master Plan

> **लक्ष्य:** एक ऐसा कस्टम Android कीबोर्ड (`InputMethodService`) बनाना जो ChatGPT / Gemini / Sarvam AI की तरह **लगातार सुनकर बोलकर टाइप करे**, **बैकग्राउंड वीडियो/ऑडियो को बिल्कुल न रोके** (बिना Audio Focus), **Offline (100% फ्री + अनलिमिटेड)** चले, और **1–2 क्लिक में Groq / Sarvam AI API Key** जोड़ने का ऑप्शन दे।

---

## 🛡️ विशेष सुरक्षा नियम: Google Play Protect से बचाव
नए या sideloaded APKs को Google Play Protect कई बार ब्लॉक या चेतावनी ("Unrecognized app / Unsafe app blocked") देता है। इसे कम करने के लिए हर स्टेप में ये नियम लागू होंगे:
- [x] **सिर्फ़ ज़रूरी Permissions:** `BIND_INPUT_METHOD`, `RECORD_AUDIO`, `INTERNET`, `VIBRATE`, `WAKE_LOCK` (कोई Accessibility, Overlay, SMS, Contacts, Storage या Install-packages परमिशन **नहीं**)।
- [x] **Modern Target SDK:** `targetSdk = 35` और `compileSdk = 35` (पुराने targetSdk को Play Protect ज़्यादा फ़्लैग करता है)।
- [x] **कोई Dynamic Code Loading नहीं:** Offline मॉडल सिर्फ़ डेटा फ़ाइल (`.onnx`) होंगे, ऐप के प्राइवेट फ़ोल्डर (`filesDir`) में।
- [x] **Clean Signing Config:** पब्लिक रेपो में कोई प्राइवेट की/पासवर्ड नहीं; CI में `KEYSTORE_*` secrets से एक जैसी (consistent) साइनिंग का सपोर्ट।
- [x] **Clean App Identity (Step 2):** कस्टम adaptive icon, साफ़ ऐप नाम, clear privacy summary और साफ़ `AndroidManifest.xml` (`android:allowBackup="false"` ताकि API keys बैकअप में लीक न हों)।
- [x] **Play Protect Install Guide (Step 6):** README में साफ़ हिंदी गाइड कि अगर पहली बार Play Store से बाहर का APK होने पर *"Unrecognized app"* आए, तो सुरक्षित तरीके से *"More details → Install anyway"* कैसे करें।

---

## ✅ स्टेप 1: प्रोजेक्ट फाउंडेशन और बिल्ड-टाइम रिस्क चेक
- [x] **1.1 GitHub और प्रोजेक्ट ढाँचा**
  - [x] `av357740-bit/Ai-voice-Keyboard-` क्लोन करके Android (Kotlin) प्रोजेक्ट स्ट्रक्चर बनाना
  - [x] Gradle (`8.10.2`), AGP (`8.7.3`), Kotlin (`2.0.21`), `minSdk = 26`, `targetSdk = 35`, `compileSdk = 35` लॉक करना
  - [x] `abiFilters = arm64-v8a` सेट करना (APK साइज कम रखने के लिए — ~25–35 MB)
  - [x] `.gitignore` सेट करना (`*.jks`, `*.keystore`, `*.aar`, `local.properties`, `build/`, secrets बाहर रखने के लिए)
- [x] **1.2 डिपेंडेंसी और मॉडल URL वेरिफ़िकेशन (बिल्ड-टाइम रिस्क पहले ही रोके गए)**
  - [x] `sherpa-onnx` रिलीज़ चेक: `releases/latest` `nightly` है (उसमें AAR नहीं है) → पक्का वर्ज़न **`v2.0.4`** (`sherpa-onnx-2.0.4.aar`, ~58 MB raw) लॉक किया गया
  - [x] मॉडल URLs वेरिफ़ाई किए गए (`asr-models` टैग):
    - [x] Whisper Tiny: `sherpa-onnx-whisper-tiny.tar.bz2` (~111 MB)
    - [x] Whisper Base: `sherpa-onnx-whisper-base.tar.bz2` (~198 MB)
    - [x] Dolphin Small Indic Int8: `sherpa-onnx-dolphin-small-ctc-multi-lang-int8-2025-04-02.tar.bz2` (~183 MB)
    - [x] Silero VAD Int8: `silero_vad.int8.onnx` (~213 KB)
  - [x] `tar.bz2` एक्सट्रैक्शन के लिए **`org.apache.commons:commons-compress:1.28.0`** जोड़ा गया (Android stdlib में bzip2/tar नहीं होता!)
  - [x] **Deprecated Library पकड़ी गई:** `androidx.security:security-crypto:1.1.0` deprecated है → उसकी जगह स्टेप 4 में हल्का, नेटिव `AndroidKeyStore` AES-GCM रैपर बनाएँगे (कम ब्लोट + बेहतर सुरक्षा)
  - [x] `scripts/fetch-deps.sh` तैयार किया गया (Step 6 GitHub Actions भी इसे री-यूज़ करेगा)
  - [x] मॉड्यूलर फ़ोल्डर स्ट्रक्चर बनाया गया (`ime/`, `audio/`, `engine/`, `settings/`, `ui/`)

---

## ✅ स्टेप 2: कस्टम Android कीबोर्ड (`InputMethodService`) + स्मार्ट UI
- [x] **2.1 सिस्टम में हर जगह खुलने वाला कीबोर्ड**
  - [x] `AndroidManifest.xml` (Play Protect–safe न्यूनतम परमिशन + `android:allowBackup="false"` + `data_extraction_rules.xml`)
  - [x] `res/xml/method.xml` रजिस्टर करना (WhatsApp, YouTube, Chrome, Notes — हर जगह खुले)
  - [x] पूरा सामान्य कीबोर्ड: English QWERTY, Numbers/Symbols, Backspace (होल्ड = लगातार मिटे), Shift/CapsLock, Space, Enter/Search/Send (`EditorInfo`), Globe/Switch बटन
  - [x] कस्टम Adaptive App Icon और डार्क/लाइट DayNight थीम
- [x] **2.2 ChatGPT / Gemini / Sarvam जैसा AI Voice Strip**
  - [x] बड़ा **Mic ON / OFF** बटन + लाइव 5-बार एनिमेटेड `WaveformView`
  - [x] स्टेटस चिप (`Ready` / `Listening…` / `Processing…` / `Offline Ready` / `Paused` / `Mic Error`)
  - [x] एक-टैप इंजन चिप (`Offline` | `Groq` | `Sarvam`)
  - [x] एक-टैप भाषा/मोड चिप (`हिंदी` | `English` | `Hinglish`)
  - [x] क्विक Punctuation बार (`।`, `,`, `?`, `.`), **Undo Last** बटन और **Settings** गियर आइकन
  - [x] `MainActivity` 3-बटन त्वरित सेटअप और टेस्ट इनपुट बॉक्स (`VoiceSessionHook` स्टेप 3 के लिए तैयार)

---

## ✅ स्टेप 3: बिना Audio Focus वाला लगातार माइक + VAD
- [x] **3.1 वीडियो न रुकने वाली ऑडियो पाइपलाइन (`NoFocusAudioRecorder.kt`)**
  - [x] `AudioManager.requestAudioFocus()` बिल्कुल कॉल **न** करना
  - [x] सीधे `AudioRecord` (16kHz, Mono, 16-bit PCM, `VOICE_RECOGNITION` + फ़ॉलबैक `MIC`)
  - [x] Android का इनबिल्ट `SpeechRecognizer` इस्तेमाल **न** करना
- [x] **3.2 लगातार सुनना, VAD और स्मार्ट ऑटो-ऑफ़ (`VadEngine.kt`, `ContinuousVoiceController.kt`, `WavEncoder.kt`)**
  - [x] Pluggable `SpeechActivityDetector` + `AdaptiveEnergyVad` (noise-floor tracking; Step 4 में Silero VAD प्लग-इन सपोर्ट तैयार)
  - [x] 320ms प्री-रोल रिंग बफ़र (पहला अक्षर कभी न कटे!)
  - [x] Pause ड्यूरेशन कंट्रोल (`Fast` 900ms / `Normal` 1350ms / `Slow` 1800ms)
  - [x] 28s लगातार बोलने पर सुरक्षित ऑटो-चंक
  - [x] **Idle Auto-OFF टाइमर:** `5m` / `10m` / `20m` / `Never` (बोलने पर टाइमर रीसेट, सन्नाटे के बाद डबल-वाइब्रेशन + ऑटो-ऑफ़)
- [x] **3.3 रियल फ़ोन हैंडलिंग**
  - [x] इनकमिंग/आउटगोइंग कॉल पर तुरंत Pause (बिना `READ_PHONE_STATE` परमिशन — `AudioManager.mode` से!), कॉल के बाद ऑटो-रेज़्यूम
  - [x] ईयरफ़ोन/ब्लूटूथ डिस्कनेक्ट पर क्रैश-प्रूफ़ स्विच (`AudioDeviceCallback`)
  - [x] Noise Gate चिप्स (`Low`/`Med`/`High`) + स्पीकर इको टिप (`MainActivity`)
  - [x] कीबोर्ड बंद होने पर सुरक्षित ऑटो-स्टॉप टॉगल + 35-मिनट बाउंडेड `PARTIAL_WAKE_LOCK`

---

## ✅ स्टेप 4: तीनों STT इंजन + 1–2 क्लिक कनेक्ट
- [x] **4.1 Offline इंजन (`sherpa-onnx` v2.0.4 — `OfflineModelManager.kt`, `SherpaOfflineEngine.kt`)**
  - [x] मॉडल विकल्प: Whisper Tiny (~111 MB), Whisper Base (~198 MB), Dolphin Indic Int8 (~183 MB) + Silero VAD (~213 KB)
  - [x] 1-क्लिक इन-ऐप डाउनलोड मैनेजर (Progress, Cancel/Retry, Storage Check, Zip-Slip सेफ़ `tar.bz2` एक्सट्रैक्शन, Integrity Check, Delete)
  - [x] कम RAM फ़ोन के लिए सुरक्षित OOM बचाव (lazy load + `release()` हैंडलिंग)
  - [x] `sherpa-onnx-2.0.4.aar` के असली `javap` signatures से 100% मैच वेरिफ़ाई किया गया
- [x] **4.2 Groq Online इंजन (`GroqSttEngine.kt`)**
  - [x] `POST https://api.groq.com/openai/v1/audio/transcriptions` (`whisper-large-v3-turbo` / `whisper-large-v3`)
  - [x] 1–2 क्लिक सेटअप: `Key पाएँ` + `Paste` + `Test & Save` (zero-quota `/models` टेस्ट, ✅/एरर कारण)
- [x] **4.3 Sarvam AI Online इंजन (`SarvamSttEngine.kt`)**
  - [x] `POST https://api.sarvam.ai/speech-to-text` (`api-subscription-key` हेडर, मॉडल **`saaras:v4`**)
  - [x] मोड: `transcribe` (हिंदी/इंग्लिश) व `codemix` (Hinglish!)
  - [x] 1–2 क्लिक सेटअप: `Key पाएँ` + `Paste` + `Test & Save` (✅/एरर कारण)
- [x] **4.4 स्मार्ट Auto-Fallback और Key सुरक्षा (`SttDispatcher.kt`, `KeystoreSecurePrefs.kt`)**
  - [x] इंटरनेट जाने / `429` लिमिट / `402` क्रेडिट ख़त्म / बिना Key होने पर अपने-आप Offline इंजन पर स्विच
  - [x] नेटिव `AndroidKeyStore` AES-256-GCM एन्क्रिप्टेड Key स्टोरेज (कोई deprecated crypto lib नहीं)
  - [x] `AiVoiceImeService` में serialized transcription queue + field-safety token + Silero VAD auto-attach

---

## ✅ स्टेप 5: टेक्स्ट क्वालिटी, सुरक्षा, पॉपअप, Intro और UX पॉलिश
- [x] **5.1 स्मार्ट टेक्स्ट इन्सर्शन (`TextPostProcessor.kt`)**
  - [x] Cursor/Target ऐप सेफ़्टी (`inputSessionToken` से दूसरे टेक्स्ट बॉक्स में गलत पुराना वाक्य न चिपके)
  - [x] सही स्पेस, इंग्लिश कैपिटलाइज़ेशन और Whisper सन्नाटा हैल्ल्यूसिनेशन फ़िल्टर (`Thank you` / `धन्यवाद` / `Subtitles by...`)
  - [x] तुरंत रिपीट हुए डुप्लीकेट वाक्यों को रोकना
- [x] **5.2 सुरक्षा, Groq लिमिट बचाव और Onboarding**
  - [x] `AndroidKeyStore` AES-GCM एन्क्रिप्टेड की स्टोरेज (Step 4 में पूरा)
  - [x] `GroqQuotaTracker.kt` (UTC रीसेट डेली काउंटर `X / 100 req`) + **Smart Phrase Merging** (+450ms पॉज़ जोड़ना)
- [x] **5.3 यूज़र-माँगे गए एक्स्ट्रा UX फीचर्स (`Developer: Pravej Ahmad`)**
  - [x] **अपग्रेडेड ऐप लोगो** (keycap + glowing voice wave + mic + AI sparkle)
  - [x] **Intro / Splash स्क्रीन (`IntroActivity.kt`)** — पहली बार फीचर हाईलाइट्स + `Developer: Pravej Ahmad` + `"शुरू करें"`, बाद में तेज़ स्प्लैश + *"Intro दोबारा देखें"* बटन
  - [x] **ऑप्शनल फ्लोटिंग माइक पॉपअप (`FloatingMicService.kt` + `ImeTextBridge.kt`)** — स्क्रीन पर ड्रैगेबल बबल → टैप पर छोटा माइक पैनल → बोलने पर सीधे एक्टिव बॉक्स में टाइप (या क्लिपबोर्ड में कॉपी), Android 14/15 `foregroundServiceType="microphone"` अनुपालन और `SYSTEM_ALERT_WINDOW` के साथ साफ़ Play Protect नोट
  - [x] **Exit Confirmation Dialog** (`OnBackPressedCallback` → *"क्या आप बाहर निकलना चाहते हैं?"*)

---

## ✅ स्टेप 6: GitHub Actions ऑटो-बिल्ड (APK), सेल्फ़-चेक और हैंडओवर
- [x] **6.1 CI Workflow (`.github/workflows/build-apk.yml`)**
  - [x] Push पर `scripts/fetch-deps.sh` चलाकर `sherpa-onnx-2.0.4.aar` लाना और Gradle 8.10.2 APK बिल्ड करना (preinstalled Android SDK API 35)
  - [x] Optional GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) से consistent Release साइनिंग
  - [x] APK को Actions Artifacts में अपलोड करना (`AI-Voice-Keyboard-APK`, 30 दिन की वैलिडिटी)
- [x] **6.2 वेरिफ़िकेशन और डिबग लूप**
  - [x] Run #51274880968 (legacy SDK `tools` पैकेज) फिक्स किया गया
  - [x] Run #51275101558 (6 छोटे Kotlin compile एरर) फिक्स किए गए
  - [x] **Run #51275838347 — GREEN (`SUCCESS`) in 1m18s!** (`AI-Voice-Keyboard-debug.apk`: 44 MB extracted / 20.54 MB zip download)
- [x] **6.3 सरल हिंदी यूज़र गाइड (`README.md`)**
  - [x] APK डाउनलोड लिंक, इंस्टॉलेशन, **Google Play Protect** गाइड, API Key 2-क्लिक गाइड और रियल-फ़ोन टेस्ट चेकलिस्ट
