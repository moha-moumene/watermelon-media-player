# 🍉 Watermelon Media Player

**It is a media player as free as you want Palestine to be.** 🇵🇸

A light, ad-free Android music and internet-radio player (Kotlin, Jetpack Compose, Media3 ExoPlayer).

## Features
- Local music: songs, folders (play a folder as an album), M3U playlists, ❤️ favourites, equalizer + bass boost, shuffle/repeat, sleep timer
- 📻 Internet radio (radio-browser.info): pick favourite countries (France, North Africa, Western Europe, USA and more), favourite stations, several bitrates per station (lighter one by default)
- 🔊 Manual volume boost (+3/+6/+9 dB, remembered per station) for quiet streams
- Lock-screen and notification-shade controls, background playback, remembers your last song, queue, position and station
- Gapless playback; other apps and GPS voice never pause or lower your music (optional)
- DLNA: cast to TVs/speakers, and share the library, favourite radio and a live "Now playing" stream as the media server **"Watermelon station"**
- Three looks: Classic Slice+, Juicy dark, Car mode

## Install
Download the APK from the [Releases](../../releases) page, open it on the phone and allow "install unknown apps".
(Debug-signed build, Android 8.0+.)

## Build
JDK 17 and Android SDK 34, then `./gradlew assembleDebug`. APK: `app/build/outputs/apk/debug/`.
Create `local.properties` with `sdk.dir=/path/to/Android/sdk` if Android Studio did not.
