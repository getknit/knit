#!/usr/bin/env bash
#
# Guard Knit's release build against shipping a feature on that is built but not yet turned on in releases.
#
# WHY THIS EXISTS. Post-quantum DM sessions (ADR 2026-11.d97g) are on in debug builds and off in every release-type
# build (release, staging, nonMinifiedRelease) until a later order turns them on there: the pqxdh contract's revision
# 43. app/build.gradle.kts sets the default per build type, with the release block overriding defaultConfig. Delete
# that one line, or flip defaultConfig's, and a release ships the feature on with nothing else failing: every unit
# test runs the debug variant. This reads the BuildConfig the release build generated, so it fails on what the build
# actually produced, whichever line moved.
#
# WHAT IT CHECKS. Each `NAME=value` below against the variant's generated BuildConfig.java. Run it after the variant's
# build, with no `-P` override of these flags (CI passes none). The order that turns post-quantum on in releases
# removes its line here.
#
# Usage: scripts/release-defaults-gate.sh [variant]   (default: release; staging and nonMinifiedRelease work too)
set -euo pipefail

VARIANT="${1:-release}"
BUILD_CONFIG="app/build/generated/source/buildConfig/$VARIANT/app/getknit/knit/BuildConfig.java"
[ -f "$BUILD_CONFIG" ] || { echo "release-defaults-gate: no BuildConfig at $BUILD_CONFIG (build the $VARIANT variant first)" >&2; exit 2; }

EXPECTED=(
  "POST_QUANTUM=false" # the pqxdh contract's revision 43: built, on in a later release
)

failed=0
for pair in "${EXPECTED[@]}"; do
  name="${pair%%=*}"
  want="${pair#*=}"
  got="$(sed -n "s/.*public static final boolean $name = \(true\|false\);.*/\1/p" "$BUILD_CONFIG")"
  if [ "$got" != "$want" ]; then
    echo "release-defaults-gate: $VARIANT builds $name=${got:-<missing>}, expected $want" >&2
    failed=1
  fi
done
[ "$failed" -eq 0 ] && echo "release-defaults-gate: $VARIANT defaults clean (${#EXPECTED[@]} checked)"
exit "$failed"
