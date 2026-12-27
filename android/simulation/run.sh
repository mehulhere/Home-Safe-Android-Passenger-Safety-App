#!/usr/bin/env bash
# Run on a JVM against the same Kotlin classes as the Android debug build.
set -euo pipefail
umask 077
base=$(cd "$(dirname "$0")/.." && pwd)
if [[ $# -lt 2 || $# -gt 4 || (${4:-sensitivity} != sensitivity) || ! ${3:-5} =~ ^([1-9]|1[0-6])$ ]]; then
    echo "Usage: $0 INPUT.gz OUTPUT.csv [workers] [sensitivity]" >&2
    exit 2
fi
if [[ ! -r "$1" || "$1" -ef "$2" ]]; then
    echo "Use a readable pack and a separate result file" >&2
    exit 2
fi
(cd "$base" && ./gradlew --offline --max-workers=2 :app:compileDebugKotlin) >&2
classes="$base/app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
[[ -f "$classes/com/routeguard/app/core/SafetyStateMachine.class" ]]
version=$(sed -nE 's/.*gradle-([0-9.]+)-bin.zip$/\1/p' "$base/gradle/wrapper/gradle-wrapper.properties")
stdlib=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists" -path "*/gradle-$version/lib/kotlin-stdlib-*.jar" -print -quit)
[[ -f "$stdlib" ]] || { echo "Missing Kotlin standard library in the Gradle distribution" >&2; exit 1; }
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac --release 17 -cp "$classes:$stdlib" -d "$out" "$base/simulation/JourneyReplay.java"
java -Xmx1300m -cp "$out:$classes:$stdlib" JourneyReplay "$@"
