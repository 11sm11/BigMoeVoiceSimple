# BigMoe Voice (Android)

A small native Android voice client for a BigMoeOnEdge server running on the same phone.

## What it uses
- Android `SpeechRecognizer` for speech-to-text.
- Android `TextToSpeech` using the system's selected/default engine (set Sherpa as the preferred engine on your phone).
- Native HTTP requests to BigMoe's OpenAI-compatible `/v1/chat/completions` endpoint.
- A configurable API key and optional model ID.
- A short conversation history and an Atlas-style system instruction.

## Build the APK with GitHub (no Android Studio required)

1. On your computer, sign in to GitHub or create a free account at <https://github.com>.
2. Create a new repository. A name such as `AtlasBigMoeAndroid` is fine. For easiest setup, choose **Public**; if you choose **Private**, GitHub Actions must be enabled for the repository.
3. Download and extract this project ZIP on your computer.
4. Open the new repository on GitHub and choose **Add file → Upload files**.
5. Upload the *contents* of the extracted `AtlasBigMoeAndroid` folder, including the hidden `.github` folder. The `.github/workflows/build-apk.yml` file is important. Make sure `app`, `build.gradle`, `settings.gradle`, `gradle.properties`, and `.github` appear at the repository's top level—not inside an extra nested folder.
6. Commit the upload to the `main` branch.
7. Open the repository's **Actions** tab. Select **Build Atlas Android APK** on the left, then choose **Run workflow** → **Run workflow**. (A push to `main` also starts a build automatically.)
8. When the run finishes with a green check, open that run, scroll to **Artifacts**, and download `AtlasBigMoe-debug-apk`.
9. Extract the downloaded artifact ZIP. It contains `app-debug.apk`. Move that APK to your Android phone and install it. Android may ask you to allow installs from the app you used to open the APK.

The workflow builds a debug APK for testing. It is not a Play Store release. GitHub retains the downloadable artifact for 14 days.

## BigMoe setup on the phone
1. Open BigMoeOnEdge.
2. Open Settings → Serve on the network and turn it ON.
3. Copy the persistent API key shown there.
4. In BigMoe Voice, use `http://127.0.0.1:8765/v1` as the server base URL.
5. Paste the key and tap **Test connection**.

The app connects to loopback on the same phone. Turning on BigMoe's network serving makes its persistent key available; this app does not need to connect from another device. Network serving can expose the server to your LAN, so use a trusted network and keep the API key private.

## Voice notes
- Android's speech recognizer may use the installed system speech service. Availability and offline behavior depend on the recognition provider configured on the phone.
- Speech output uses Android's default TextToSpeech engine. Set Sherpa as Preferred engine in Android Settings → Text-to-speech output before launching this app.

## Project details
- Android Gradle Plugin 8.7.3, Gradle 8.9, Java 17.
- Compile/target SDK 35; minimum Android SDK 26.
- GitHub Actions workflow: `.github/workflows/build-apk.yml`.


## Version 1.1 changes
- Applies Android system-bar and keyboard insets so the composer and controls stay clear of system navigation.
- Preserves the current connection fields, draft, settings visibility, and chat history across screen rotation.
- Adds an opt-in "Save connection details on this phone" checkbox and Save settings button.
- Stores the API key encrypted with an AES-GCM key held by Android Keystore; URL and model are stored in private app preferences.
- Unchecking the save option and pressing Save settings clears saved connection details.

The app has not been device-tested as part of this source update. Build with the included GitHub Actions workflow and test on the target phone.
