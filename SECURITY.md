# Security Policy

## API Key & Data Handling
- User-supplied Gemini API keys are encrypted at rest via `AndroidKeyStore` AES-256-GCM (`ApiKeyStore.kt`) and are never hardcoded or logged.
- Password and sensitive input fields are excluded by `WindowTracker.kt` and `GestureExecutor.kt`.
- Any physical screen touch (`TYPE_TOUCH_INTERACTION_START`), window change, or orientation change immediately invalidates pending AI gestures via `SafetyGuard.kt`.

## Reporting a Vulnerability
If you discover a security or privacy issue, please open a private security advisory on GitHub or report details responsibly without publishing live API keys or user data.
