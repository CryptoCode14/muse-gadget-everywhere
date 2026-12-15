# TV command catalog (fork additions)

Status semantics everywhere: `confirmed` = read back / verified on the
TV, `dispatched` = sent, not verified, `needs_grant` = a permission the
user must grant on the TV first, `unsupported` = this device/Android
version cannot do it. Destructive actions require `confirm=true`.

| Command | Params | Notes |
| --- | --- | --- |
| `tv.volume` | `action` get/set/up/down/mute/unmute, `level` 0–100, `steps` | Readback-confirmed |
| `tv.power` | `action` status/sleep/wake, `confirm` for sleep | Sleep needs accessibility; cold power-on impossible from an app |
| `tv.sleep_timer` | `action` set/cancel/status, `minutes` | |
| `tv.key` | `key`, `repeat` | back/home/recents/dpad/media/volume via accessibility |
| `tv.text` | `text`, `submit` | Types into focused field |
| `tv.foreground` | — | Accessibility or usage-access |
| `tv.launch_verified` | `target`, `wait_ms` | Confirms foreground after launch |
| `tv.netflix` | `title_id`, `profile` | Deep link; playback not confirmed |
| `tv.youtube` | `video_id` or `query` | |
| `tv.bluetooth` | `action` list/adapter/connect/disconnect/settings, `address`, `confirm` | Connect is best-effort hidden API |
| `tv.settings` | `action` grants/get/set, `key`, `value`, `confirm` | Allowlist: brightness, brightness_mode, screen_timeout_ms |
| `tv.media_session` | `action` status/play/pause/next/prev/stop/seek, `position_ms` | Notification-access grant |
| `tv.app_close` | `package`, `confirm` | Best-effort background kill |
| `tv.search` | `query` | Global search intent |
| `tv.inputs` | — | List only; HDMI switching has no public API |
| `tv.display` | — | Resolution, refresh, HDR |
| `tv.audio_route` | `action` get/set, `device_id` | Set needs API 31+ |
| `tv.health` | — | Storage, network, audio inputs, BLE peripheral, grants, version |
| `tv.wol` | `mac`, `broadcast` | Wake another LAN device |
| `tv.timer` | `action` set/cancel/status, `minutes`, `label` | Card + speech + event |
| `tv.notifications` | `limit` | Opt-in listener, in-memory only |
| `tv.screenshot` | — | Accessibility, API 30+; DRM may be black |
| `tv.tap_text` | `label` | Profile pickers |
| `tv.find_remote` | — | Card + speech |
| `tv.ambient` | `minutes` | Clock/status card |
| `tv.update_check` | — | GitHub release check, never auto-installs |
| `tv.wake` | `action` get/set, `phrase`, `sensitivity`, `enabled` | True SDK Hey Muse detector; status: detector/listening/cutoff/last trigger/scores/triggers. See [WAKE-PHRASE.md](WAKE-PHRASE.md) |
| `voice.call` | `action` start/stop/status/inputs, `video`, `mic_source`, `full_duplex`, `idle_timeout_s` | Realtime call + avatar |

Upstream commands (`tv.launch`, `tv.cast`, `apps.list`, cards, TTS,
media, scenes, Home Assistant, MQTT) are documented in
[FEATURES.md](FEATURES.md). Install/grants: [TV-CONTROL.md](TV-CONTROL.md).
Design rules for new screens: [../DESIGN.md](../DESIGN.md).
