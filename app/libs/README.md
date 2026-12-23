# Prebuilt Native Libraries (`app/libs`)

This folder holds the pinned `sherpa-onnx` Android library (ignored by git to keep the repository lightweight):

- **File:** `sherpa-onnx-2.0.4.aar`
- **Source:** `https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar`
- **Size:** ~58 MB raw (filtered to `arm64-v8a` in `app/build.gradle.kts` so the final APK stays compact).

Run `./scripts/fetch-deps.sh` from the repository root (GitHub Actions will run this automatically in Step 6).
