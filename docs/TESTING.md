# Test environment

Panel profile: TCL Smart TV Pro 55in, 1920x1080. Density: verify from
`tv.health` on the panel; emulator variants 213 / 240 / 320 dpi
(1080p TV class = 320dpi, 960dp wide). Emulator proof is necessary,
never sufficient: panel verdict is the release gate.

## Suites
- JVM unit (`app/src/test`): avatar crop math, presence machine, A/V
  sync bounds, token QR parsing. Runs in CI `testDebugUnitTest` path
  via assemble+lint job; locally `./gradlew :app:testDebugUnitTest`.
- Instrumented (`app/src/androidTest`): FocusTraversalTest (nav order,
  reachability, overlap), ScreenshotTest (every screen, panel profile),
  RuntimeDeviceTest. Emulator: Android TV 1080p image at the densities
  above; screenshots workflow stays disabled by owner request, run
  locally/CI artifact manually.
- Python (`androidtv/tests`): command catalog, wake config, runtime.
- Host native: SDK wake build + ww-run silence/noise; JNI create/ok/
  destroy against the real runner.
- Live gadget checklist (TEST_MATRIX.md): health, screenshot, volume
  fade readback, call underruns + A/V offset, wake trigger/score,
  corner PiP over another app, idle fade, Hey Muse return.

## Rounds
Each round: Apinex review (GLM/DeepSeek/Muse Spark) -> fix -> retest
-> screenshot proof. No release is called perfect without a green
suite plus the panel checklist.
