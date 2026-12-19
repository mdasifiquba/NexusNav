# NexusNav — Gemini Live Android Voice & Screen Assistant

An open-source Android assistant (minSdk 33 / Android 13+, targetSdk 35) inspired by [fundotinc/joyride (v0.1.22)](https://github.com/fundotinc/joyride/releases/tag/v0.1.22), powered by the **Google Gemini Multimodal Live API (WebSocket)** using your own Gemini API key.

Speak naturally in Hindi, English, or any supported language while **NexusNav** sees your screen, reads exact UI elements, launches apps, searches Google, taps, scrolls, types, draws helpful highlights, and pauses immediately whenever you touch your phone.

---

## Visuals

| Welcome | API Key & Model Setup | Main Hub Orb | Quick Menu & Readiness | Active Listening Overlay |
| :---: | :---: | :---: | :---: | :---: |
| <img src="docs/screen-welcome.png" width="160" alt="Welcome Screen" /> | <img src="docs/screen-setup.png" width="160" alt="API Key & Model Setup" /> | <img src="docs/screen-home.png" width="160" alt="Main Hub Orb" /> | <img src="docs/screen-menu.png" width="160" alt="Quick Menu & Readiness" /> | <img src="docs/screen-overlay.png" width="160" alt="Active Listening Overlay" /> |

---

## Key Features

- **User-Supplied Gemini API Key (Encrypted)**: Stored locally using `AndroidKeyStore` AES-256-GCM (`ApiKeyStore`). Never hardcoded or logged.
- **Accurate UI Element & App Control (`UiTreeExtractor` + `GestureExecutor`)**:
  - `get_screen_elements`, `tap_element(index)` & `find_and_tap(text)` (with auto-scroll): Extracts exact bounding boxes and labels of visible interactive UI nodes so NexusNav taps the right button or file instead of guessing blind coordinates.
  - `read_screen_text()`: Reads full visible screen text for accurate summarization and translation.
  - `open_app(name)` & `google_search(query)`: Directly launches installed apps and opens Google searches reliably.
  - Focus-aware `type_text(..., submit=true, element_index=...)` with `ACTION_IME_ENTER` fallback.
- **Saved Routines & Personal Memory (`RoutineStore`)**:
  - Save custom multi-step workflows and personal preferences right inside NexusNav—tap **Run** or trigger them by voice anytime.
- **Low-Latency Bidirectional Streaming**:
  - Upstream: `16 kHz` mono PCM mic audio (`VOICE_COMMUNICATION` + `MODE_IN_COMMUNICATION` hardware AEC/AGC/NS, 20 ms chunks via `realtimeInput.audio`) and backpressure-guarded `900px` JPEG screen frames (`realtimeInput.video`).
  - Downstream: `24 kHz` mono PCM audio playback (`USAGE_VOICE_COMMUNICATION`) with instant barge-in queue flush on `serverContent.interrupted`.
- **Shared Human + AI Control (`SafetyGuard`)**:
  - A monotonic `generation` counter increments on user touch (`TYPE_TOUCH_INTERACTION_START`), window/app focus changes, and screen rotation/resize—cancelling stale AI actions immediately so you always stay in control.
  - Password and sensitive input fields are blocked.
- **Non-Touchable Accessibility Overlays**:
  - Animated cursor pointer with tap pulse ring (`OverlayManager`).
  - Frosted top **Listening** pill with a live 5-bar animated waveform (`VoiceWaveformView`) and streaming captions.
  - Temporary visual ink annotations (`draw_annotation`, `clear_annotations`).
- **Quick Launchers**:
  - **Quick Settings Tile** (`StartTile`): Shows **Active** while running; tap to stop immediately.
  - **1×1 Home Screen Widget** (`StartWidget`): One-tap session launch/stop.

---

## Step-by-Step Installation & Setup

### 1. Download & Install the APK
1. Go to the **[Releases](../../releases/latest)** page and download the latest `nexusnav-v*-debug.apk`.
2. Open the APK on your Android 13+ phone and allow **Install unknown apps** if prompted.

### 2. Get a Gemini API Key
1. Visit [Google AI Studio](https://aistudio.google.com/apikey) and sign in with your Google account.
2. Click **Create API key** and copy the key (`AIza...`).

### 3. First-Time Onboarding
1. Open **NexusNav** and tap **Next** on the Welcome screen.
2. Paste your **Gemini API Key**, choose a Live model (default `gemini-2.5-flash-native-audio-preview-12-2025`), and tap **Save & Continue**.
3. On the **Controls & Permissions** checklist:
   - Tap **Enable** next to **NexusNav Controls (Accessibility)** and turn on **Use NexusNav Controls**.
   - > **Android 13/14/15 Notes:**
     > - If Android shows *"Restricted setting"*, open **Settings → Apps → NexusNav → ⋮ (top-right) → Allow restricted settings**, then return to Accessibility and enable **NexusNav Controls**.
     > - If Android shows *"Cannot complete action during call"*, end any active voice/phone call first before toggling **NexusNav Controls** in Accessibility.
   - Tap **Allow** for **Microphone** and **Notifications**.
4. On the Home screen, tap the glowing **Start** orb, accept the **Screen Sharing (`MediaProjection`)** prompt, and start talking!

### 4. Quick Settings Tile & Widget (Optional)
- Open the **•••** menu on the Home screen and choose **Add to Quick Settings** or **Add Widget to Home**.
- To stop a session anytime: tap the notification **Stop** button, tap the active Quick Settings tile, lock your screen, or ask NexusNav to end the session.

---

## Architecture

```
app/src/main/kotlin/com/example/mycompose/mouse/
├── ui/
│   ├── MainActivity.kt       # Welcome, API key setup, checklist, Home orb
│   ├── Settings.kt           # API key, model ID, language, prompt, timeout
│   ├── StartTile.kt          # Quick Settings TileService
│   └── StartWidget.kt        # 1x1 AppWidgetProvider
├── auth/
│   └── ApiKeyStore.kt        # AndroidKeyStore AES-256-GCM key & config storage
├── live/
│   ├── GeminiLiveProtocol.kt # setup, realtimeInput, toolResponse & validation
│   └── GeminiLiveClient.kt   # OkHttp WebSocket BidiGenerateContent client
├── capture/
│   ├── ScreenCapturer.kt     # MediaProjection + VirtualDisplay + diff-throttled JPEG
│   ├── AudioStreamer.kt      # 16 kHz PCM capture + AEC/AGC/NS
│   ├── AudioPlayer.kt        # 24 kHz PCM playback + barge-in flush
│   └── LiveSessionService.kt # ForegroundService (mediaProjection|microphone)
└── accessibility/
    ├── ControlAccessibilityService.kt
    ├── UiTreeExtractor.kt    # Indexed interactive UI node extraction
    ├── WindowTracker.kt      # Focused window & password/system policy guard
    ├── SafetyGuard.kt        # Monotonic generation guard & coordinate mapper
    ├── GestureExecutor.kt    # tap_element, open_app, google_search, tap, swipe, type
    └── OverlayManager.kt     # Cursor, tap pulse, ink annotations, Listening pill
```

---

## Build & Run Tests

Requirements: **JDK 17+**, **Android SDK 36** (`minSdk 33`, `targetSdk 35`).

```sh
# Run JVM unit tests (SafetyGuard & GeminiLiveProtocol)
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug
```

Unit tests are located in:
- `app/src/test/kotlin/com/example/mycompose/mouse/SafetyGuardTest.kt`
- `app/src/test/kotlin/com/example/mycompose/mouse/GeminiLiveProtocolTest.kt`
