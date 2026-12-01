# Pedal Player

A minimal music player for live performance. In the Android app (default since 0.8.0) the pedal controls the music of another app such as Spotify; alternatively it plays a fixed setlist of audio files that were loaded onto the phone beforehand. It is operated with a Bluetooth foot pedal that acts as a keyboard, such as the M-VAVE Chocolate. Two pedals pressed at the same time, and a second layer of assignments, give more inputs than the pedal has footswitches.

- **Who it is for:** performers who need hands-free playback cues on stage, the helper who sets the phone up once, and developers who continue this project.
- **Where to start:** the performer reads [Quick guide for the performer](#quick-guide-for-the-performer); the helper reads [Setup by a helper](#setup-by-a-helper); developers read [`android/README.md`](android/README.md) and the code map there.
- **Languages:** German and English. The screen texts follow the language of the phone (or browser) and can be switched in the settings. The pedal signal log stays English on purpose, as it is a technical log.
- **State 2026-11-28:** version 0.8.0 of the Android app (0.6.1 of the web app, which has no Spotify mode). Tested in an Android emulator and in a desktop browser with simulated key presses; **not tested on a real phone with a real pedal** (see [How it was checked](#how-it-was-checked-2026-11-28)).
- **Authoritative files:** [`web/app.js`](web/app.js) (web behaviour), [`android/app/src/main/java/app/pedalplayer/`](android/app/src/main/java/app/pedalplayer/) (Android behaviour), this README (scope, decisions, open questions).

## Downloads

| What | Where |
|---|---|
| Web app (opens in any phone or desktop browser, installable to the home screen) | <https://timeipert.github.io/pedal-player/> |
| Android app (APK file) | [latest release](https://github.com/timeipert/pedal-player/releases/latest) |

The Android app is the recommended version for a show. The web version has the same controls but is less robust (see [Where the music is stored](#where-the-music-is-stored-and-how-safe-it-is)).

## Terms

- **M-VAVE Chocolate:** a wireless (Bluetooth Low Energy) foot controller with four footswitches, made by M-VAVE (Cuvave). Besides MIDI it has keyboard modes in which it behaves like a Bluetooth keyboard. According to the manufacturer manuals, mode "Keyboard A" sends the arrow keys Up, Down, Left, Right, and mode "Keyboard B" sends Page Up, Page Down, Space, Enter. The "Chocolate Plus" model can also send a separate, configurable key when two footswitches are pressed together.
- **HID (Human Interface Device):** the Bluetooth profile for keyboards and mice. A pedal in keyboard mode is a HID device; phones accept it without extra software.
- **Input:** one pedal, or a group of pedals pressed together. The mapping connects inputs to actions.
- **Chord:** two pedals pressed within a short time window (default 80 ms), treated as one input.
- **Layer:** a set of assignments. Layer 2 overrides layer 1 for the inputs it lists; every other input keeps its layer 1 action.
- **Show mode:** a locked-down screen for the performance: only the status and big buttons, no editing, screen kept on, exit only by holding a button.
- **Pinning (screen pinning, App pinning):** an Android feature that keeps one app on screen; the Back and Home gestures do nothing until it is released.
- **Foreground service:** an Android mechanism that tells the system "this app is playing media now", so the system does not stop it in the background.
- **PWA (Progressive Web App):** a web page that can be added to the home screen and opens like an app, also offline.
- **APK:** the installation file of an Android app. Installing it without an app store is called sideloading.
- **Wake lock:** a browser feature that keeps the screen switched on.
- **Crossfade:** the old track fades out while the new one fades in at the same time. The player uses an equal-power curve (quarter sine and cosine), which keeps the loudness constant during the transition.
- **Underrun:** the audio output ran out of data because the player did not deliver it in time. Android reports it; the Android app counts it (see "Audio diagnostics").

## Quick guide for the performer

After the helper has set up the phone once (see below), the player opens straight in show mode.

1. Before the show: open Spotify (the green button "Open Spotify" in the player does it), choose the playlist and start it once, then pause it. Then switch to the player and start show mode. In show mode the phone is pinned, so Spotify cannot be opened any more.
2. Put the phone on a stand, switch the pedal on. The top of the screen shows the pedal in green when it is connected.
3. The big status panel shows whether music plays. The pedal does the rest: play or pause, fade out, next, previous. An orange banner means that no music plays although it should, or that a volume change failed; the red banner means that the pedal is gone.
4. The colour of the frame tells the layer: no frame = normal; purple frame = second layer.
5. If the pedal fails, the large buttons on the screen do the same things.
6. After the show: hold the red "Hold to leave show mode" button until the screen changes.
7. If the player ever closes by itself, it starts again within a few seconds, in the same place in the setlist. The music does not continue by itself; press Play.

## Setup by a helper

1. Install the app (Android: open the downloaded APK, allow "Install unknown apps" once).
2. Pair the pedal in the Android Bluetooth settings, with the pedal in mode "Keyboard A" or "Keyboard B".
3. Spotify mode (default): install Spotify, sign in (Premium), open the playlist and switch on "Download" so that it plays without network. In the player, open "Music source" and press "Test volume control" (must say that it works). Own files instead: in "Music source" choose "Own audio files", name the files `01 Name`, `02 Name`, … in setlist order, put them in one folder on the phone, and use "Add folder". Files are copied into the player; the originals can be deleted afterwards.
4. Open "Pre-show check" and fix every red and yellow entry (volume, battery, Do Not Disturb, airplane mode, battery optimisation).
5. Press each pedal and watch "Pedal signal log" to see which key it sends; adjust the mapping with "Learn" if needed.
6. Own files only: save a backup ("Safety copy of the tracks" → "Save backup") to Downloads or a cloud drive, and keep the original files on a computer.
7. Switch on Android's "App pinning" (Settings → Security; the name differs by maker), then press "Start show mode" and confirm the pinning prompts. The player remembers show mode and comes back in it.
8. Rehearse the whole setlist once with the pedal.

## Controls

| Action | Default (Keyboard A) | Default (Keyboard B) | Behaviour |
|---|---|---|---|
| Play / Pause | Up | Space | Starts the selected track, or pauses it. During a fade it cancels the fade. |
| Fade out | Down | Enter | Fades out over the set duration (default 3 s), then selects the next track. A second press during the fade stops at once. |
| Previous track | Left | Page Up | Selects the previous track. If a track plays, the new one starts at once (setting), by default with a cut, or with a crossfade if switched on. |
| Next track | Right | Page Down | Same, forwards. |
| Play again from the start | Left + Right | Page Up + Page Down | Restarts the selected track. |
| Switch layer | Up + Down | Space + Enter | Switches between layer 1 and layer 2. |
| Play with fade-in | layer 2: Up | layer 2: Space | Starts the selected track from silence. Duration: setting "Fade-in duration"; if that is 0, the fade-out duration. |
| Stop at once | layer 2: Down | layer 2: Enter | Stops everything within 30 ms. |
| Letter mode (A, B, C, D) | – | – | Default since 0.6.0, in the order of Keyboard B: A = Previous, B = Next, C = Play / Pause, D = Fade out, A + B = Play again, C + D = Switch layer; layer 2: C = Play with fade-in, D = Stop. A mapping saved by an older version receives these once, only where the letter is still free. |
| Play (never pauses) | – | – | Assign with "Learn". |
| Layer 2 for the next press only | – | – | Assign with "Learn". The next press, mapped or not, ends it. |

**Crossfade (setting, default off):** with "Crossfade on Next / Previous while a track plays" switched on, Next and Previous fade the old track out and the new one in over the set length (default 3 s, 0.5 to 15 s). It applies only while a track plays and only if "Next / Previous while a track plays" starts the new track at once. A second press during a crossfade stops the oldest track at once and crossfades from the middle one.

**Automatic next track (setting, default off):** with "Start the next track automatically at the end of a track" switched on, the next track starts by itself. With the crossfade switched on, it starts one crossfade length before the end of the playing track (at most half of a short track), so the transition is a crossfade; without it, it starts when the playing track ends. After the last track everything stops. A track that is faded out with the Fade out action does not continue by itself. With the setting off, a track that ends stops and the next one is only selected (as before).

Which physical footswitch sends which key depends on the pedal; the mapping table and the signal log make that visible. On-screen buttons offer the same actions as a fallback.

### Layers and assigning several inputs ("Mehrbelegung")

- **Several inputs for one action: supported without limit.** "Learn" adds an input; the old ones stay.
- **One input for several actions: only through layers.** In one layer an input triggers exactly one action; layer 2 can give the same input a different action.
- **Layer 2 only overrides.** An input without an entry in layer 2 does what it does in layer 1 (so "Next" still works in layer 2).
- **Back to layer 1:** automatically after an idle time (default 10 s; setting, 0 = never), and by the switch-layer input. Being in layer 2 is shown by a purple frame, a purple chip and a purple "Layer" button.
- **Number of inputs on a 4-footswitch pedal:** 4 single pedals + 6 pairs (+ 4 triples + 1 group of four) = up to 15 per layer. Pairs are tested; groups of three or four use the same logic but are not tested (state 2026-11-28).
- **Cost of pairs:** a pedal that is part of a pair binding waits up to the chord window (default 80 ms) before it fires alone, so the player can tell "one pedal" from "two pedals". The defaults make all four arrow pedals (and all four of mode B) part of a pair, so each waits 80 ms. The window can be shortened in the settings.
- **Not built (state 2026-11-28):** long press and double tap as additional inputs (open question 4).

## Where the music is stored and how safe it is

| | Android app | Web app |
|---|---|---|
| Where | Copied into the app's private folder (`files/tracks`) on the phone. Other apps cannot see or delete it. | In the browser's own database (IndexedDB), inside the browser profile. |
| Survives | App restart, phone restart, a crash, deleting the original files, updates signed with the same key. | Page reload, browser restart. |
| Is lost when | The app is uninstalled; "Clear storage" is used in the Android settings; the phone is reset; an update is signed with a different key (the old app must be uninstalled first). | The browser clears site data; on iPhone, Safari may delete the data of a site that was not opened for about a week unless it is added to the home screen; low phone storage. |
| Protection built in | One-file backup (zip with tracks and order) written to a place the helper chooses, and restored with one tap (tested 2026-11-28: after "Clear storage" all tracks came back and played). Missing files are flagged red and fail the pre-show check. A damaged setlist is rebuilt from the previous copy. | The browser is asked to keep the data permanently; the pre-show check shows whether that was granted. No backup function: keep the original files. |
| Cloud backup by Android | Off on purpose (audio files are large). | – |

Recommendation: the helper saves a backup once after setting up, copies it off the phone (computer or cloud drive), and keeps the original audio files. For a show, use the Android app.

## Failure scenarios and countermeasures

State 2026-11-28. "Tested" means: checked in the Android emulator or a desktop browser with simulated input. "Built" means: implemented, but the fault could not be provoked in the test setup.

| # | Scenario | Countermeasure | Status |
|---|---|---|---|
| 1 | First pedal key after touching the screen is swallowed by the system (Android uses the first navigation key to leave "touch mode"). | No view can take keyboard focus, so every key reaches the player. | Tested (found and fixed) |
| 2 | Pedal switched off, battery empty or out of range. | Android: red "No pedal connected" chip, red banner in show mode; "last signal" chip; large on-screen buttons keep working. Web: only the "last signal" chip. | Android: banner not tested (needs a real Bluetooth keyboard). Web: tested |
| 3 | Double or bounced presses; key auto-repeat from a held pedal. | Auto-repeat ignored; a repeated press of the same input within 150 ms is ignored. | Tested |
| 4 | Two pedals not pressed at exactly the same moment. | Chord window (default 80 ms, adjustable); if no partner arrives, the single action fires. | Tested |
| 5 | Layer 2 left on by mistake. | Returns to layer 1 after 10 s idle; purple frame, chip and button show it. | Tested |
| 6 | The player process crashes or is killed. | Android: restarts itself within about a second through a helper process, returns to the same track and to show mode, shows a message; stops after 3 crashes in 60 s so that a permanent fault cannot loop. Web: the page remembers the selected track. | Android: tested with a forced crash. Web: tested (reload keeps the track) |
| 7 | Screen turns off or the phone locks. | Android: screen kept on while the app is open; the player may show over the lock screen. Web: wake lock, re-taken when lost; red chip if it is not available. | Wake lock denied in the test browser and reported correctly; lock-screen behaviour not tested |
| 8 | Audio engine suspended by the system (phone call, another app). | Web: resumes by itself within 1 s, red banner meanwhile. Android: the player does not ask for audio focus, so other apps and notifications do not pause or duck it. | Web: tested. Android: not tested with a real call |
| 9 | Playback stalls or a decoder error occurs. | One silent retry from the same position; watchdog (once per second) restarts a stalled track and shows a warning after 4 to 5 s; the track is flagged if it fails again. | Web: tested with injected errors. Android: built |
| 10 | A file cannot be played (wrong format, corrupt). | Checked when it is added (rejected with a message); flagged red later if it fails during playback. | Tested (web: corrupt file rejected) |
| 11 | Track files are gone (storage cleared). | Flagged red, listed in the pre-show check, restore from backup. | Tested (restore after clearing the app data) |
| 12 | Setlist file damaged by a crash while saving. | Written to a temporary file and renamed; previous version kept as backup; as a last resort the track list is rebuilt from the audio files (names lost). | Built |
| 13 | Storage full while adding files. | The file is removed again and a message names it. | Built |
| 14 | Accidental touch on stage. | Show mode hides all editing; tapping a track does nothing; leaving show mode needs a hold. The large buttons stay active on purpose, as the backup for the pedal (open question 5). | Tested |
| 15 | Back gesture, Home, other keys (Escape, Tab) during the show. | In show mode all other keys are swallowed; Android pinning blocks Back and Home (system prompt confirmed once). | Tested (pinning state `PINNED` confirmed) |
| 16 | Volume is 0 or very low. | Chip in the status line (red at 0) and a pre-show check entry. Volume keys keep working. | Tested |
| 17 | Calls, messages and notification sounds. | Pre-show check reminds of Do Not Disturb and airplane mode. | Tested (check entries) |
| 18 | Phone battery low; battery saving stops the player. | Chip below 30 %; pre-show check for level and for battery optimisation, with a button to the right settings page. | Tested (check entries) |
| 19 | Headphones or speaker are connected or removed. | Unplugging does not pause (Android "becoming noisy" handling is off); the output follows the system. | Built |
| 20 | An app update signed with another key. | A dedicated release key is used from version 0.2.0 on; the key file must be kept (open question 3). | Tested (the switch from the debug key required an uninstall, as expected) |
| 21 | The browser deletes the web version's data. | Persistence requested; install to the home screen; Android app recommended. | Pre-show check shows the result |
| 22 | No network at the venue. | The web app works offline after the first visit (service worker). | Tested (service worker active) |
| 23 | Settings changed by accident in the middle of a show. | Settings are hidden in show mode. | Tested |
| 24 | A short plop at the end of a fade or crossfade. | Found by a listener on 2026-11-28 and fixed in 0.4.0: after a fade the track was paused and its volume reset to 100 % at once, so audio still in the output buffer played at full volume. The volume now stays at 0 until the next start, which begins with a 20 to 30 ms ramp. | Web: volumes measured. Android: logic changed, not heard (the emulator has no sound) |
| 26 | The pedal's Bluetooth link drops (known weakness of the M-VAVE Chocolate). | Android 0.6.0: `PedalLink` keeps an automatic Bluetooth LE reconnect request open for the paired pedal and renews it after every loss; the red banner in show mode shows how long the pedal has been gone and says whether the player waits for it; a message appears when it is back. Bluetooth switched off is a red banner and a red pre-show entry. Needs the "Nearby devices" permission. The audio path is not touched. An app cannot force the keyboard link itself: a pedal that is off, asleep, flat or out of range stays gone; then switch it off and on, or use the on-screen buttons. Web: the browser exposes no Bluetooth link; the status chip shows the last signal. | Banner and Bluetooth-off tested in the emulator; reconnect with the real pedal **not tested** (open question 8) |
| 27 | The performer plays music from a Spotify playlist and cannot download files. | Android 0.7.0 (default since 0.8.0), remote mode (setting "Music comes from another app"): the pedal and the buttons send media keys (play, pause, next, previous) to the media app that played last, as the button of a headset does. The playlist is chosen in that app. No account, registration or permission. Fade out and fade in change the phone's music volume in steps, pause, and restore the volume (stored beforehand, so a crash cannot leave the phone quiet). No crossfade; "Again" is the previous key, which restarts a track only after its first seconds. For a show without network, the playlist must be downloaded inside Spotify (Premium). The other app is outside this player's control: its crash, update or logout is not caught. | Tested in the emulator: fade-in with volume restore, "Test volume control", the warning when no music starts. Reported by the performer on 2026-12-01: the keys control Spotify ("das funktioniert"). **Fade-out through to the pause not tested** (no music app in the emulator). Open question 9 |
| 28 | Remote mode: volume left low, or music not stopping. | Every volume step is read back; if the phone refuses, the fade becomes a plain pause with a warning. After the pause key the player checks (up to 3 tries) that the music stopped; if not, the volume stays at 0 instead of jumping back to full. The volume to restore is stored before each fade and restored at app start, at screen return and at the next key press. Fade-out during a fade-in turns around from the current level. A quick second press reverses the first command (the player assumes its own key worked for 1.5 s). Fixed-volume phones: Fade out only pauses, with a pre-show warning. | Logic written from the Android documentation; fade-in and refusal paths tested in the emulator, the pause checks not |
| 29 | App crashes at start on Android 10 to 13. | `InputDevice.isExternal()` exists only from Android 14; older versions now use a fallback (vendor id or "bluetooth" in the name). Found by reading the code, 2026-12-01. | Not run on Android 10 to 13 |
| 30 | Own player: a retry after a playback error could resume at volume 0 when a fade had been running. | The retry now resets the volume and cancels the fade. Found by reading the code, 2026-12-01. | Not provoked |
| 25 | Constant short stutter in the sound with Bluetooth headphones and the Bluetooth pedal. | Android: underrun counter and audio diagnostics (outputs, file format) show whether the player or the Bluetooth link is at fault; the audio buffer was enlarged (8 times the minimum instead of 4). | Counter and diagnostics tested in the emulator; the cause on the real phone is open (open question 6) |

Scenarios that are **not** covered (state 2026-11-28): the phone itself fails or runs out of power; the pedal's own Bluetooth link drops silently while the phone shows it as connected (the "last signal" chip only helps if the performer looks at it); a manufacturer's battery manager that kills the foreground service (the pre-show check warns; the setting differs per maker); another app that is allowed to grab audio focus or the screen; after a crash restart, Android's screen pinning is not restored automatically (the system asks for confirmation again).

## Show checklist

- Airplane mode on, then Bluetooth on again; Do Not Disturb on; all other apps closed.
- Battery saving off for the player, phone charged, pedal charged (and a spare power source).
- Pre-show check without red entries; App pinning on; show mode started.
- One full run-through of the setlist with the pedal on the same phone shortly before the show.

## Getting the app onto a phone, and costs (state 2026-11-28)

Prices and rules are the stores' published terms as known on that date; check before paying.

| Route | Cost | Effort | Remarks |
|---|---|---|---|
| Web app (the page on GitHub Pages) | 0 | minutes | Works on Android and iOS; less robust (see the storage table). |
| **Android APK, installed directly (sideloading)** | 0 | under one hour | Recommended for one performer's phone. |
| Google Play | 25 USD once | 2–4 weeks | New personal developer accounts must run a closed test with at least 12 testers for 14 days before the first public release; identity verification required. |
| iOS via Xcode with a free Apple ID | 0 | under one hour | Needs a Mac with full Xcode; the installed app stops working after 7 days. Not suitable for a show. |
| iOS via TestFlight or App Store | 99 USD/EUR per year | 1–2 weeks | Needs an iOS version of the app, which does not exist (state 2026-11-28); iOS users use the web app. |

## Decisions

1. **Screen language (2026-11-28, app owner):** German and English. The language is chosen automatically from the device language and can be switched in the settings. Reason: the performer may not read English.

## Open questions

1. **Which key does each footswitch send, and does a two-footswitch press arrive as two keys or as one combined key?** Context: depends on model (Chocolate or Chocolate Plus), firmware and the mode set in the M-VAVE app. Options: check with the signal log; adapt the mapping. Decides: the performer, on the real pedal.
2. **Next/Previous during playback: switch at once or only select?** Both are implemented as a setting (default: switch at once). Decides: the performer.
3. **Who keeps the release key?** The APK is signed with a key stored outside the repository (`~/.android/pedalplayer-release.jks` with a properties file next to it on the build machine). If it is lost, a new key forces everyone to uninstall first. Options: copy both files to a password manager or an encrypted drive. Decides: the app owner.
4. **Long press or double tap as additional inputs?** With four footswitches, pairs and two layers already give up to 30 inputs. Decides: the performer.
5. **Should the large on-screen buttons be lockable in show mode?** They are the backup for a failing pedal but can be triggered by an accidental touch. Options: always active (current), lockable by a setting. Decides: the performer.
6. **Cause of the stutter on the real phone.** Reported 2026-11-28: constant, very short interruptions with Bluetooth headphones while the pedal is connected. Candidates: radio interference between headphones and pedal (both Bluetooth, 2.4 GHz), the headphones or their codec, or the player. Tests: (A) phone speaker only, (B) the same file in another player app with headphones and pedal, (C) headphones with the pedal switched off, (D) wired headphones; then read the underrun counter in "Audio diagnostics". Decides: the performer, with the developer reading the result.
8. **Does the reconnect request bring the real pedal back?** Built in 0.6.0 from the Android documentation; the emulator has no Bluetooth LE keyboard. Test with the pedal: walk out of range or switch it off and on during playback, and watch the log ("pedal link: …", "pedal disconnected", "pedal connected"). If the pedal does not return, send the log lines; the pedal's own sleep timeout is a further candidate. Decides: the performer, with the developer reading the log.
9. **Does remote mode fade out well with the real Spotify?** The keys work (performer, 2026-12-01). Open: the fade-out. To test on the phone: start the playlist in Spotify, switch the setting on, press Play/Pause, Next, Previous and Fade out on the pedal; check that the volume is back after the fade and that the fade sounds acceptable (a phone has about 15 volume steps). Decides: the performer, with the developer reading the result.
7. **iOS app?** Not built. Options: web app only; a native iOS app (about the same effort as the Android app, plus the Apple fee). Decides: the app owner.

## How it was checked (2026-11-28)

- **Android** (emulator, Android 15, API 35, Pixel 6 profile; keys sent with `adb shell input keyevent`): see [`android/README.md`](android/README.md) for the full table.
- **Web** (desktop Chromium, phone-sized and landscape viewports, generated test tones, simulated key events): play, pause, play with fade-in (gain 0.2 at 0.6 s, 0.67 at 2 s, 1.0 after 3 s), fade-out, second press stops at once, next while playing, chord restart, layer switch by chord, layer 2 overrides and fall-through, automatic return to layer 1, one-press layer, learn mode, repeat filter, audio engine suspended and resumed by itself, audio error retried once and then flagged, corrupt file rejected, selected track remembered over a reload, show mode fills the screen without scrolling in both orientations, exit by holding, unrelated keys swallowed in show mode, service worker active.
- **Languages (2026-11-28):** Android emulator with the app language set to German (automatic choice), switching to English and back in the settings, German pre-show dialog; web page in both languages with a runtime switch, no English text left in the German setup area (rough check by word list).
- **Crossfade and plop fix (2026-11-28):** web: gains measured during a 2 s crossfade (0.92 and 0.39 after 0.5 s, 0.71 and 0.71 in the middle), the old track stays at gain 0 afterwards, the replayed track starts from about 0. Android emulator: two audio tracks run at the same time during a 3 s crossfade, and only the new one afterwards; the underrun counter, output list and file format are shown.
- **Automatic next track (2026-11-28):** web: with crossfade (2 s) the next track starts 2 s before the end (gains 0.89 and 0.46 shortly after), without crossfade it starts at the natural end, after the last track everything stops, with the setting off the next track is only selected. Android emulator: with crossfade (3 s) two audio tracks run in parallel in the last 3 seconds, without crossfade the next one starts at the end, no further advance after the last track.
- **Not checked:** a real M-VAVE Chocolate; a real phone; iOS Safari; a long run (a full show length); Android calls, lock screen and manufacturer battery managers; Bluetooth connect/disconnect detection.
