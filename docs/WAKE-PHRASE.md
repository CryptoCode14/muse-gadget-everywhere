# Wake phrase

The wake phrase is configuration, never hardcoded:

- `tv.wake {action:"get"}` → phrase, opt-in state, detector kind.
- `tv.wake {action:"set", phrase:"Hey Westin Junior", enabled:true}`.
- The setup wizard (step 5) and Settings write the same keys
  (`wake_phrase`, `wake_enabled` in private app settings).

## Detectors

| Phrase | Detector | State |
| --- | --- | --- |
| "Hey Muse" | True SDK detector: ExecuTorch ESP-NN int8 model (`hey_muse.pte`, embedded) + TFLite Micro microfrontend, compiled unmodified into `libmusewake.so` per ABI in CI (`scripts/build-wakeword-android.sh`) | Shipped tv.8 |
| Anything else | Same runner, custom model in `files/wake/model.pte` | `needs_model` until trained |
| Native lib missing (dev build/unknown ABI) | Sustained-speech VAD trigger, labeled `vad_trigger` in status | Fallback only, never faked |

Sensitivity: `tv.wake {action:"set", sensitivity:"low|default|high"}`
= score cutoffs 0.26 / 0.22 / 0.13. Status reports detector kind,
listening, sensitivity, cutoff, last trigger time, last/peak score and
trigger count, so false wakes are measurable. Model and runner are
Apache-2.0 (Meta); training-data attribution lives in the SDK at
`esp32/components/muse_wakeword/models/ATTRIBUTION.md`.

Always-listening only runs when the on-TV opt-in is on, with a visible
indicator. Audio is checked on-device for the phrase only; nothing is
recorded or sent before a detection.

## Training a custom phrase (free, synthetic TTS)

1. Generate positive clips of the phrase with several TTS voices
   (e.g. Piper, free/offline) at varied speed/pitch, plus room-noise
   augmentation; negatives from public speech/noise sets.
2. Train an openWakeWord-style classifier (Apache-2.0) or an ExecuTorch
   model with the same input contract as the SDK detector
   (16 kHz mono PCM frames in, score out). `scripts/train_wake_phrase.py`
   scaffolds clip generation + dataset layout; training itself needs a
   GPU or patience on CPU.
3. Export the model, copy it to the TV app's `files/wake/model.pte`
   (via `adb push` to the app files dir on a debuggable build, or the
   in-app model slot when exposed), then `tv.wake get` should report
   `detector:"custom_model"`.
4. Test false accepts for a day of normal TV audio before trusting it;
   raise the threshold if the TV wakes on dialogue.

Honest status: the true Hey Muse detector ships in tv.8 and runs in
WakeService (opt-in, visible indicator, 16 kHz built-in mic). A trained
"Hey Westin Junior" model does not exist yet; the slot and runner path
for it are live. On-panel false-accept rate and CPU draw still need a
real evening of TV audio to measure — watch `triggers`/`peak_score`.
