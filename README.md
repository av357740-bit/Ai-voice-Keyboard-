# AI Voice Keyboard

एक कस्टम Android कीबोर्ड (`InputMethodService`) जो:
- बैकग्राउंड वीडियो/ऑडियो को **रोके बिना** लगातार बोलकर टाइप करता है (no `AudioFocus` request),
- **Offline (`sherpa-onnx`)** मोड में 100% फ्री और अनलिमिटेड काम करता है, और
- ऑप्शनल **Groq Whisper** व **Sarvam AI (`saaras:v4`)** API key के लिए 1–2 क्लिक सेटअप देता है।

## प्लान और स्टेटस
पूरा 6-स्टेप नेस्टेड प्लान और Google Play Protect गाइडलाइन **[PLAN.md](PLAN.md)** में है।

- [x] **स्टेप 1:** प्रोजेक्ट फाउंडेशन, वर्ज़न लॉकिंग, `sherpa-onnx v2.0.4` व मॉडल URL वेरिफ़िकेशन, Play Protect–safe कॉन्फ़िग
- [x] **स्टेप 2:** कस्टम कीबोर्ड + AI Voice Strip UI (`WaveformView`, QWERTY/Symbols, Undo, Setup Wizard)
- [x] **स्टेप 3:** बिना Audio Focus वाला लगातार माइक + VAD + Idle Auto-OFF (`NoFocusAudioRecorder`, `ContinuousVoiceController`)
- [x] **स्टेप 4:** Offline (`sherpa-onnx` v2.0.4) + Groq + Sarvam `saaras:v4` इंजन + 1–2 क्लिक Key सेटअप + Auto-Fallback
- [x] **स्टेप 5:** `TextPostProcessor`, Groq डेली काउंटर, Intro/Splash, फ्लोटिंग माइक पॉपअप, लोगो, `Developer: Pravej Ahmad`, Exit डायलॉग
- [ ] **स्टेप 6:** GitHub Actions ऑटो-बिल्ड (APK) और हिंदी यूज़र गाइड

**Developer:** Pravej Ahmad

## मॉड्यूल स्ट्रक्चर
- `app/src/main/java/com/aivoicekeyboard/app/ime/` — कस्टम कीबोर्ड सर्विस
- `app/src/main/java/com/aivoicekeyboard/app/audio/` — `AudioRecord` + VAD + Idle Auto-OFF
- `app/src/main/java/com/aivoicekeyboard/app/engine/` — Offline (`sherpa-onnx`), Groq, Sarvam
- `app/src/main/java/com/aivoicekeyboard/app/settings/` — `AndroidKeyStore` सुरक्षित प्रेफ़रेंसेज़
- `app/src/main/java/com/aivoicekeyboard/app/ui/` — Setup Wizard, Settings, Model Download UI
