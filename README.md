# Vocal MOE Remote

Vocal MOE Remote is a lightweight Android companion app for a
[**Vocal MOE**](https://github.com/11sm11/Vocal-MOE) server that is switched on and serving on your
network. It is designed for hands-free voice and quick chat from your phone. No model runs on the
phone: the phone talks to the Vocal MOE server over your local network.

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
- **Settings:** the Vocal MOE server you are signed in to (with **Sign out**) and **Input/Output Audio**.
- **Always Listening:** say a wake word (default "hey atlas, atlas") to start talking hands-free, also
  from an earbud or headset button. It runs in a microphone foreground service with a notification
  that has Always Listening ON/OFF and Exit, and keeps listening for a short follow-up window after
  a reply.
  - A ready-to-talk chime plays when it is your turn, including on Bluetooth headsets, and the
    Bluetooth mic is released while a reply is spoken.
  - The app can speak a wake response when it hears the wake word; the response is configurable in
    Settings. Ready dings play over media audio.
  - Settings has an **Always Listening** section: on/off, wake words, earbud trigger, follow-up
    window, sensitivity and the wake response.
- **Who's chatting?:** pick a person, or type a new name, from the chat top bar, the conversations
  drawer or Settings, the same way as in Vocal MOE.
  - New chats for that person are titled "Name · …" and the assistant is told who is chatting, so
    each person's chats stay separate and show under the same person in Vocal MOE.
  - Switching person opens that person's last chat, or a new one, across text, voice,
    Always Listening and Call mode.
  - The conversations drawer can show **Mine** or **All**, and the chosen person is remembered
    across app restarts.
- **New launcher icon:** a robot with speech bubbles.

## Requirements

- Android 8.0 (API 26) or newer.
- A [Vocal MOE](https://github.com/11sm11/Vocal-MOE) server that is switched on, on a computer
  on the same network, with **Serve on the network** turned on.
- Optional: the SherpaTTS app for offline speech output, and the Whisper app for offline speech input.

## Setup

1. On the computer running Vocal MOE, turn on **Serve on the network**. It shows the computer's
   address(es), like `http://<computer-address>:<port>`, and the key.
2. Install the APK (see below) and open **Vocal MOE Remote**.
3. Enter the server address and key, and tap **Sign in**. With **Remember the key** checked, the app
   signs in by itself the next time it starts.
4. Type a message, or use the microphone or call button to talk.

The connection is plain HTTP on your local network, as Vocal MOE serves it, so use a network you trust.
The address is stored in the app's private preferences; the key is stored encrypted with an
AES-GCM key held by Android Keystore.

## Download

Download the latest APK, [`Vocal-MOE-Remote-v1.12.apk`](https://github.com/11sm11/Vocal-MOE-Remote/releases/download/v1.12/Vocal-MOE-Remote-v1.12.apk),
from the [Releases](../../releases) page ([v1.12](https://github.com/11sm11/Vocal-MOE-Remote/releases/tag/v1.12)) and open it on your phone. Android may ask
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
- Talks to Vocal MOE's server API (`bmoe-server`): sign-in checks the key with `GET /api/info`,
  conversations live on the server (`/api/conversations`), and replies stream over
  `GET /api/events`. The key is sent as `Authorization: Bearer <key>`.
- Package: `com.atlas.bigmoe`.

## Licenses

The chat and voice code is ported from BigMoeOnEdge / DarkProof Intelligence (Apache License 2.0).
The bundled fonts (Onest, JetBrains Mono, Doto) are under the SIL Open Font License: `app/licenses/`.
