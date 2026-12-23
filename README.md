# AI Voice Keyboard

**Developer:** Pravej Ahmad

एक कस्टम Android कीबोर्ड (`InputMethodService`) जो ChatGPT, Gemini और Sarvam AI की तरह **लगातार सुनकर बोलकर टाइप करता है**—और **बैकग्राउंड वीडियो/ऑडियो को बिल्कुल नहीं रोकता** (कोई `AudioFocus` रिक्वेस्ट नहीं, कोई Android `SpeechRecognizer` नहीं)।

- **Offline (डिफ़ॉल्ट — 100% फ्री, अनलिमिटेड, बिना इंटरनेट):** `sherpa-onnx` v2.0.4 (`Whisper Tiny`, `Whisper Base`, या `Dolphin Indic` + `Silero VAD`)
- **Groq Whisper (ऑनलाइन, डेली फ्री लिमिट):** `whisper-large-v3-turbo` / `whisper-large-v3` (1–2 क्लिक सेटअप + डेली काउंटर)
- **Sarvam AI `saaras:v4` (ऑनलाइन, हिंदी/Hinglish बेस्ट):** `codemix` मोड (1–2 क्लिक सेटअप)
- **ऑप्शनल फ्लोटिंग माइक पॉपअप:** स्क्रीन पर कहीं भी छोटा ड्रैगेबल माइक बबल
- **स्मार्ट सुरक्षा व UX:** `AndroidKeyStore` AES-256-GCM एन्क्रिप्टेड Key स्टोरेज, Idle Auto-OFF (`5m`/`10m`/`20m`/`Never`), कॉल पर ऑटो-Pause, Intro/Splash स्क्रीन और Exit Confirmation डायलॉग।

---

## 📥 APK कैसे डाउनलोड करें (Android Studio की ज़रूरत नहीं!)
1. GitHub रेपो के **Actions** टैब में जाएँ: [Build Android APK Runs](https://github.com/av357740-bit/Ai-voice-Keyboard-/actions)
2. सबसे ऊपर वाला **हरा (✅)** रन खोलें।
3. नीचे **Artifacts** सेक्शन में **`AI-Voice-Keyboard-APK`** पर क्लिक करके ज़िप डाउनलोड करें।
4. ज़िप को खोलें (Extract) और अंदर की **`AI-Voice-Keyboard-debug.apk`** फ़ाइल फ़ोन में इंस्टॉल करें।

---

## 🛡️ Google Play Protect चेतावनी आए तो क्या करें?
यह ऐप Play Store पर नहीं बल्कि सीधे GitHub से sideload होता है, इसलिए पहली बार Play Protect *"Unrecognized app"* या *"Unsafe app blocked"* दिखा सकता है:
1. पॉपअप पर **"More details" (ज़्यादा जानकारी)** दबाएँ।
2. फिर **"Install anyway" (फिर भी इंस्टॉल करें)** पर टैप करें।
3. अगर ऐप की **Overlay (फ्लोटिंग पॉपअप)** सुविधा का इस्तेमाल न करना हो, तो उसे बंद रखें—मुख्य कीबोर्ड इसके बिना भी हर ऐप में पूरी तरह काम करता है।

---

## 🚀 इंस्टॉल के बाद 3 आसान स्टेप
1. ऐप खोलें → **Intro** पर **"शुरू करें"** दबाएँ।
2. होम स्क्रीन पर तीनों बटन क्रम से दबाएँ:
   - **1. Mic अनुमति दें**
   - **2. Keyboard चालू करें** → लिस्ट में **AI Voice Keyboard** ON करें
   - **3. AI Voice Keyboard चुनें**
3. **Offline इंजन** कार्ड में `Tiny (111 MB)` चुनकर **"डाउनलोड करें"** पर 1 क्लिक करें — अब **100% फ्री, अनलिमिटेड, बिना इंटरनेट** तैयार!

---

## 🔑 Groq / Sarvam API Key कैसे जोड़ें (ऑप्शनल, 1–2 क्लिक)
1. ऐप में **Groq Whisper** या **Sarvam AI** कार्ड पर **"Key पाएँ"** दबाकर अपनी Key कॉपी करें।
2. ऐप में वापस आकर **"Paste"** → **"Test & Save"** दबाएँ।
3. हरा ✅ दिखे तो तैयार! अब कीबोर्ड की ऊपर वाली पट्टी से `Offline` | `Groq` | `Sarvam` पर 1 टैप में स्विच करें।
4. इंटरनेट या लिमिट ख़त्म होने पर ऐप अपने-आप **Offline इंजन** पर स्विच हो जाएगा।

---

## ✅ रियल फ़ोन पर टेस्ट करने की चेकलिस्ट
- [ ] YouTube / वीडियो चलाएँ → WhatsApp या Notes खोलें → **Mic ON** दबाएँ → **वीडियो रुके बिना** बोलकर टाइप होना चाहिए।
- [ ] **ईयरफ़ोन** और **स्पीकर** दोनों पर टेस्ट करें (स्पीकर पर *Noise Gate = High* रखें)।
- [ ] **5m / 10m** Idle Auto-OFF चुनकर सन्नाटा छोड़ें → तय समय बाद डबल-वाइब्रेशन के साथ माइक अपने-आप बंद हो।
- [ ] बोलने के दौरान **कॉल** आए → माइक तुरंत `Paused (Call)` हो जाए, कॉल कटने पर वापस तैयार।
- [ ] **इंटरनेट बंद** करके `Offline` मोड में लगातार बोलें → बिना नेटवर्क टाइप हो।
- [ ] `पॉपअप चालू करें` दबाएँ → छोटा ड्रैगेबल बबल टैप करके बोलें → टेक्स्ट टाइप हो (या क्लिपबोर्ड में कॉपी)।
- [ ] बैक बटन दबाने पर *"बाहर निकलें?"* डायलॉग दिखे।

---

## प्लान और स्टेटस
पूरा 6-स्टेप मास्टर प्लान **[PLAN.md](PLAN.md)** में है।

- [x] **स्टेप 1:** प्रोजेक्ट फाउंडेशन, वर्ज़न लॉकिंग, `sherpa-onnx v2.0.4` वेरिफ़िकेशन
- [x] **स्टेप 2:** कस्टम कीबोर्ड + AI Voice Strip UI
- [x] **स्टेप 3:** बिना Audio Focus वाला लगातार माइक + VAD + Idle Auto-OFF
- [x] **स्टेप 4:** Offline + Groq + Sarvam `saaras:v4` इंजन + 1–2 क्लिक Key सेटअप + Auto-Fallback
- [x] **स्टेप 5:** `TextPostProcessor`, Groq डेली काउंटर, Intro/Splash, फ्लोटिंग पॉपअप, लोगो, `Developer: Pravej Ahmad`, Exit डायलॉग
- [x] **स्टेप 6:** GitHub Actions ऑटो-बिल्ड (APK) वेरिफ़ाइड ✅ — [Run #51275838347](https://github.com/av357740-bit/Ai-voice-Keyboard-/actions/runs/51275838347) (`AI-Voice-Keyboard-APK`, 20.54 MB zip / 44 MB APK)

## मॉड्यूल स्ट्रक्चर
- `app/src/main/java/com/aivoicekeyboard/app/ime/` — कस्टम कीबोर्ड सर्विस, `WaveformView`, `ImeTextBridge`
- `app/src/main/java/com/aivoicekeyboard/app/audio/` — `NoFocusAudioRecorder`, `VadEngine`, `ContinuousVoiceController`, `WavEncoder`
- `app/src/main/java/com/aivoicekeyboard/app/engine/` — `OfflineModelManager`, `SherpaOfflineEngine`, `GroqSttEngine`, `SarvamSttEngine`, `SttDispatcher`, `TextPostProcessor`
- `app/src/main/java/com/aivoicekeyboard/app/settings/` — `VoiceModels`, `UiPrefs`, `KeystoreSecurePrefs`, `GroqQuotaTracker`
- `app/src/main/java/com/aivoicekeyboard/app/ui/` — `IntroActivity`, `MainActivity`, `FloatingMicService`
