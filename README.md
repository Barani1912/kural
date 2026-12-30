# Kural: Offline Bilingual (English + Tamil) Voice-to-Text for Android

**Kural** is an offline, privacy-first Android voice dictation app. It runs **100% on-device** with zero cloud APIs or internet dependency, supporting **English** and **Tamil (தமிழ்)** with automatic spoken language detection.

---

## Models and Technology Used

* **Speech Recognition Engine:** [Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) ([`dkaraush/tinyasr`](https://github.com/dkaraush/tinyasr)), Apache 2.0 licensed, INT4-quantized Zipformer2 models running on CPU with ARM NEON/dotprod SIMD acceleration.
* **Bundled Models (`app/src/main/assets/models/`):**
  * `en-ru-uk.tzf.gz` (~32 MiB): English ASR model (punctuation, capitalization, streaming + second-pass refinement).
  * `ta-te-kn-ml.tzf.gz` (~37 MiB): Tamil ASR model (`தமிழ்` script output).
  * `tinylid.bin.gz` (~3.7 MiB): TinyLID spoken language identification (`en` vs `ta`).
  * `silero_vad.onnx.gz` (~1.9 MiB): Silero Voice Activity Detection (filters silence and background noise).
  * `tinypar.tpar.gz` (~700 KB): Automatic paragraph and line-break formatting for long dictations.
* **App Stack:**
  * **Rust (`libtinyasr.a`)** compiled via `cargo-ndk` (`arm64-v8a`, `x86_64`)
  * **C / JNI Bridge** (`app/src/main/cpp/tinyasr_jni.c`)
  * **Kotlin and Jetpack Compose** (Material 3 UI, Foreground Microphone Service, Floating Bubble Overlay, and Android `InputMethodService` Voice Keyboard)

---

## Supported Languages and Modes

| Mode | Behavior |
| :--- | :--- |
| **`AUTO` (Default)** | Buffers the first ~1.5s of speech, runs `tinylid` to detect **English** or **Tamil**, and streams the rest live with the matching model. |
| **`EN`** | Locked to English for instant streaming with zero detection delay. |
| **`TA`** | Locked to Tamil (`தமிழ்`) for instant streaming with zero detection delay. |

> **Note on Tanglish:** TinyASR processes one language per utterance (`en` or `ta`). It automatically switches between English and Tamil sentences in `AUTO` mode, but does not output mixed Romanized Tanglish within a single sentence.

---

## How to Use Kural on Android

1. **Install the APK** on an Android 8.0+ (`arm64-v8a`) device. *(If Google Play Protect prompts for an unknown developer, tap **More details -> Install anyway**.)*
2. Open **Kural** and wait a few seconds on first launch while the models unpack to app storage.
3. Complete the **3-step setup**:
   1. **Microphone Access:** Allow audio recording.
   2. **Floating Mic Bubble:** Allow "Display over other apps".
   3. **Voice Keyboard (Any App):** Enable **Kural Voice Keyboard** in Android's Input Method settings.
4. **Dictate Anywhere:**
   * **Voice Keyboard (Direct Typing):** In any app (WhatsApp, Gmail, Notes, Chrome), tap the keyboard switcher icon, choose **Kural Voice Keyboard**, tap **Tap to Speak**, and tap **Stop & Insert**.
   * **Floating Bubble:** Tap **Start Floating Bubble** in the app to keep a draggable mic pill on screen. Tap the `AUTO` / `EN` / `TA` chip to switch modes, tap **MIC** to dictate, and tap **STOP** to copy the refined text to your clipboard.
   * **Test Scratchpad:** Dictate directly inside the main app to test English and Tamil offline.

---

## How to Add Another Language

TinyASR supports 75 languages. You can add any supported language (for example, Hindi `hi`, Malayalam `ml`, Telugu `te`, Kannada `kn`, Spanish `es`, or French `fr`) in four steps:

1. **Download the language pack:**
   Get the `.tzf.gz` model file for your language from [`TelegramMessenger/TinyASR/models`](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models) and place it in:
   ```text
   app/src/main/assets/models/
   ```
   *(Note: Some packs already bundle multiple languages, such as `ta-te-kn-ml.tzf.gz` for Tamil, Telugu, Kannada, and Malayalam, or `hi-mr-ur.tzf.gz` for Hindi, Marathi, and Urdu. If your target language is already in a bundled pack, you do not need a new `.tzf.gz` file.)*

2. **Load the model in `ModelManager.kt`:**
   In `app/src/main/java/com/kural/mobile/asr/ModelManager.kt`, add your `.tzf` filename constant, copy it from `assets/models/` in `ensureLoaded()`, and pass its path to `TinyAsrEngine`.

3. **Register the language code in `TinyAsrEngine.kt`:**
   In `app/src/main/java/com/kural/mobile/asr/TinyAsrEngine.kt`:
   * Add a new entry to `LanguageMode` (for example, `HINDI("Hindi", "HI")`).
   * Map the language code (`"hi"`, `"ml"`, etc.) to its loaded `nativeLoad(...)` model handle in `openNativeSession(lang)`.
   * Add the language code to the `tinylid` candidate string in `detectLanguage(pcm)` (for example, `"en,ta,hi"`) so `AUTO` mode detects it automatically.

4. **Rebuild the APK:**
   Run `gradle assembleDebug` or `gradle assembleRelease` using the steps below.

---

## How to Build the APK from Source

The repository already includes prebuilt `libtinyasr.a` static libraries (`arm64-v8a` and `x86_64`) and the English + Tamil model packs, so you can build the APK immediately.

### Prerequisites
* **JDK 17+**
* **Android SDK** (`compileSdk 35`, `NDK 29.0.14206865`, `CMake 3.22.1`)
* **Gradle 8.8**

### 1. Clone the Repository
```bash
git clone https://github.com/Barani1912/kural.git
cd kural
```

### 2. Configure Android SDK Path
Create `local.properties` in the project root:
```properties
sdk.dir=/path/to/your/android-sdk
```

### 3. Build a Debug APK (Quickest)
```bash
gradle assembleDebug
```
The APK will be generated at:
```text
app/build/outputs/apk/debug/app-debug.apk
```

### 4. Build a Signed Release APK (Recommended for Phone Install)
Generate a signing keystore once inside `app/`:
```bash
keytool -genkeypair -v -keystore app/kural-release.jks \
  -alias kural -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass kural123 -keypass kural123 \
  -dname "CN=Kural, OU=Mobile, O=Kural, L=Unknown, S=Unknown, C=US"
```
Then build the signed release APK:
```bash
gradle assembleRelease
```
The signed APK will be generated at:
```text
app/build/outputs/apk/release/app-release.apk
```

### (Optional) Rebuilding `libtinyasr.a` from Rust Source
If you want to recompile the native Rust libraries yourself:
```bash
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk
git clone --depth=1 https://github.com/dkaraush/tinyasr.git
cd tinyasr
ANDROID_NDK_HOME=/path/to/android-sdk/ndk/29.0.14206865 \
  cargo ndk -t arm64-v8a -t x86_64 --platform 26 build --release --features c-api
```
Copy `target/aarch64-linux-android/release/libtinyasr.a` and `target/x86_64-linux-android/release/libtinyasr.a` into `app/src/main/jniLibs/arm64-v8a/` and `app/src/main/jniLibs/x86_64/`.
