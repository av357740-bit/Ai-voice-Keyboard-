# AI Voice Bubble (v0.3.0 — Play Protect-Friendly Release)

**Developer:** Pravej Ahmad

> **कोई नया कीबोर्ड नहीं! कोई `AccessibilityService` नहीं!**
> आपका पुराना कीबोर्ड (Gboard / Samsung Keyboard) **100% वैसा ही रहता है**। इस ऐप में एक प्रीमियम **डार्क-ग्लास फ़्लोटिंग माइक पिल** है — टैप करें, **असली 9-बार ग्लोइंग वेव** के साथ बिना वीडियो रोके बोलें, टेक्स्ट अपने-आप **Clipboard + History** में सेव होता है, और जहाँ चाहें **1-टैप Paste** करें!

## v0.3.0 में क्या बेहतर हुआ?
- **Play Protect-Friendly आर्किटेक्चर:** `BIND_ACCESSIBILITY_SERVICE` और `BIND_INPUT_METHOD` दोनों पूरी तरह हटा दिए गए!
- **असली Signed Release APK (`debuggable=false`, R8 minified, RSA-2048 v2/v3 signed):** अब `app-debug.apk` नहीं!
- **प्रीमियम डार्क-ग्लास UI:** Deep obsidian `#060A12`, frosted glass cards, electric teal-cyan gradient chips, edge-snapping floating orb!
- **असली 9-बार ग्लोइंग लाइव वेवफ़ॉर्म (`FloatingWaveOrbView`):** चुप रहने पर शांत फ़्लैट डॉट्स; बोलते समय असली `AudioRecord` आवाज़ के हिसाब से ग्लोइंग वेव्स!
- **Voice History (`VoiceHistoryStore`):** आख़िरी 50 बोली हुई आवाज़ें सेव — ऐप में **1-टैप Copy**, long-press Delete, या Clear All!
- **4 इंजन (कोई भी AI):** `Offline (sherpa-onnx v2.0.4)` | `Groq Whisper` | `Sarvam AI saaras:v4` | `Any AI (Custom OpenAI-Compatible)`
- **इन-ऐप लाइव टेस्ट:** **"🎤 बोलकर टेस्ट करें"** → नतीजा वहीं दिखेगा + **कॉपी करें** बटन!

## सेटअप (बस 3 क्लिक)
1. GitHub Actions से **`AI-Voice-Bubble-v0.3.0-Release-APK`** डाउनलोड करें और इंस्टॉल करें।
2. ऐप खोलें → **1. Mic अनुमति दें** → **2. Overlay अनुमति दें** → **● फ़्लोटिंग माइक चालू करें**।
3. `Offline` मॉडल डाउनलोड करें (100% फ्री, अनलिमिटेड) या `Groq` / `Sarvam` / `Any AI` Key डालकर `Test & Save` करें।

> **नोट (अपडेट के लिए Persistent Signing Key):** बिना GitHub Secrets के भी CI हर बार एक असली unique RSA-2048 Release APK बनाता है; अगर भविष्य में बिना पुराने ऐप को uninstall किए सीधे update करना हो, तो GitHub repo Secrets में `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` जोड़ सकते हैं।

> **Play Protect ईमानदार नोट:** Play Store के बाहर से sideload किए गए नए APK पर कभी-कभी *"Unknown app — Scan / Install anyway"* चेतावनी आ सकती है, पर `AccessibilityService` और `debuggable=true` हटाने से India Play Protect का हार्ड-ब्लॉक कारण समाप्त कर दिया गया है।
