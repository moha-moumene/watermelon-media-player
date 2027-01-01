# 🍉 Watermelon Media Player

**It is a media player as free as you want Palestine to be.** 🇵🇸

A light, ad-free Android music player with **internet radio** that **turns your phone into a LAN media station**.
Built with Kotlin, Jetpack Compose and Media3 ExoPlayer. No accounts, no tracking, no ads.

## ✨ What makes it different

### 📻 Internet radio, built in
- Thousands of stations from the community directory [radio-browser.info](https://www.radio-browser.info/)
- **Favourite countries**: pick any countries, or quick-add groups (France, North Africa, Western Europe, USA, Americas)
- **Favourite stations** (♥) in one tap
- **Bitrate choice**: stations with several streams get one chip per bitrate. A lighter stream is the default to save data and battery; switch up any time (remembered per station)
- 🔊 **Manual volume boost** (+3 / +6 / +9 dB, remembered per station) for stations that are too quiet. Never automatic

### 📡 Your phone as a LAN media station (DLNA / UPnP)
Turn on **Share** in Settings and the phone appears on your Wi-Fi as the media server **"Watermelon station"**, visible to TVs, speakers, VLC, Kodi, BubbleUPnP and other DLNA clients. It serves:
- your **whole music library**, favourites and folders
- your **favourite radio stations** (relayed by the phone, so even HTTPS streams work on simple renderers)
- a **live "Now playing" feed**: one continuous AAC stream of whatever the phone is playing right now (songs or radio), switching automatically at each track or station change, like your own radio station

You can also **cast** to a TV or DLNA speaker (📡): play on the phone, the renderer, or both.

### 🚗 Android Auto
The car screen has the same four tabs as the phone app: **Songs, Folders, Lists** (with ❤️ favourite songs and your playlists) and **Radio** (❤️ favourite stations and your favourite countries), with play/pause/next/previous. The player screen also offers buttons for **shuffle, repeat, volume boost and stop**. While playing over Android Auto the app holds audio focus so the car opens its audio channel, yet it still ignores pause/duck requests so GPS voice never lowers the music. When Android Auto disconnects, playback **pauses automatically** instead of suddenly playing on the phone speaker. Because the app is not from the Play Store, enable it in Android Auto: open Android Auto settings, tap the **Version** line 10 times to unlock Developer settings, then turn on **Unknown sources**. Android Auto limits what a media app can show: a few tabs, lists and a handful of buttons, no free-form settings screen.

### 🆕 New in 1.2
- **Select several songs** (long-press), *Select all*, *Add all to playlist*, delete several at once
- **Playlist editor**: full titles, ☰ drag handle to reorder, ⋮ menu for move to top / bottom
- **Backup & restore** as one JSON file (playlists, favourites and their order, stars, radio favourites, settings); also reads plain .m3u. **Relink** finds moved songs by artist, title and duration
- **Landscape layout** (side rail, two-column lists, two-column player) and a *Portrait only / Auto-rotate* setting
- Search matches every word in title, artist or album, so "A feat. B" shows up when you search B

### 🎵 A complete player
- Local library, **folders played as albums**, M3U playlists (create, reorder, import, export), ❤️ favourites
- Equalizer with presets and bass boost, shuffle/repeat, sleep timer
- **Lock-screen and notification-shade controls** (play/pause/next/previous/stop), also for radio
- **Remembers where you were**: last song, queue, position, station, countries and settings (restored paused)
- Gapless playback; optional "keep music at full volume" so other apps and GPS voice never pause or lower your music
- **Damaged-song detection**: finds empty or unfinished mp3 files (for example half-finished downloads), flags them with ⚠️, skips them automatically, and lists them in Settings so you can remove them or re-download
- Light on battery and memory
- **Three looks**: Classic Slice+, Juicy dark, Car mode (big controls)

## 📥 Install
Download the APK from [Releases](../../releases), open it on the phone and allow "install unknown apps". Android 8.0+. The build is debug-signed.

## 🧪 Honest status
Tested on an Android emulator and used as a daily build, but some things are **experimental** because they need real hardware and networks: casting to real TVs/speakers, discovery of "Watermelon station" by other devices (depends on your router allowing multicast), the live "Now playing" stream across long sessions (expect a few seconds of delay and short gaps at track changes), and some radio streams through the relay. Please open an issue if something misbehaves.

## 🔧 Build
JDK 17 and Android SDK 34, then `./gradlew assembleDebug` (APK in `app/build/outputs/apk/debug/`). Create `local.properties` with `sdk.dir=/path/to/Android/sdk` if Android Studio did not.

## 📄 License
GPL-3.0, see [LICENSE](LICENSE). Free software: use it, study it, share it, improve it.
