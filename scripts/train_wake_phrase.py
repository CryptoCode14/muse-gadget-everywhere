#!/usr/bin/env python3
"""Scaffold for training a custom wake-phrase model (free, synthetic TTS).

Usage:
    python3 scripts/train_wake_phrase.py --phrase "Hey Westin Junior" --out wake-dataset/

What it does now: creates the dataset layout and a manifest of the
positive/negative clips to generate. Clip synthesis uses Piper TTS if
installed (offline, free); without it, the manifest lists the exact
commands to run. Training an openWakeWord-style classifier on the clips
is documented in docs/WAKE-PHRASE.md — this script deliberately does not
pretend to train a model it cannot verify.
"""
import argparse
import json
import pathlib
import shutil
import subprocess
import sys

VOICES = ["en_US-amy-medium", "en_US-joe-medium", "en_GB-alan-medium"]
SPEEDS = [0.85, 1.0, 1.15]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--phrase", required=True, help='e.g. "Hey Westin Junior"')
    parser.add_argument("--out", default="wake-dataset")
    args = parser.parse_args()

    out = pathlib.Path(args.out)
    (out / "positive").mkdir(parents=True, exist_ok=True)
    (out / "negative").mkdir(parents=True, exist_ok=True)
    plan = [
        {"voice": voice, "speed": speed, "text": args.phrase,
         "file": f"positive/{voice}-{speed}.wav"}
        for voice in VOICES for speed in SPEEDS
    ]
    (out / "manifest.json").write_text(json.dumps(
        {"phrase": args.phrase, "positives": plan,
         "negatives": "public speech/noise clips, TV dialogue recordings"},
        indent=2))

    piper = shutil.which("piper")
    if not piper:
        print("Piper TTS not found. Install it (free, offline), then re-run:")
        print("  pip install piper-tts   # plus a voice model per manifest.json")
        print(f"Dataset plan written to {out}/manifest.json")
        return 0
    for clip in plan:
        target = out / clip["file"]
        subprocess.run(
            [piper, "--model", clip["voice"], "--length-scale", str(1 / clip["speed"]),
             "--output_file", str(target)],
            input=clip["text"].encode(), check=True)
        print("wrote", target)
    print("Next: add negatives, train per docs/WAKE-PHRASE.md, export model.pte")
    return 0


if __name__ == "__main__":
    sys.exit(main())
