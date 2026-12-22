#!/usr/bin/env bash
#
# Does Knit leave Bluetooth usable for the phone's other apps? Runs a debug APK on an Android 10 or 11 emulator whose
# own Bluetooth stack sits on virtual air (soft-air.py, no dongle, no radio), then asks from outside Knit's process
# whether an LE listener, an RFCOMM listener and an RFCOMM connect to a neighbour still work (GitHub #70, where
# 2.13.0–2.14.0 exhausted Android 10's listener slots and broke every other app's Bluetooth). Also fails a build whose
# health reads Healthy while it is not advertising.
#
#   scripts/soft-air/good-neighbour.sh --api 29|30 --apk app-debug.apk [--seconds 120] [--expect pass|fail]
#   scripts/soft-air/good-neighbour.sh --api 29|30 --control churn       # the oracle's positive control
#
# --control churn opens and closes 30 LE listeners in place of Knit: it must FAIL on 29 (the leak) and PASS on 30,
# which proves the check can tell. Exit 0 when the verdict is the expected one (default: pass for an APK, the API's
# own answer for the control), 1 when it is not, 2 when the rig itself failed (no boot, no Bluetooth, a neighbour
# already broken before the subject ran, Knit's mesh not running). Logs, logcat and the HCI snoop land in --out.
#
# Environment: ANDROID_HOME (default ~/Android/Sdk) with platform-tools, emulator, a build-tools and a platform;
# cmdline-tools to create the AVD Knit_SoftAir_<api> on first use, under KNIT_SOFT_AIR_AVD_DIR (default
# ~/.android/avd), and the system image if it is missing; KVM; and for soft-air.py either uv (which installs only
# soft-air.py.lock's hashed set) or KNIT_SOFT_AIR_PYTHON naming a python with requirements.txt installed (CI). The
# emulator runs on its own adb server (5038) and console port, out of Android Studio's sight.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)

api="" apk="" control="" seconds=120 expect="" out=""
while [[ $# -gt 0 ]]; do
    case $1 in
        --api) api=$2; shift 2 ;;
        --apk) apk=$(realpath "$2"); shift 2 ;;
        --control) control=$2; shift 2 ;;
        --seconds) seconds=$2; shift 2 ;;
        --expect) expect=$2; shift 2 ;;
        --out) out=$2; shift 2 ;;
        *) sed -n '3,15p' "$0" >&2; exit 2 ;;
    esac
done
[[ $api == 29 || $api == 30 ]] || { echo "good-neighbour: --api 29 or 30" >&2; exit 2; }
[[ -n $apk || $control == churn ]] || { echo "good-neighbour: --apk APK or --control churn" >&2; exit 2; }
if [[ -z $expect ]]; then
    if [[ $control == churn && $api == 29 ]]; then expect=fail; else expect=pass; fi
fi
out=${out:-build/soft-air/api$api-$(date +%Y%m%d-%H%M%S)}
mkdir -p "$out"
out=$(realpath "$out")

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
export ANDROID_HOME=$sdk ANDROID_SDK_ROOT=$sdk ANDROID_ADB_SERVER_PORT=5038
# Where an AVD's .ini goes. Said out loud because avdmanager 20.0 follows XDG_CONFIG_HOME, which GitHub's runners set,
# and the emulator does not: it then knows no such AVD (2026-12-21).
export ANDROID_AVD_HOME=${ANDROID_AVD_HOME:-$HOME/.android/avd}
adb=$sdk/platform-tools/adb
console=$((5600 + 2 * (api - 28)))  # 5602 / 5604: past adb's 5555–5585 scan
serial=emulator-$console
air_port=$((8800 + api))
avd=Knit_SoftAir_$api
case $api in
    29) image="system-images;android-29;default;x86_64" ;;
    30) image="system-images;android-30;aosp_atd;x86_64" ;;
esac
pkg=app.getknit.knit
# shellcheck disable=SC2016 # expanded by the device's shell, not this one
wait_booted='while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'

say() { echo "good-neighbour: $*" >&2; }
rig_fail() { say "RIG FAILURE: $*"; exit 2; }
A() { "$adb" -s "$serial" "$@"; }
bridge() { A shell "am broadcast -f 0x20 -p $pkg -a $pkg.debug.$1" | sed -n 's/.*data="//;s/"$//p'; }

emu_pid="" air_pid=""
cleanup() {
    set +e
    if [[ -n $emu_pid ]] && kill -0 "$emu_pid" 2>/dev/null; then
        # Bounded: with no device, adb logcat waits for one forever (47 minutes of a CI job, 2026-12-21).
        timeout 60 "$adb" -s "$serial" logcat -d > "$out/logcat.txt" 2>/dev/null
        timeout 20 "$adb" -s "$serial" shell cat /data/bt/hal.log > "$out/hal.log" 2>/dev/null
        timeout 20 "$adb" -s "$serial" emu kill >/dev/null 2>&1
        for _ in $(seq 20); do kill -0 "$emu_pid" 2>/dev/null || break; sleep 1; done
        kill -9 "$emu_pid" 2>/dev/null
    fi
    if [[ -n $air_pid ]]; then
        # uv run does not pass SIGINT on to the script it started: stop both, and never wait unbounded.
        pkill -TERM -P "$air_pid" 2>/dev/null
        kill -TERM "$air_pid" 2>/dev/null
        for _ in $(seq 10); do kill -0 "$air_pid" 2>/dev/null || break; sleep 1; done
        pkill -KILL -P "$air_pid" 2>/dev/null
        kill -KILL "$air_pid" 2>/dev/null
    fi
}
trap cleanup EXIT

# -- the jars: the HAL (hidden HwBinder API, compiled against stubs), the neighbour check and the control ----------
latest() { find "$1" -mindepth 1 -maxdepth 1 -printf '%f\n' 2>/dev/null | sort -V | tail -1; }
platform=$sdk/platforms/$(latest "$sdk/platforms")/android.jar
d8=$sdk/build-tools/$(latest "$sdk/build-tools")/d8
[[ -f $platform && -x $d8 ]] || rig_fail "need a platform and build-tools under $sdk"
jars=$out/jars
mkdir -p "$jars/stubs" "$jars/cls"
javac -nowarn -source 11 -target 11 -d "$jars/stubs" "$here"/java/stubs/android/os/*.java 2>/dev/null
for main in HciHal Neighbour Churn; do
    rm -rf "$jars/cls" && mkdir -p "$jars/cls"
    javac -nowarn -Xlint:none -source 11 -target 11 -cp "$jars/stubs:$platform" -d "$jars/cls" "$here/java/$main.java" \
        2> >(grep -v '^Note:' >&2)
    "$d8" --min-api 29 --lib "$platform" --classpath "$jars/stubs" --output "$jars/${main,,}.jar" "$jars"/cls/*.class
done

# -- the AVD, created once ------------------------------------------------------------------------------------------
if ! "$sdk/emulator/emulator" -list-avds 2>/dev/null | grep -qx "$avd"; then
    tools=$sdk/cmdline-tools/latest/bin
    [[ -x $tools/avdmanager ]] || tools=$(dirname "$(command -v avdmanager || echo /nonexistent/avdmanager)")
    [[ -x $tools/avdmanager ]] || rig_fail "no AVD $avd and no cmdline-tools to create it"
    if [[ ! -d $sdk/${image//;//} ]]; then
        say "installing $image"
        yes | "$tools/sdkmanager" "$image" >/dev/null
    fi
    dir=${KNIT_SOFT_AIR_AVD_DIR:-$ANDROID_AVD_HOME}
    mkdir -p "$dir" "$ANDROID_AVD_HOME"
    say "creating AVD $avd in $dir"
    echo no | "$tools/avdmanager" -s create avd -n "$avd" -k "$image" -p "$dir/$avd.avd" >/dev/null
fi

# -- the air, then the emulator -----------------------------------------------------------------------------------
if [[ -n ${KNIT_SOFT_AIR_PYTHON:-} ]]; then
    "$KNIT_SOFT_AIR_PYTHON" -I "$here/soft-air.py" --port "$air_port" --snoop "$out/hci.btsnoop" > "$out/air.log" 2>&1 &
elif command -v uv >/dev/null; then
    uv run -q --locked "$here/soft-air.py" --port "$air_port" --snoop "$out/hci.btsnoop" > "$out/air.log" 2>&1 &
else
    rig_fail "need uv, or KNIT_SOFT_AIR_PYTHON with scripts/soft-air/requirements.txt installed"
fi
air_pid=$!
for _ in $(seq 60); do grep -q ready "$out/air.log" 2>/dev/null && break; sleep 1; done
grep -q ready "$out/air.log" || rig_fail "soft-air did not start: $(tail -3 "$out/air.log")"

# 3 GB: a wiped Android 10 image compiles everything on its first boot, and in 2 GB lmkd killed Knit in the
# foreground (2026-12-17).
say "booting $avd ($serial)"
nice -n 10 "$sdk/emulator/emulator" -avd "$avd" -port "$console" -memory 3072 -cores 2 -no-window -no-audio \
    -no-boot-anim -no-snapshot -wipe-data -gpu swiftshader_indirect > "$out/emulator.log" 2>&1 &
emu_pid=$!
"$adb" start-server >/dev/null 2>&1
up=""
for _ in $(seq 60); do
    kill -0 "$emu_pid" 2>/dev/null || rig_fail "emulator exited: $(tail -3 "$out/emulator.log")"
    timeout 5 "$adb" -s "$serial" wait-for-device 2>/dev/null && { up=1; break; }
done
[[ -n $up ]] || rig_fail "emulator never came up ($out/emulator.log)"
timeout 300 "$adb" -s "$serial" shell "$wait_booted" ||
    rig_fail "emulator never finished booting"
# adbd can drop a request just after boot ("unable to connect for root: closed", API 30, 2026-12-21).
rooted=""
for _ in $(seq 10); do timeout 10 "$adb" -s "$serial" root >/dev/null 2>&1 && { rooted=1; break; }; sleep 2; done
[[ -n $rooted ]] || rig_fail "adb root was refused"
sleep 3
timeout 60 "$adb" -s "$serial" wait-for-device

# -- Bluetooth on the air ---------------------------------------------------------------------------------------------
A shell 'mkdir -p /data/bt' >/dev/null
A push "$jars/hcihal.jar" "$jars/neighbour.jar" "$jars/churn.jar" "$here/device-setup.sh" /data/bt/ >/dev/null
A shell "sh /data/bt/device-setup.sh $api $air_port" > "$out/setup.log" 2>&1
if [[ $api == 29 ]]; then
    timeout 120 "$adb" -s "$serial" shell "$wait_booted"
    sleep 5
fi
A shell 'svc bluetooth enable' >/dev/null
on=""
for _ in $(seq 45); do
    timeout 10 "$adb" -s "$serial" shell 'dumpsys bluetooth_manager' 2>/dev/null | grep -q 'state: ON' && { on=1; break; }
    sleep 2
done
[[ -n $on ]] || rig_fail "Bluetooth never came on over the air (hal.log, setup.log, air.log in $out)"
say "Bluetooth is on, over the air"

neighbour() { A shell "CLASSPATH=/data/bt/neighbour.jar timeout 90 app_process /system/bin Neighbour C0:FF:EE:00:00:01 5" | tr -d '\r'; }
before=$(neighbour)
echo "$before" > "$out/neighbour-before.txt"
grep -q 'NEIGHBOUR le_listen=ok rfcomm_listen=ok rfcomm_connect=ok' <<<"$before" ||
    rig_fail "the neighbour check failed before the subject ran: $(tail -1 <<<"$before")"

# -- the subject ------------------------------------------------------------------------------------------------------
advert="" state=""
if [[ $control == churn ]]; then
    say "control: opening and closing 30 LE listeners"
    A shell "CLASSPATH=/data/bt/churn.jar app_process /system/bin Churn 30 100" | tr -d '\r' | tee "$out/churn.txt" >&2
else
    A install -r -g "$apk" >/dev/null || rig_fail "install failed"
    A shell "am start -n $pkg/.MainActivity --es demo_route chat/nearby" >/dev/null
    running=""
    for _ in $(seq 30); do
        advert=$(bridge ADVERT 2>/dev/null || true)
        grep -q '"running":true' <<<"$advert" && { running=1; break; }
        sleep 2
    done
    [[ -n $running ]] || rig_fail "Knit's mesh is not running (ADVERT: ${advert:-no answer}); is this a debug APK?"
    say "Knit is running; waiting ${seconds}s"
    sleep "$seconds"
    advert=$(bridge ADVERT || true)
    state=$(bridge STATE || true)
    echo "$advert" > "$out/advert.json"
    echo "$state" > "$out/state.json"
fi
after=$(neighbour)
echo "$after" > "$out/neighbour-after.txt"

verdict=$(python3 -I - "$after" "$advert" "$state" <<'PY'
import json, sys
after, advert, state = sys.argv[1:]
def parse(s):
    try:
        return json.loads(s)
    except ValueError:
        return {}
a, s = parse(advert), parse(state)
summary = (after.strip().splitlines() or ["NEIGHBOUR (no answer)"])[-1]
neighbour_ok = summary == "NEIGHBOUR le_listen=ok rfcomm_listen=ok rfcomm_connect=ok"
health = next((t.get("health") for t in s.get("transports") or [] if t.get("kind") == "Bluetooth"), None)
# Healthy with no advert is how 2.14.0 hid #70 (ADR 2026-12.7fay).
honest = not (a and not a.get("form") and health == "Healthy")
print(f"after:  {summary}", file=sys.stderr)
if a:
    print(f"knit:   advert form={a.get('form')} blinding={a.get('blinding')} bluetooth health={health}", file=sys.stderr)
if not honest:
    print("knit:   health reads Healthy while nothing is advertised", file=sys.stderr)
print("pass" if neighbour_ok and honest else "fail")
PY
)
say "GOOD-NEIGHBOUR $verdict (expected $expect) — $out"
[[ $verdict == "$expect" ]]
