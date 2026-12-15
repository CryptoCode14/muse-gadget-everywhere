# Wake phrase

The wake phrase is configuration, never hardcoded:

- `tv.wake {action:"get"}` → phrase, opt-in state, detector kind.
- `tv.wake {action:"set", phrase:"Hey Westin Junior", enabled:true}`.
- The setup wizard (step 5) and Settings write the same keys
  (`wake_phrase`, `wake_enabled` in private app settings).

## Detectors

| Phrase | Detector | State |
| --- | --- | --- |
| "Hey Muse" | Upstream SDK model (`hey_muse.pte`) | Ready |
| Anything else | Custom model in `files/wake/model.pte` | `needs_model` until trained |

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

Honest status: the config, slot, and status reporting ship now; a
trained "Hey Westin Junior" model does not exist yet, and the detector
service that consumes the model is the next step after on-TV mic tests
confirm a usable always-on input (built-in vs remote vs Bluetooth).
