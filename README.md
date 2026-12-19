# Moodwave

Moodwave is an offline Android music player with a Spotify-style dark interface and a smart daily mix.

## Features

- **Spotify-style UI**: Home, Search, Your Library, a mini player and a full now-playing screen.
- **Playback settings inside the player**: tap the tune button on the now-playing screen to open:
  - Speed slider (0.50x to 1.50x)
  - Pitch slider (-6 to +6 semitones) that changes pitch without changing speed
  - 5-band equalizer (-12 dB to +12 dB) with presets
  - Bass boost and virtualizer
- **Smart Daily Mix** (`Daily Mix 1`):
  - Learns from **skips**, **completed songs**, **temporary likes** and **dislikes**.
  - Skip strength follows how far you listened: skipping right away is a strong negative signal, skipping near the end is a weak one. Skipping also lowers the whole artist, so a few bad songs do not keep dragging similar songs into the mix.
  - A **dislike** belongs to the mood you were in: it is strong in that mood and only a small nudge in other moods, so a song you did not want today can still fit tomorrow. Dislikes fade slowly over weeks.
  - A **heart** adds a song to **Liked** (your favorites) for good and gives a strong positive signal.
  - A **like** lasts **7 days** and gives a strong positive signal. Like and dislike are one button in the player: none → like → dislike → none, so both are never active at once. They are smart-mix signals: they show in the player only while the smart mix is playing, not when you play from your library.
  - **Multi-tags per song**: a song has several tags at once, for example **Balanced + Rap** or **Balanced + Pop**. Genre tags come from the song's genre field (`Rap; Pop` gives both), the mood is added automatically, and you can add your own tags in the player settings (tune button → Tags, for example `Rap, Pop`). The mix counts every tag in your taste, caps each tag, picks songs that share the seed's tags, and explains picks like "Because you listen to Rap".
  - **Live updates**: a dislike rebuilds the whole mix at once and swaps the coming songs right away while the current song keeps playing.
  - **Built around a song**: swiping left in the player shows the queue (the smart mix while it is playing), and swiping left again shows similar songs; in the smart mix, picking one rebuilds the whole mix around that song.
  - The Library lists songs with the newest added first, with **All songs** and **Liked** filters. **Liked** shows the songs you hearted in the player.
  - **Time-of-day taste**: what you enjoy at this hour (night, morning, day, evening) shapes the mix for that time.
  - Analyzes each song on the device (tempo, energy, brightness, major/minor mode, loudness) over **60 seconds** and **three sections** (start, middle, end), and estimates a mood from **Sad** to **Energetic**. The middle section counts most, so quiet intros do not distort the result.
  - Gives **similar songs** ("More like this") in the now-playing screen (swipe left twice) and when searching by mood. Mood-local dislikes and your manual mood fixes are honored there too.
  - Does **not** fill the mix with one artist: at most 2 songs per artist, 2 per album, the same artist may not repeat within 3 songs, no back-to-back artist or album, a per-tag cap (every tag of a song counts) and no more than 2 songs in a row from one mood group.
  - Builds an energy arc: familiar songs first, small discoveries in the middle, calmer winding down at the end.
  - Extends itself automatically at the end of the queue, and you can tap **Add 10 songs** on the Home tab.
- **Playback notification**: a media notification with play/pause, previous, next and album art appears while a song plays, and playback continues in the background. If notification permission is denied on Android 13+, music still plays without the notification.
- **Mood search**: type "sad", "happy", "غمگین", "شاد", "آرام" and more, or pick a mood card.
- **Private and offline**: all analysis and storage stay on the phone. No account, no internet, no upload.

## Build

Requirements: JDK 17+ and the Android SDK (`compileSdk 37`, `minSdk 26`).

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

The release build uses `keystore.properties` in the project root when it exists:

```properties
storeFile=moodwave-release.jks
storePassword=...
keyAlias=moodwave
keyPassword=...
```

Without that file the release build is signed with the debug key.

## Install

Download the APK from the GitHub Releases page, or build it and run:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

On first start, allow music access so Moodwave can read the songs on the phone.

## How it works

| Part | File |
| --- | --- |
| Audio analysis (FFT, tempo, chroma, mood) | `audio/AudioFeatureExtractor.kt`, `audio/PcmDecoder.kt` |
| Background analyzer | `audio/AudioAnalyzer.kt` |
| Smart playlist engine | `smart/SmartPlaylistEngine.kt` |
| Listening signals and storage | `playback/PlaybackManager.kt`, `data/AppRepository.kt` |
| Equalizer, bass boost, virtualizer | `playback/AudioEffectsController.kt` |
| UI (Compose, Material 3) | `ui/` |

## Notes

- Mood and valence values are estimates from sound and metadata, not ground truth.
- Audio effects use the phone's built-in audio effects; some phones support only some of them.
