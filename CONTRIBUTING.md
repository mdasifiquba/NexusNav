# Contributing to NexusNav

Thank you for helping improve **NexusNav**! Contributions, bug reports, UI refinements, and new device tools are welcome.

## Development Setup
1. Clone the repository:
   ```sh
   git clone https://github.com/mdasifiquba/NexusNav.git
   ```
2. Open in **Android Studio** or **AndroidIDE** (JDK 17+, Android SDK 36, minSdk 33, targetSdk 35).
3. Run the JVM unit tests before submitting changes:
   ```sh
   ./gradlew testDebugUnitTest
   ```
4. Build a debug APK locally:
   ```sh
   ./gradlew assembleDebug
   ```

## Pull Request Guidelines
- Keep functions focused and well-structured.
- Never hardcode or log API keys, credentials, or user data.
- Add or update unit tests in `app/src/test/kotlin/` for protocol, safety-guard, or storage changes.
- Respect Android Accessibility safety boundaries (never bypass password-field or touch-interruption guards).
