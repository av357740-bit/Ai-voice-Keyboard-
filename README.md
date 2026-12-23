# AI Voice Bubble (v0.2.0 — Wispr Flow Style)

**Developer:** Pravej Ahmad

> **कोई नया कीबोर्ड नहीं!** आपका पहले से मौजूद डिफ़ॉल्ट कीबोर्ड (Gboard / Samsung Keyboard आदि) **100% वैसा ही रहता है**। जैसे ही आप किसी भी ऐप में लिखने के लिए कीबोर्ड खोलते हैं, **AI Voice Bubble** अपने-आप स्क्रीन पर एक सुंदर फ़्लोटिंग माइक के रूप में आ जाता है—और कीबोर्ड बंद होते ही अपने-आप छिप जाता है।

## मुख्य फीचर्स
- **बिल्कुल Wispr Flow जैसा फ़्लोटिंग अनुभव:** `AccessibilityService` कीबोर्ड और टेक्स्ट बॉक्स को पहचानकर बबल को अपने-आप दिखाता/छिपाता है और बोली हुई बात सीधे लिख देता है (पासवर्ड फ़ील्ड को कभी नहीं छूता!)।
- **असली लाइव साउंडवेव (`FloatingWaveOrbView`):** माइक ON होते ही चुप रहने पर शांत फ़्लैट डॉट्स; बोलते समय असली आवाज़ के हिसाब से **7 ग्लोइंग वेव बार्स**!
- **वीडियो कभी नहीं रुकता:** `AudioRecord` सीधे बिना `AudioFocus` रिक्वेस्ट के चलता है।
- **4 इंजन (कोई भी AI काम करे!):**
  1. **Offline (`sherpa-onnx` v2.0.4):** 100% फ्री, अनलिमिटेड, बिना इंटरनेट (`Whisper Tiny` / `Whisper Base` / `Dolphin Hindi+` + `Silero VAD`)
  2. **Groq Whisper:** `https://api.groq.com/openai/v1/audio/transcriptions` (`whisper-large-v3-turbo` / `whisper-large-v3`)
  3. **Sarvam AI `saaras:v4`:** `https://api.sarvam.ai/speech-to-text` (हिंदी/Hinglish `codemix`!)
  4. **Any AI (Custom OpenAI-Compatible):** OpenAI, OpenRouter, Together, xAI, या कोई भी खुद का Whisper सर्वर!
- **इन-ऐप लाइव टेस्ट:** ऐप के अंदर ही **"🎤 बोलकर टेस्ट करें"** बटन से असली वेव और AI ट्रांसक्रिप्शन तुरंत जाँचें!
- **स्मार्ट की सेविंग:** `AndroidKeyStore` AES-256-GCM (फॉल्ट-टॉलरेंट read-back वेरिफ़िकेशन के साथ), ताकि Key कभी चुपचाप ग़ायब न हो—साथ में मास्क्ड प्रीव्यू (`gsk_•••4f2a`) और सटीक HTTP एरर संदेश।

---

## 🚀 सेटअप (3 आसान स्टेप — Gboard बदलने की ज़रूरत नहीं!)
1. **APK इंस्टॉल करें:** GitHub Actions से `AI-Voice-Bubble-APK` डाउनलोड कर इंस्टॉल करें। (Play Protect चेतावनी आए तो *More details → Install anyway*।)
2. **Android 13/14/15 पर Restricted Settings अनलॉक करें (एक बार):**
   - ऐप में *"Allow Restricted Settings खोलें"* दबाएँ → **App Info** → ऊपर **⋮ मेनू** → **Allow restricted settings**।
3. **दो अनुमतियाँ दें:**
   - **1. Mic अनुमति दें**
   - **2. फ़्लोटिंग माइक (Accessibility) चालू करें** → लिस्ट में **AI Voice Bubble** ON करें।

बस! अब WhatsApp, YouTube, Chrome, Notes—कहीं भी टाइप करने के लिए अपना पुराना कीबोर्ड खोलें, **फ़्लोटिंग माइक बबल अपने-आप आ जाएगा**!

## 🔧 Live API टेस्ट रिपोर्ट (v0.2.0)
- `POST https://api.sarvam.ai/speech-to-text` (`model=saaras:v4`, `mode=codemix`, `api-subscription-key`) → **Live HTTP 403 `invalid_api_key_error`** वेरिफ़ाइड ✅
- `POST https://api.groq.com/openai/v1/audio/transcriptions` (`model=whisper-large-v3-turbo`, `Authorization: Bearer`) → **Live HTTP 401 `invalid_api_key`** वेरिफ़ाइड ✅
- `GET https://api.groq.com/openai/v1/models` → **Live HTTP 401 `invalid_api_key`** वेरिफ़ाइड ✅
- JUnit unit tests (`WavEncoder`, `KeystoreSecurePrefs.sanitizeKey/maskKey`, `CustomOpenAiSttEngine.resolveEndpoint`, `AdaptiveEnergyVad.computeRms`) → GitHub Actions CI में ऑटो-रन!
