# 100% checklist vs Westin's criteria (Dec 15)
## Proven (CI/unit/field)
- [x] Pairing on TCL panel (tv.4 field), token QR, diagnostics
- [x] Focus never reorders, traversal+overlap tests, radius/clipping
- [x] Voice call live, built-in mic, volume fade, Netflix launch (field)
- [x] True Hey Muse detector ported unmodified, sensitivity/status
- [x] Persistent avatar home/corner/hidden, crop, A/V sync compensation
- [x] UI tokens/components/motion/a11y floors (tv.10, UiTokensTest)
- [x] Scene presets, shortcuts, rotating examples, settings choices,
      digest/health actions (tv.11)
- [x] Health score, crash log, backup/restore no-secrets, reconnect
      backoff, memory trim (tv.12, HealthTest)
## Needs panel verdict (cannot claim 100 without)
- [ ] tv.12 install: UI density/spacing, focus motion, chip rendering
- [ ] Hey Muse trigger/false-accept/CPU from couch
- [ ] Call crackle + lip-sync perceived offset, end-call clean idle
- [ ] Corner PiP over Netflix, idle fade, wake return
- [ ] Presets (movie/hockey/wind-down), shortcuts, settings persistence
- [ ] HDMI switch, screenshot/record (DRM/HDMI black honest limit)
- [ ] Diagnostics health score matches reality
## Honest limits
HDMI switch dispatched-only (no public API); PS5/HDMI capture blocked
(HDCP); cold power-on impossible from app; Bluetooth A2DP connect
unsupported stock; weather/hockey ambient needs a data source choice
(no key assumed); custom Hey Westin Junior phrase needs model training.
