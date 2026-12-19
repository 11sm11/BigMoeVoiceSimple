# BigMoe Voice Simple

A lightweight Android voice and chat client for a **BigMo** (BigMoeOnEdge) server running on
another computer on your network, for example BigMo on a home PC. No model runs on the phone:
the phone talks to the server over your local network.

## Features

- **Chat layout like Vocal MOE:** a conversation drawer with search, rename and delete, the
  transcript in the middle, and a composer at the bottom with the voice controls.
- **Voice:** replies can be read aloud, and you can talk instead of typing.
  - Speech output through Android `TextToSpeech`: **SherpaTTS** (`org.woheller69.ttsengine`) by
    default, or Google Speech, chosen in **Settings > Input/Output Audio**.
  - Speech input through the phone's `SpeechRecognizer`, or **Whisper** (`org.woheller69.whisper`).
  - **Stream voice output** (on by default) reads each sentence while the reply is still being written.
  - **Use Bluetooth headset mic** (on by default) listens through a connected headset's microphone.
  - **Call mode:** hands-free voice turns; a few silent turns in a row end the call.
- **System prompt and saved personalities:** tap the **ⓘ** button in the chat's top bar to edit the
  system prompt for the open conversation or a new chat. Leave it empty for none.
  - **Save preset** stores the current prompt under a name; saving under an existing name overwrites it.
  - **Load** (or tap a preset's name) switches to that personality right away.
  - The delete button removes a saved preset.
  - Presets and the active prompt are kept on the phone and survive app restarts; new chats start
    with the active prompt.
- **Settings:** the BigMo server you are signed in to (with **Sign out**) and **Input/Output Audio**.
- **New launcher icon:** a robot with speech bubbles.

## Requirements

- Android 8.0 (API 26) or newer.
- A BigMo (BigMoeOnEdge) server running on a computer on the same network, with
  **Serve on the network** turned on.
- Optional: the SherpaTTS app for offline speech output, and the Whisper app for offline speech input.

## Setup

1. On the computer running BigMo, turn on **Serve on the network**. It shows the computer's
   address(es), like `http://<computer-address>:<port>`, and the key.
2. Install the APK (see below) and open **BigMoe Voice Simple**.
3. Enter the server address and key, and tap **Sign in**. With **Remember the key** checked, the app
   signs in by itself the next time it starts.
4. Type a message, or use the microphone or call button to talk.

The connection is plain HTTP on your local network, as BigMo serves it, so use a network you trust.
The address is stored in the app's private preferences; the key is stored encrypted with an
AES-GCM key held by Android Keystore.

## Download

Download the APK from the [Releases](../../releases) page and open it on your phone. Android may ask
you to allow installs from the app you downloaded it with.

## Build from source

- JDK 17, Android SDK with platform 36 and build tools 35.
- The Gradle wrapper is included.

```sh
./gradlew testDebugUnitTest   # JVM unit tests
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

The GitHub Actions workflow `.github/workflows/build-apk.yml` builds the debug APK as well.

## Project details

- Kotlin and Jetpack Compose (Material 3).
- Talks to BigMo's server API (`bmoe-server`): sign-in checks the key with `GET /api/info`,
  conversations live on the server (`/api/conversations`), and replies stream over
  `GET /api/events`. The key is sent as `Authorization: Bearer <key>`.
- Package: `com.atlas.bigmoe`.

## Licenses

The chat and voice code is ported from BigMoeOnEdge / DarkProof Intelligence (Apache License 2.0).
The bundled fonts (Onest, JetBrains Mono, Doto) are under the SIL Open Font License: `app/licenses/`.
