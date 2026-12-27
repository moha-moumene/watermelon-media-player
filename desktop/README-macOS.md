# 🍉 Watermelon Media Player for macOS (v1 preview)

Compose Multiplatform Desktop port of the Android app (same look, same "Classic Slice" theme).
It lives in this `desktop/` folder as its own Gradle project, so the Android app is untouched.

## What works
- Music from folders you choose (default `~/Music`): Songs list with search, Folders (play a folder as an album), Favourites ❤️, play next, shuffle, repeat, seek, volume.
- Formats: mp3, m4a/aac, wav, aiff (via macOS's built-in media framework). flac/ogg/opus are listed but may not play (see below).
- Internet radio: search stations for your country (free radio-browser.info directory), play, save favourites.
- Wi-Fi sharing: a DLNA/UPnP media server (All songs / Favourites / Folders) so TVs, speakers and apps like VLC can browse and play your library while the app is open.

## What is not in v1
- Equalizer, bass boost, sleep timer, M3U playlists, casting *to* DLNA speakers, "Now playing" full screen.
- Background playback after quitting: closing the window quits the app (no menu-bar mode yet; no media keys).
- flac/ogg/opus playback is unverified (depends on what macOS's AVFoundation accepts through JavaFX).

## Build on your Mac
Needs a JDK 17 or newer (e.g. `brew install --cask temurin@17`, or https://adoptium.net).

```sh
cd watermelon-media-player/desktop
./gradlew run            # quick test, runs the app
./gradlew packageDmg     # builds build/compose/binaries/main/dmg/Watermelon-1.0.0.dmg
```
(If `./gradlew` says permission denied, run `sh gradlew run` instead.)
Build on the Mac you will use it on: the build picks the Apple-silicon or Intel audio libraries for the machine it runs on.

## Install and first open (Gatekeeper)
The app is not signed or notarized with an Apple Developer ID, so macOS blocks a double-click the first time.
1. Open the `.dmg` and drag **Watermelon** into **Applications**.
2. In Applications, **right-click (or Control-click) Watermelon → Open**, then click **Open** in the dialog.
   - If you only see "cannot be opened" with no Open button: go to **System Settings → Privacy & Security**, scroll down, click **Open Anyway** next to the Watermelon message, then confirm.
   - Or in Terminal: `xattr -dr com.apple.quarantine /Applications/Watermelon.app`
3. After that it opens normally. If macOS asks to access your Music folder or to allow incoming network connections (needed for Wi-Fi sharing), choose Allow.
