<div align="center">

# NexusNav

**Talk to your Android phone. It sees your screen, acts accurately, and lets you take back touch control anytime.**

[![Android CI](https://github.com/mdasifiquba/NexusNav/actions/workflows/android.yml/badge.svg)](https://github.com/mdasifiquba/NexusNav/actions/workflows/android.yml)
[![Latest Release](https://img.shields.io/github/v/release/mdasifiquba/NexusNav?color=459DFF&label=Release)](https://github.com/mdasifiquba/NexusNav/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-14BD79.svg)](LICENSE)
[![Android 13+](https://img.shields.io/badge/Android-13%2B%20(minSdk%2033)-3DDC84.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.0-7F52FF.svg)](https://kotlinlang.org)

**[Download Latest APK](https://github.com/mdasifiquba/NexusNav/releases/latest)** · **[Report a Bug](https://github.com/mdasifiquba/NexusNav/issues/new?template=bug_report.yml)** · **[Request a Feature](https://github.com/mdasifiquba/NexusNav/issues/new?template=feature_request.yml)**

</div>

---

**NexusNav** is an open-source Android voice & screen assistant inspired by [fundotinc/joyride (v0.1.22)](https://github.com/fundotinc/joyride/releases/tag/v0.1.22), powered directly by the **Google Gemini Multimodal Live API (WebSocket)** using your own Gemini API key.

Speak naturally in **Hindi, English, or any supported language** while NexusNav sees your screen, reads exact interactive UI elements, opens apps, searches Google, scrolls, types, highlights items, and runs your saved routines.

---

## Visuals

| Welcome | API Key & Model Setup | Main Hub Orb | Quick Menu & Readiness | Active Listening Overlay |
| :---: | :---: | :---: | :---: | :---: |
| <img src="docs/screen-welcome.png" width="160" alt="Welcome Screen" /> | <img src="docs/screen-setup.png" width="160" alt="API Key & Model Setup" /> | <img src="docs/screen-home.png" width="160" alt="Main Hub Orb" /> | <img src="docs/screen-menu.png" width="160" alt="Quick Menu & Readiness" /> | <img src="docs/screen-overlay.png" width="160" alt="Active Listening Overlay" /> |

---

## Why NexusNav?

| Capability | How It Works |
| :--- | :--- |
| **Own Gemini API Key (Encrypted)** | Stored locally via `AndroidKeyStore` AES-256-GCM (`ApiKeyStore`). Never hardcoded or logged. |
| **Exact UI Element Targeting** | `UiTreeExtractor` reads visible interactive buttons, inputs, and file labels so `tap_element` and auto-scrolling `find_and_tap` hit the right target instead of guessing pixels. |
| **Direct App & Search Shortcuts** | `open_app(name)` and `google_search(query)` launch apps and web searches directly in one step. |
| **Real-Time Voice + Barge-In** | Streams 16 kHz PCM mic audio (`MODE_IN_COMMUNICATION` + AEC) over OkHttp WebSocket and plays 24 kHz low-latency PCM audio with instant `interrupted` queue flushing. |
| **Shared Human + AI Control** | `SafetyGuard` bumps a monotonic `generation` counter on every user touch (`TYPE_TOUCH_INTERACTION_START`), window change, or rotation—cancelling stale AI actions immediately. |
| **Saved Routines & Memory** | Create reusable multi-step workflows and personal preferences in **Saved Routines & Memory** (`RoutineStore`) and trigger them with one tap or by voice. |
| **Non-Touchable Overlays** | Animated cursor with tap pulse ring, temporary ink highlights (`draw_annotation`), and a frosted top **Listening** pill with a live 5-bar `VoiceWaveformView`. |
| **Quick Launchers** | **Quick Settings Tile** (`StartTile`) + **1×1 Home Screen Widget** (`StartWidget`) for one-tap start/stop. |

---

## Step-by-Step Installation & Setup

### 1. Download & Install the APK
1. Open the **[Latest Release](https://github.com/mdasifiquba/NexusNav/releases/latest)** page and download `nexusnav-v1.2.2-debug.apk`.
2. Tap the APK on your Android 13+ device and allow **Install unknown apps** if prompted.

### 2. Get a Free Gemini API Key
1. Go to [Google AI Studio](https://aistudio.google.com/apikey) and sign in with your Google account.
2. Click **Create API key** and copy your key.

### 3. First-Time Onboarding
1. Launch **NexusNav** and tap **Next** on the Welcome screen.
2. Paste your **Gemini API Key**, pick a Gemini Live model (default `gemini-2.5-flash-native-audio-preview-12-2025`), and tap **Save & Continue**.
3. On **Controls & Permissions**:
   - Tap **Enable** beside **NexusNav Controls (Accessibility)** and turn on **Use NexusNav Controls**.
   - > **Android 13/14/15 Tips:**
     > - If Android shows *"Restricted setting"*, open **Settings → Apps → NexusNav → ⋮ (top-right) → Allow restricted settings**, then return to Accessibility and turn on **NexusNav Controls**.
     > - If Android shows *"Cannot complete action during call"*, end any active phone/voice call first before toggling **NexusNav Controls**.
   - Tap **Allow** for **Microphone** and **Notifications**.
4. Tap the glowing **Start** orb, accept **Screen Sharing (`MediaProjection`)**, and start speaking!

### 4. Quick Settings Tile & Widget (Optional)
- Tap **•••** on the Home screen and choose **Add to Quick Settings** or **Add Widget to Home**.
- Stop a session anytime via the notification **Stop** button, the active Quick Settings tile, locking your screen, or asking NexusNav to end the session.

---

## Architecture

```
app/src/main/kotlin/com/example/mycompose/mouse/
├── ui/
│   ├── MainActivity.kt       # Welcome, API key setup, checklist, Home orb
│   ├── Settings.kt           # API key, model ID, language, prompt, timeout
│   ├── Routines.kt           # Saved Routines & Personal Memory UI
│   ├── StartTile.kt          # Quick Settings TileService
│   └── StartWidget.kt        # 1x1 AppWidgetProvider
├── auth/
│   ├── ApiKeyStore.kt        # AndroidKeyStore AES-256-GCM key & config storage
│   └── RoutineStore.kt       # Local workflows & memory preferences
├── live/
│   ├── GeminiLiveProtocol.kt # setup, realtimeInput, toolResponse & validation
│   └── GeminiLiveClient.kt   # OkHttp WebSocket BidiGenerateContent client
├── capture/
│   ├── ScreenCapturer.kt     # MediaProjection + VirtualDisplay + smart diff JPEG
│   ├── AudioStreamer.kt      # 16 kHz PCM capture + hardware AEC
│   ├── AudioPlayer.kt        # 24 kHz low-latency PCM playback + barge-in flush
│   └── LiveSessionService.kt # ForegroundService (mediaProjection|microphone)
└── accessibility/
    ├── ControlAccessibilityService.kt
    ├── UiTreeExtractor.kt    # Indexed interactive UI nodes & screen text
    ├── WindowTracker.kt      # Focused window & password/system policy guard
    ├── SafetyGuard.kt        # Monotonic generation guard & coordinate mapper
    ├── GestureExecutor.kt    # open_app, google_search, find_and_tap, tap, swipe, type
    └── OverlayManager.kt     # Cursor, tap pulse, ink annotations, Listening pill
```

---

## Build & Run Tests

Requirements: **JDK 17+**, **Android SDK 36** (`minSdk 33`, `targetSdk 35`).

```sh
# Run JVM unit tests (SafetyGuard, GeminiLiveProtocol, RoutineStore)
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug
```

---

## Contributing & License

- Contributions are welcome—see [CONTRIBUTING.md](CONTRIBUTING.md) and [SECURITY.md](SECURITY.md).
- Licensed under the **[MIT License](LICENSE)**. If you find NexusNav useful, consider starring the repository!
