# OpenWhispr-Based Free Android Voice App — 5-Step Plan

**App Branding:** AI Voice Bubble (`Developer: Pravej Ahmad`)
**Foundation:** Native Kotlin Android (proven `v0.3.0` core) + ported `openwhispr-mobile` (MIT) design tokens, architecture & free local-first features.
**Goal:** 100% free, no login, no paywall, no cloud sync, Play Protect–safe (`NO BIND_ACCESSIBILITY_SERVICE`), keeps user's default keyboard (Gboard/Samsung) intact, never stops background video/audio (`NO requestAudioFocus()`).

---

## 1. Audit of Uploaded `openwhispr-mobile` Reference (3 Zips, 1,198 files)

- **License:** MIT License (`Copyright (c) 2026 Gizmo Labs Inc.`). Attribution preserved in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- **Stack in Reference:** Expo SDK 58 / React Native 0.88.2 / Node 24 — **no `android/` folder**; most native modules/plugins target iOS (`storekit`, `apple-llm`, `keyboard-extension`, `activity-extension`, `share-extension`, `settings-bundle`, `hotkey-dictation`, `ios-cxx-standard`, `pod-deployment-target`, `app-delegate-links`).
- **Architectural Decision (Step 1):** Rather than attempting a fragile, heavy Expo-Android prebuild filled with iOS/SaaS bloat, we port `openwhispr-mobile`'s **design tokens, screen architecture, local data models, dictionary, snippets, notes, history, style/cleanup prompts, and onboarding UX** onto our already-verified native Kotlin Android project (`sherpa-onnx v2.0.4`, `NoFocusAudioRecorder`, Groq Whisper, Sarvam `saaras:v4`, Any AI BYOK, 3-min Signed Release APK CI).

### Stripped (Paid / Login / Cloud / Team / iOS-only / Play Protect–Unsafe)
- Auth & accounts: `better-auth`, `@better-auth/expo`, `AuthScreen`, `AccountScreen`, `ProfileScreen`, `ReferralScreen`
- Paywalls & monetization: `expo-superwall`, `react-native-purchases` (RevenueCat), `storekit`, `useSuperwallIdentityStore`, `useUsageStore` word-limit paywall
- Tracking & crash/OTA SaaS: `react-native-appsflyer`, `@sentry/react-native`, `expo-tracking-transparency`, `expo-updates`
- Cloud sync & team spaces: entire `src/sync/*`, `spaces`, `conflictServerNote`, `folderDeleteJournal`, `useSharedDictionaryStore`, `useAffiliateStore`
- Calendar & meeting bloat: `googleCalendar*`, `UpcomingMeetingsScreen`, `GoogleCalendarIntegrationScreen`, `MeetingDebugScreen`, `ParakeetBenchmarkScreen`
- iOS-only modules/plugins: `apple-llm`, `expo-apple-authentication`, `app-group-storage`, `live-activity`, `pip-tutorial`, `keyboard-extension`, `activity-extension`, `share-extension`, `hotkey-dictation`, `settings-bundle`, `ios-cxx-standard`, `pod-deployment-target`, `app-delegate-links`
- Play Protect triggers: `BIND_ACCESSIBILITY_SERVICE`, `BIND_INPUT_METHOD`, `READ_PHONE_STATE` (never added)

### Kept & Ported (100% Free Local-First Core)
- Exact `openwhispr-mobile` Figma Light/Dark design tokens (`#4577e9` brand blue, `#6c50e9` accent violet, `#5588F0 -> #3466E2` Brand Glass gradient, neutral surfaces & semantic states)
- Floating voice dictation + live soundwave (over Gboard/Samsung; video keeps playing)
- **Notes** (title, content, enhanced content, search, copy, share, delete — purely local)
- **History** (spoken transcript log, 1-tap copy, delete, clear all)
- **Personal Dictionary** (manual/learned words → passed as keyterms/prompt hint)
- **Snippets** (`trigger` → `replacement` automatic expansion)
- **My Style & AI Cleanup Prompts** (Clean / Formal / Casual / Bullets / Hinglish / Custom + optional AI polish via Groq/OpenAI-compatible API)
- **Offline Model Download** (`sherpa-onnx v2.0.4` Whisper Tiny/Base/Dolphin + Silero VAD)
- **BYOK Engines** (Groq Whisper, Sarvam `saaras:v4`, Any OpenAI-compatible AI, Keystore-encrypted storage)
- **Onboarding (no login/paywall)**, **Privacy & Data**, **Open Source Licenses**, **`Developer: Pravej Ahmad`**

---

## 2. Five-Step Execution Checklist

### स्टेप 1 — सेटअप व सफ़ाई (Done — CI #51357922785)
- [x] Merge & inspect all 3 `openwhispr-mobile` zips in scratch workspace (never commit raw zips/bloat to repo)
- [x] Complete paid / login / cloud / iOS-only audit and document architectural choice
- [x] Add MIT attribution in `THIRD_PARTY_NOTICES.md` while keeping `Developer: Pravej Ahmad`
- [x] Port Light/Dark design tokens (`ow_tokens.xml` + `values-night/ow_tokens.xml` + `bg_brand_glass.xml`)
- [x] Add clean local-first data layer (`LocalModels.kt`, `LocalNotesStore.kt`, `LocalDictionaryStore.kt`, `LocalSnippetsStore.kt`, `LocalStyleStore.kt`)
- [x] Add JVM unit tests (`LocalDataHelpersTest.kt`)
- [x] Bump version to `0.4.0` (`versionCode = 4`) and verify repo stays clean & Play Protect–safe

### स्टेप 2 — मुख्य फ़्लो (Done — CI #51359990084)
- [x] Login-free, paywall-free Onboarding / Intro flow with Brand Glass style
- [x] Tabbed main shell: `Dictate / Pill`, `Notes`, `History`, `Smart`, `Settings`
- [x] Notes CRUD UI (create from dictation, edit, pin, search, copy, share, delete)
- [x] Enhanced History UI (search, 1-tap copy, save to Note, delete, clear all)
- [x] Live soundwave synced cleanly to real mic amplitude (calm when silent)
- [x] Open Source Licenses dialog + Exit confirmation dialog + `Developer: Pravej Ahmad`

### स्टेप 3 — डिक्टेशन स्मार्टनेस (Done — CI #51361469161)
- [x] Dictionary auto-feeds as prompt hint into Groq Whisper & Custom OpenAI-compatible STT
- [x] Offline filler removal + Snippets trigger expansion wired into BOTH in-app Dictate & Floating Pill (`SttDispatcher`)
- [x] My Style screen upgraded with `Custom` tone prompt + Offline/AI toggles + Live Preview tester
- [x] Optional AI Cleanup / Polishing pass (`AiTextPolisher`) via Groq (`llama-3.1-8b-instant`) or OpenAI-compatible `/chat/completions`, plus 1-tap `✨ Polish` button on Dictate & Notes

### स्टेप 4 — इंजन (100% फ्री / BYOK) (Done — CI #51364269066)
- [x] Live-verified all 4 `sherpa-onnx` offline model URLs (`HTTP 200`): Whisper Tiny (111 MB), Whisper Base (198 MB), Dolphin Indic (183 MB), Silero VAD (213 KB)
- [x] Added instant cancellation check inside `.tar.bz2` extraction inner loop (`OfflineModelManager`)
- [x] Live-verified Groq `/models` (`401`), Groq `/chat/completions` (`401`), and Sarvam `saaras:v4` `codemix` (`403`) endpoint contracts
- [x] Fixed Groq daily quota tracking to count HTTP `2xx` responses only (not failed key/server requests)
- [x] Enhanced `ApiErrorParser` with clear Hindi action hints for 401/402/403/429
- [x] Confirmed zero `requestAudioFocus()` and zero `SpeechRecognizer` usage across the entire codebase

### स्टेप 5 — बिल्ड और टेस्ट (COMPLETE — v0.4.0)
- [x] Updated GitHub Actions artifact name to `AI-Voice-Bubble-v0.4.0-Release-APK`
- [x] Final static audit passed: XML valid, ViewBindings matched, 0 Play Protect triggers, 0 forbidden APIs, 0 archives/keystores
- [x] Updated `README.md` with Hindi install/usage guide, features, and MIT attribution
- [x] Signed Release APK built on GitHub Actions & bookmarked for direct download
