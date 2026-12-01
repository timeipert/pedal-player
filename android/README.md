# Pedal Player for Android

Native Android version of the Pedal Player: a minimal setlist player for live performance, operated with a Bluetooth foot pedal that acts as a keyboard (for example the M-VAVE Chocolate in its keyboard modes). It has the same controls and behaviour as the web app in [`../web/`](../web/); the overview, the terms, the quick guide, the failure scenarios and the show checklist are in the [main README](../README.md).

- **Who it is for:** developers who build or change the app. Users read the main README.
- **State 2026-11-28:** version 0.8.0 (versionCode 10), minSdk 29 (Android 10), targetSdk 35. Tested in the Android emulator; not tested on a real phone with a real pedal.
- **Download:** the signed APK is attached to the [latest release](https://github.com/timeipert/pedal-player/releases/latest).
- **Authoritative files:** the Kotlin sources in [`app/src/main/java/app/pedalplayer/`](app/src/main/java/app/pedalplayer/) and this README.

## Code map

| File | Content |
|---|---|
| `PedalPlayerApp.kt` | Creates state, engine and input once per process; crash handler that restarts the player through `RestartActivity`. |
| `Lang.kt` | Language of the screen texts: `tr(english, german)`; "auto" follows the phone's language. |
| `AppState.kt` | Actions, default mapping of both layers, settings, layer logic, log, shared screen state; stores settings and mapping in SharedPreferences. |
| `PedalInput.kt` | Key events → actions; detection of pedals pressed together; layer lookup; learn mode; repeat filter. |
| `PlayerEngine.kt` | Playback with two decks, fades, all actions, setlist storage (`files/tracks/`, `files/setlist.json` and `.bak`), import of files and folders, backup and restore, watchdog. |
| `PlaybackService.kt` | Foreground service that keeps the process alive. |
| `RestartActivity.kt` | Helper in its own process (`:restart`) that starts the player again after a crash. |
| `MainActivity.kt` | Key forwarding, screen-on, pedal connect/disconnect detection, show mode and its restoration, file pickers. |
| `Preflight.kt` | The pre-show check (read-only system queries) and the list of audio outputs for the diagnostics. |
| `ui/PlayerScreen.kt` | The screen (Jetpack Compose): show layout (portrait and landscape) and setup layout with folded sections. |

## Design decisions (state 2026-11-28)

| Decision | Reason |
|---|---|
| Player engine, pedal input and state live in the `Application` object, not in the activity. | Recreating or backgrounding the screen never touches playback. |
| Foreground service of type `mediaPlayback` with a silent notification. | Android does not stop a process that plays media in a foreground service. |
| `configChanges` includes `keyboard`, `keyboardHidden` and `navigation`. | A Bluetooth keyboard (re)connecting is a configuration change; without this the screen would be recreated each time the pedal reconnects. |
| No view on screen can take keyboard focus (`FOCUS_BLOCK_DESCENDANTS` on the decor view). | After any screen touch, Android uses the first navigation key (arrows, Page Up/Down, Space, Enter: exactly the pedal keys) only to leave touch mode and focus a button; the app never sees it. Found in the emulator. |
| Audio focus is not requested; unplugging a cable does not pause. | No other app, notification or cable event can pause or duck the music. Side effect: other apps do not pause either, so Do Not Disturb belongs on the show checklist. |
| Two ExoPlayer instances ("decks"). | A fading track keeps fading while the next one starts; the selected track is preloaded so Play starts without delay. |
| Fades step the player volume every 16 ms along an equal-power curve. | Smooth, audible fades without an extra audio library. |
| Keys are handled in `dispatchKeyEvent` before any view; in show mode all keys except volume keys are swallowed. | A pedal key can never press an on-screen button or navigate away. |
| Layers: layer 2 overrides layer 1; unlisted inputs fall through to layer 1; an idle timer returns to layer 1. | Layer 2 can never trap the performer, and "Next" keeps working. |
| Crash restart through a helper activity in a second process. | Starting `MainActivity` from the dying process fails (Android "brings the task to front", then removes it with the process). `CLEAR_TASK` must not be used: a pinned task refuses it ("Lock Task Mode violation"). |
| Show mode is remembered and restored at start. | After a restart or a crash the performer lands in the locked-down screen, not in setup. |
| Leaving show mode needs a long press. | A brushing touch cannot end the show setup. |
| Setlist is written to a temporary file, the old one kept as `.bak`, then renamed; last resort: rebuild from the files. | A crash during saving never loses the setlist. |
| Imported files are copied into the app and checked for a readable duration; a batch is sorted by file name. | The originals can be deleted; unplayable files are rejected at once; "01, 02, 03" naming gives the setlist order. |
| Backup is one zip file (setlist plus audio, stored without compression) written through the system file picker; restore rejects entry names that could leave the tracks folder. | Works with any storage the picker offers (Downloads, cloud drives); no storage permission needed. |
| Every visible text is written as `tr(english, german)` next to its translation; the language is Compose state. | Texts and translations stay together, the choice follows the phone's language, and a switch in the settings redraws the screen at once. The pedal signal log stays English (technical). |
| Crossfade on Next/Previous: the old deck fades out while the new deck fades in, both with the equal-power curve; with both decks busy the deck that is already fading is reused. | Two decks already exist for this; a second press during a fade must not pile up more players. |
| The volume stays at 0 after a fade; the next start ramps it up over 30 ms. | Setting it to 1 right after `pause()` let audio that was still in the output buffer play at full volume (a plop at the end of a fade). |
| Automatic next track: a 100 ms watcher starts the next track one crossfade length before the end (capped at half of a short track); without crossfade, `onEnded` starts it at the natural end. | The player needs the position of the playing track at that precision; the 1 s watchdog is too coarse. `onEnded` of a track that was already crossfaded out does nothing (it is no longer the selected track). |
| Audio output with 8 times the minimum PCM buffer (default 4) and an underrun counter. | A larger buffer rides out short delays of the player; the counter shows whether the player or the Bluetooth link causes stutter. |
| Release signing key outside the repository (`~/.android/pedalplayer-release.properties`); without it the build falls back to the debug key. | A published APK needs a stable key; the key must never be committed. |
| Screen stays on while the app is open (`FLAG_KEEP_SCREEN_ON`); the activity may show over the lock screen. | Keyboard keys only reach a visible app. |

## Building

Requirements: JDK 17, Android SDK with platform 35 and build tools 35 (`ANDROID_HOME` set, or a `local.properties` file with `sdk.dir=…`, which is not checked in).

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. Versions: Android Gradle Plugin 8.7.3, Gradle 8.11.1, Kotlin 2.0.21, Media3 1.5.0, Compose BOM 2024.12.01.

For a build signed with the release key, the file `~/.android/pedalplayer-release.properties` must exist with the keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Check the signature with `apksigner verify --print-certs app-release.apk`.

## Installing on a phone (sideloading, no store)

1. Download the APK from the latest release (or copy it from a computer by USB, cloud drive or e-mail) and open it. Allow "Install unknown apps" for the app that opened it. Installing replaces an older version signed with the same key and keeps the tracks.
2. Or, with USB debugging enabled on the phone: `adb install -r app-release.apk`.

An APK signed with a different key cannot replace the installed app; the old app has to be uninstalled first, which deletes the imported tracks (save a backup first).

## First run on the phone

See "Setup by a helper" in the [main README](../README.md#setup-by-a-helper). Notes specific to the app: the first show mode shows Android's one-time hint "Viewing full screen"; tap "Got it" once (it swallows pedal keys while it is visible). Android asks for confirmation of the pinning each time show mode starts; after a crash restart the pinning has to be confirmed again.

## How it was checked (2026-11-28)

Emulator: Android 15 (API 35, arm64), Pixel 6 profile, release APK. Keys were injected with `adb shell input keyevent` (this simulates a keyboard; a real pedal was not available).

| Check | Result |
|---|---|
| Import of files through the system file picker; list, durations, selection | passed |
| Setlist and selected track survive a restart of the app | passed |
| Up = Play, Down = Fade out ("FADING OUT", then "STOPPED", next track selected), Right = Next | passed |
| Right while playing switches to the next track and keeps playing | passed |
| Left + Right sent together restart the track (chord) | passed |
| Down + Up sent together switch to layer 2; in layer 2 Up = Play with fade-in, Right = Next (fall-through), Down = Stop | passed |
| Layer 2 returns to layer 1 after 10 s idle | passed |
| Playback continues after Home; foreground service running (type media playback) | passed |
| First key after a screen touch reaches the app | failed, fixed (see design decisions), passed after the fix |
| Pre-show check lists the missing pedal in red; starting show mode asks for confirmation | passed |
| Show mode: edit buttons hidden; Back, Tab, Escape ignored; pedal keys still work; pinning prompt, state `PINNED` | passed |
| Leaving show mode by a long press (about 1.5 s with `adb`; a 0.9 s press did not leave in one attempt) | passed, see note below |
| Forced crash (`adb shell am crash`): the player restarts in a new process, same track, in show mode, with a message | passed after adding the helper activity (two earlier designs failed, see design decisions) |
| Backup written as a zip (setlist plus three audio files); "Clear storage"; restore from the zip; tracks listed and playable | passed |
| Install of the release-signed APK over a debug-signed one | refused by Android as expected; fresh install works |
| Volume, battery and Do Not Disturb entries in the pre-show check | passed (values shown; not every state provoked) |
| Language: app locale set to German shows German texts (automatic choice); the settings switch changes to English and back; German pre-show dialog | passed |
| Crossfade (3 s) on Next while playing: two `AudioTrack`s are `started` at 1.2 s, only the new one at 4.2 s (checked with `dumpsys audio`) | passed |
| Automatic next track with crossfade (3 s): two `AudioTrack`s are `started` in the last 3 seconds of track 2, then only one; without crossfade the next track starts at the end; after the last track nothing continues | passed |
| Audio diagnostics: underrun counter 0, outputs "Phone speaker", format of the selected file | passed (an emulator without sound; real underruns not provoked) |
| Connect/disconnect detection of a Bluetooth keyboard, "PEDAL DISCONNECTED" banner | **not tested** (needs a real keyboard) |
| Playback error retry, stall watchdog, missing-file flag after deleting a file | **not tested** (code built; the faults could not be provoked) |
| Add folder (system folder picker): a folder with files `03 …`, `01 …`, `02 …` is imported as 01, 02, 03 | passed |
| Phone calls, lock screen, long run, other makers' battery managers | **not tested** |

Note on the long press: the leave gesture uses the standard long-press detection. With `adb input swipe` a 0.9 s press did not leave show mode once while a 1.5 s press did; the cause was not isolated. A real finger press should be checked on a phone.

## Pedal reconnect (0.6.0)

`PedalLink.kt` holds one `connectGatt(autoConnect = true)` request per paired Bluetooth LE device whose name is a known pedal (seen once as an external keyboard, or containing "chocolate", "m-vave", "footctrl"), renews it after every loss, and closes it when Bluetooth goes off. It needs `BLUETOOTH_CONNECT` (asked at start, again by a button in the pre-show check). It never reads or writes on the pedal and does not touch the audio path. Setting: "Reconnect the pedal automatically" (default on). Not tested with a real pedal.

Other 0.6.0 changes: letters A, B, C, D in the default mapping (with a one-time migration), three decks instead of two so that pressing Next twice during a crossfade never cuts an audible track, the metadata retriever is released after a failed read, setup screen ordered by importance (status, buttons, tracks, pre-show check, settings, mapping, backup, diagnostics, log, quit).

## Remote mode (0.7.0, default since 0.8.0)

Since 0.8.0 `Settings.remoteMode` defaults to true; the setup screen has a "Music source" section with the two choices (Spotify / other app, own audio files); the track list, backup and diagnostics sections show only in own-file mode; the screen has an "Open Spotify" button, a "Test volume control" button, an orange banner for `AppState.remoteWarning`, and the pre-show check lists Spotify installed (needs `<queries>` in the manifest) and fixed volume. Safety logic (see the comment of `RemoteMedia`): read-back of every volume step with fallback to a plain pause, checked pause with up to three tries (volume stays at 0 if the music keeps playing), start check after 2.5 s, stored volume restored at start, resume and next key press, assumed state for 1.5 s after an own key.

Details of the first version (0.7.0):

`RemoteMedia.kt`: with the setting "Music comes from another app" every action is turned into a media key event (`AudioManager.dispatchMediaKeyEvent`): play, pause, next, previous. Fade out ramps the music-stream volume down in whole steps (quarter cosine), sends pause, waits 600 ms and restores the volume; fade in sets 0, sends play and ramps up. The volume to restore is stored (`pendingVolume`) before every fade and restored at app start (`restoreIfPending`). A second Fade out press during a fade stops at once. The screen shows only the state (playing / paused / fading out); the track list, times and queue are hidden. Not covered: crossfade, reading the other app's title, errors inside the other app.

## Track list layout (0.6.1)

On a narrow phone the three edit buttons took most of the row and a track title was squeezed into a column of single letters. The title now has the full width (two lines, then an ellipsis; in the web app it wraps at words); the up / down / remove buttons appear in their own line, only for the selected track. Checked in the emulator and in a 360 px wide browser window with long names.

## Open questions

See the [main README](../README.md#open-questions) (questions 1 to 7).
