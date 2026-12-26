# Vocal MOE Remote

Vocal MOE Remote is a lightweight Android companion app for a
[**Vocal MOE**](https://github.com/11sm11/Vocal-MOE) server that is switched on and serving on your
network. It is designed for hands-free voice and quick chat from your phone. No model runs on the
phone: the phone talks to the Vocal MOE server over your local network.

## Features

- **Chat layout like Vocal MOE:** a conversation drawer with search, rename and delete, the
  transcript in the middle, and a composer at the bottom with the voice controls.
- **Download PDF:** each conversation's three-dot menu in the conversations drawer has
  **Download PDF**, next to Rename and Delete. It saves a formatted PDF of that conversation to the
  phone's **Downloads** folder.
- **Voice:** replies can be read aloud, and you can talk instead of typing.
  - Speech output through Android `TextToSpeech`: **SherpaTTS** (`org.woheller69.ttsengine`) by
    default, or Google Speech, **NeuVoice** when it is installed, the phone's System default, or
    another installed Android TTS engine, chosen in **Settings > Input/Output Audio**. **Test voice**
    speaks a short sample with the selected engine.
  - Speech input through the phone's `SpeechRecognizer`, **Whisper** (`org.woheller69.whisper`), or
    **VoxNexus**. The English VoxNexus model is not bundled: get it with **Download** or
    **Import .zip**. Once it is on the phone, VoxNexus recognition works offline.
  - **Listening floor** (default 5 s, 0 to 30 s) and **Silence after** (default 5 s, 1 to 15 s) in
    Settings > Input/Output Audio, for tap-to-talk, Call mode and Always Listening.
  - **Speak again:** every finished AI answer has a speaker icon next to Copy. Tap it to hear that
    answer read aloud, even when spoken replies are turned off.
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
- **Images and files:** the composer's **+** menu has **Image** (pick up to 8 photos), **Take a photo**,
  and **File** (a text file or a PDF). Image and Take a photo are available when the model loaded on
  the server can read images.
  - Images the Vocal MOE Windows app makes with local image generation (the model's `generate_image`
    tool, or `/imagine`) show inline in the conversation. Type `/imagine <description>` to have the PC
    draw an image, or `/edit <instructions>` to edit an attached photo, or otherwise the latest image
    made in the chat.
  - Each generated image is shown in a card with **Download**, which saves the full-resolution PNG to
    `Pictures/Vocal MOE`, and **Copy**, which copies it to the clipboard. If an image cannot be loaded,
    the box shows why and **Tap to retry**.
  - Images need Vocal MOE Windows beta 1.31 or later on the PC, or beta 1.32 or later when Vocal MOE
    Remote connects with the chat password.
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
- **Memories:** a **Memories** button sits below "Chatting as Name" in the chat drawer, and next to
  it in the Settings "Who's chatting?" card. It opens a simple edit-and-save dialog, like the system
  prompt, with the active chatter's own memories and **Household (family facts)**, common facts for
  everyone. The memories are kept on the Vocal MOE computer (`GET`/`PUT /api/memories`), so they
  follow each person across devices, and Vocal MOE uses them when chatting. If the Vocal MOE on the
  computer is an older version without memories, the dialog says to update Vocal MOE on the computer.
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
3. Enter the server address and the chat password or API key, and tap **Sign in**. With **Remember the key** checked, the app
   signs in by itself the next time it starts.
4. Type a message, or use the microphone or call button to talk.

The connection is plain HTTP on your local network, as Vocal MOE serves it, so use a network you trust.
The address is stored in the app's private preferences; the key is stored encrypted with an
AES-GCM key held by Android Keystore.

## Download

Download the latest APK, [`Vocal-MOE-Remote-v1.24.apk`](https://github.com/11sm11/Vocal-MOE-Remote/releases/download/v1.24/Vocal-MOE-Remote-v1.24.apk),
from the [Releases](../../releases) page ([v1.24](https://github.com/11sm11/Vocal-MOE-Remote/releases/tag/v1.24)) and open it on your phone. Android may ask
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
