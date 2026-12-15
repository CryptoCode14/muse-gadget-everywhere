#!/usr/bin/env bash
# One-command developer loop. Usage:
#   scripts/dev.sh build       # debug APK
#   scripts/dev.sh test        # Python unit tests + doc/public checks
#   scripts/dev.sh test-all    # Python + JVM unit + lint (docs/TESTING.md)
#   scripts/dev.sh lint        # Android lint (debug)
#   scripts/dev.sh screenshots # dispatch the emulator screenshot workflow (needs gh auth)
#   scripts/dev.sh release     # dispatch signed release workflow (needs gh auth)
set -euo pipefail
cd "$(dirname "$0")/.."

case "${1:-}" in
  build)
    ./gradlew :app:assembleDebug --no-daemon
    echo "APK: app/build/outputs/apk/debug/app-debug.apk"
    ;;
  test)
    PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
      python3 -m pytest app/src/main/python/androidtv/tests -q
    python3 scripts/check_docs.py
    python3 scripts/check_public.py
    ;;
  test-all)
    PYTHONPATH=vendor/muse-gadget-sdk/linux/src:app/src/main/python \
      python3 -m pytest app/src/main/python/androidtv/tests -q
    python3 scripts/check_docs.py
    python3 scripts/check_public.py
    ./gradlew :app:testDebugUnitTest :app:lintDebug --no-daemon
    ;;
  lint)
    ./gradlew :app:lintDebug --no-daemon
    ;;
  screenshots)
    gh workflow run screenshots.yml
    echo "Watch: gh run watch"
    ;;
  release)
    tag="${2:-v0.5.0-tv.2}"
    gh workflow run release-tv.yml -f tag="$tag"
    echo "Watch: gh run watch"
    ;;
  *)
    grep '^#' "$0" | head -8
    exit 2
    ;;
esac
