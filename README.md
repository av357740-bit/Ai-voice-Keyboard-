# AI Voice Bubble (v0.5.0 Release)

**Developer:** Pravej Ahmad  
**License:** Free & Open — see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) (`openwhispr-mobile` MIT notice & `sherpa-onnx` Apache 2.0 notice).

एक **100% फ्री, बिना लॉगिन, बिना पेवॉल** Android वॉइस डिक्टेशन ऐप — जो **वीडियो/ऑडियो रोके बिना** लगातार बोलकर लिखता है और आपका पुराना कीबोर्ड (Gboard / Samsung Keyboard) **बिल्कुल वैसा ही** रखता है!

---

## मुख्य फ़ीचर्स (v0.5.0)

- **Brand Glass 5-Tab UI (`openwhispr-mobile`-inspired):** Light & Dark दोनों थीम के साथ:
  - **Dictate:** रीयल-टाइम वॉइस डिक्टेशन + 9-बार असली ग्लोइंग लाइव वेवफ़ॉर्म (बोलने पर चलती है, चुप रहने पर शांत!) + 1-टैप **Copy / ✨ Polish / Share / Note सेव** + फ़्लोटिंग माइक पिल सेटअप।
  - **AI Voice IME:** ऐप में "AI Voice Bubble" कीबोर्ड खोलकर बोलते ही सक्रिय text field में Hindi/English text लिखा जा सकता है। पुराने Gboard/Samsung को हटाने की जरूरत नहीं।
  - **Notes:** 100% लोकल वॉइस नोट्स (बनाएँ, एडिट करें, **Pin**, सर्च, कॉपी, शेयर, डिलीट और **✨ AI Polish**)।
  - **History:** सर्च के साथ पूरी डिक्टेशन हिस्ट्री (अंतिम 50) — 1-टैप Copy, Note में सेव और हटाने के बटन।
  - **Smart:** लोकल **Personal Dictionary** (Groq/Custom प्रॉम्प्ट में जाती है), **Snippets** (शॉर्टकट ऑटो-एक्सपैंड), **My Style** (`Clean / Formal / Casual / Bullets / Hinglish / Custom`), Offline फ़िलर सफ़ाई और लाइव टेस्ट प्रीव्यू।
  - **Settings:** Offline मॉडल डाउनलोड, Groq Whisper, Sarvam AI (`saaras:v4`), Any AI (OpenAI-compatible), ऑटो-ऑफ़ टाइमर, Noise Gate, **Open Source Licenses**, Intro रीप्ले और Exit कन्फ़र्मेशन।
- **वीडियो कभी नहीं रुकता:** कोई `requestAudioFocus()` नहीं, कोई Android `SpeechRecognizer` नहीं।
- **Play Protect-Friendly (India):** कोई `BIND_ACCESSIBILITY_SERVICE`, कोई `BIND_INPUT_METHOD` और कोई `READ_PHONE_STATE` नहीं; R8-मिनिफ़ाइड **Signed Release APK** (`debuggable=false`, `arm64-v8a`)।
- **इंजन (100% आपके कंट्रोल में):**
  - **Offline (फ्री, अनलिमिटेड):** `sherpa-onnx v2.0.4` (`Whisper Tiny ~111 MB`, `Whisper Base ~198 MB`, `Dolphin Indic ~183 MB`, `Silero VAD ~213 KB`)।
  - **Groq Whisper (BYOK):** `whisper-large-v3-turbo` / `whisper-large-v3` + AI Polish (`llama-3.1-8b-instant`)।
  - **Sarvam AI (BYOK):** `saaras:v4` (`codemix` हिंदी/Hinglish)।
  - **Any AI (BYOK):** कोई भी OpenAI-compatible `/audio/transcriptions` व `/chat/completions` सर्वर।
  - API Keys केवल आपके फ़ोन में (`AndroidKeyStore` AES-256-GCM) सेव होती हैं।

---

## फ़ोन में कैसे इंस्टॉल और इस्तेमाल करें (सरल हिंदी गाइड)

1. GitHub **Actions → Build Signed Release APK** (सबसे ऊपर वाला हरा ✅ Run) खोलें और **`AI-Voice-Bubble-v0.5.0-Release-APK`** ज़िप डाउनलोड करें।
2. ज़िप Extract करके अंदर की **`AI-Voice-Bubble-v0.5.0-release.apk`** इंस्टॉल करें।
   - *टिप:* अगर पुराना `v0.3.0` या `v0.2.0` अलग key से बना हो और "App not installed" दिखाए, तो पहले पुराना ऐप Uninstall करके नया इंस्टॉल करें।
3. ऐप खोलकर **1. Mic अनुमति दें** और **2. फ़्लोटिंग अनुमति दें (Overlay)** दबाएँ।
4. **इंजन चुनें:**
   - **बिना इंटरनेट व अनलिमिटेड:** `Settings → Offline → Tiny (111 MB) → डाउनलोड करें`।
   - **सुपर तेज़ / सटीक (वैकल्पिक):** `Settings → Groq` या `Sarvam` या `Any AI` में अपनी API Key पेस्ट करके **Test & Save** दबाएँ।
5. **बोलना शुरू करें:**
   - ऐप के **Dictate** टैब में सीधे बोलें, या **फ़्लोटिंग माइक चालू करें** दबाकर किसी भी ऐप में Gboard के साथ बोलें — टेक्स्ट अपने-आप कॉपी हो जाएगा, बस **Paste** दबाएँ!
   - सीधे text field में लिखने के लिए Android में `Settings → System → Languages & input → Virtual keyboard → Manage keyboards` खोलकर **AI Voice Bubble** ऑन करें और keyboard switcher से चुनें।

---

## बिल्ड और टेस्ट

- हर पुश पर GitHub Actions (`.github/workflows/build-apk.yml`) `testDebugUnitTest` और Signed Release `assembleRelease` चलाता है।
- विस्तृत 5-स्टेप प्लान व `openwhispr-mobile` ऑडिट: [OPENWHISPR_PLAN.md](OPENWHISPR_PLAN.md)
