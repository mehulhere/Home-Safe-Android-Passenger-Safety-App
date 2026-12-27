#!/usr/bin/env bash
# Run HomeSafe without installing project tooling into the host OS.
set -euo pipefail
cd "$(dirname "$0")"
base="${HOME_SAFE_ISIM:-$HOME/.local/share/home-safe/ios-test}"
if [[ -x "$base/bin/isim" ]]; then
    export PATH="$base/llvm/usr/bin:$base/bin:$PATH"
    export LD_LIBRARY_PATH="$base/llvm/usr/lib64${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
fi
export ISIM_DATA="${ISIM_DATA:-$base/recorder-device}"
mkdir -p "$ISIM_DATA"
isim build -project HomeSafe.xcodeproj -scheme HomeSafe
if [[ "${1:-}" == test ]]; then
    python3 -B test_safety.py
    exec python3 -B test_recorder.py
fi
exec isim run build/HomeSafe.app "$@"
