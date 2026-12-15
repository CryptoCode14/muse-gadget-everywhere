# TV control fork

Fork of muse-gadget-everywhere adding full TV control and a realtime
voice/video call, native on stock Google TV (no root, no separate box).
Upstream Muse Gadget SDK submodule is unmodified.

## Install (Downloader)

1. On the TV: developer mode on, Downloader installed, and
   Settings > Apps > Security & restrictions > Install unknown apps >
   Downloader = Allowed.
2. In Downloader, enter the release APK direct URL:
   `https://github.com/CryptoCode14/muse-gadget-everywhere/releases/download/v0.5.0-tv.1/muse-gadget-tv-universal.apk`
3. Install, open the app, pair with the Muse phone app (SDK token from
   gadgets.muse.ai). Pairing needs BLE peripheral mode on the TV.
4. Grants (each unlocks commands; `tv.settings` action `grants` reports state):
   - Overlay (display over other apps): background cards/launches.
   - Accessibility "Muse TV control": Back/Home/dpad, text entry, foreground
     package, screenshot, profile-picker taps, sleep.
   - Usage access: foreground fallback.
   - Notification access: media-session control of other apps, notifications.
   - Modify system settings: brightness/timeout writes.
   - Microphone: voice calls (asked on the call screen).
5. Optional: `adb shell pm grant ai.muse.gadgeteverywhere android.permission.WRITE_SECURE_SETTINGS`
   for secure-settings writes; the app only detects and reports this grant.

## Commands

Status semantics everywhere: `confirmed` (read back), `dispatched` (sent,
unverified), `needs_grant` (with how-to), `unsupported` (no public API).
Destructive actions require `confirm=true`: power sleep, settings set,
Bluetooth disconnect, app close.

| Command | What |
|---|---|
| `tv.volume` | get/set 0-100/up/down/mute/unmute, readback |
| `tv.power` | status / sleep (accessibility lock screen) / wake from light sleep |
| `tv.sleep_timer`, `tv.timer` | sleep timer; kitchen timer with card+speech+event |
| `tv.key` | back/home/recents/dpad/menu/search/media/volume keys |
| `tv.text` | type into focused field, optional submit |
| `tv.foreground`, `tv.launch_verified` | front app; launch + confirm |
| `tv.launch`, `apps.list`, `tv.cast` | upstream: launch app/URL, list apps, Cast |
| `tv.netflix`, `tv.youtube`, `tv.search` | title deep link (+profile tap), video/search |
| `tv.bluetooth` | list bonded/adapter/connect/disconnect (best-effort)/settings |
| `tv.settings` | grants report; allowlisted get/set |
| `tv.media_session` | play/pause/next/prev/seek/status of the playing app |
| `tv.app_close`, `tv.inputs`, `tv.display`, `tv.audio_route`, `tv.health` | close bg app, inputs list, display, audio outputs, storage/network |
| `tv.wol`, `tv.screenshot`, `tv.tap_text` | Wake-on-LAN packet, screenshot JPEG, tap by text |
| `tv.notifications`, `tv.find_remote`, `tv.ambient`, `tv.update_check` | recent notifications, beep card, ambient card, release check |
| `voice.call` | realtime call: start/stop/status/inputs |
| `screen.*`, `media.*`, `speech.*`, `home.*`, `mqtt.*`, `automation.*` | upstream cards/player/TTS/HA/MQTT/scenes |

## Realtime voice/video call

`voice.call` start opens the call screen (visible mic indicator), captures
PCM16 mono 24 kHz (mic source auto/remote/builtin/bluetooth/usb; remote and
headset mics preferred over built-in for echo), and runs upstream
`VoiceCall` (voice-only Noise transport, no libopus needed) or `VideoCall`
(SRTP Opus + H.264 avatar ~1 Mbit/s to a MediaCodec TextureView) when the
bundled per-ABI libopus loads; otherwise it falls back to voice-only and
says so in status. Half-duplex by default (barge-in gating upstream);
`full_duplex=true` for headsets. Idle silence hangup default 60 s.
Assistant-button start is opt-in via the local `assistant_button_call`
setting plus the accessibility grant. Wake word ("Hey Muse") is a gated v2:
nothing listens in the background in this build.

## Honest limits

- Power-on from cold standby: an app cannot run while the TV is off.
  Wake works from light sleep; CEC/WoL depend on the panel. `tv.wol` can
  wake *other* devices.
- Bluetooth A2DP connect/disconnect is a hidden API on stock Android;
  best-effort, often `unsupported` — use TV Settings > Remotes & accessories.
- HDMI input switching, force-stop, screensaver start: no public API.
- Screenshot of DRM video (Netflix etc.) may be black.
- Netflix profile picker: deep link lands on the title; profile tap is
  best-effort accessibility.
- Remote mic: many TVs only expose it to the system assistant; test with
  `voice.call` action `inputs`, then a call with `mic_source=remote`.
  Bluetooth/USB mic is the reliable path.
- The app can be chosen as the HOME app: the launcher alias ships disabled;
  enable with `adb shell pm enable ai.muse.gadgeteverywhere/.HomeAlias`,
  then pick it in TV home settings. Not required.
- Shell/developer mode stays local opt-in only, never remotely enableable.
