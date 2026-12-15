#!/usr/bin/env python3
"""Generate Knit's own sounds: messages, mentions, the open-to-chat cue, the call ring and the talk button's cues.

    python3 scripts/gen-notification-sound.py

All of them land in `app/src/main/res/raw/`. Needs numpy, scipy and an ffmpeg built with libvorbis. The committed
files are what ships; this script is their source, so change a sound here and regenerate, never edit a file by
hand (ADR 2026-10.xukf).

**The message sound.** Morse K, dah-dit-dah, the radio operator's "over, go ahead": three felt-mallet notes on a
55 ms unit (A5 held 165 ms, E5 held 55 ms, then C#6 left to ring), about 1.2 s with the tail. The rhythm is the
sound's identity, the part that still reads through a phone speaker or across a room. The felt timbre (a
marimba-like bar's partials, the overtones dying fast) and the 7 kHz ceiling are what keep it soft: its energy
sits around 1.1 kHz, where a phone speaker is at its best, with next to none above 5 kHz.

**The mention.** The message sound, then a high A6 pip answering it, "over, you": 1.5 s. It is still the K, so it
still reads as Knit, and the pip an octave above the K's root is what sets it apart from a message in the same
room.

**The open-to-chat cue.** Someone nearby says they are open to chat, so there is nothing to read: no K rhythm,
just a slow rising arpeggio on the home chord (A5, C#6, E6), like someone stepping in. 1.4 s.

**The ring.** A music-box line on the same felt with a little more octave in it, built on the K: the motif, a
turn around it, then the same shape a step up resolving home on A5, 4.6 s. The file is one loop with its pause
inside, because an insistent call notification plays it over and over; whatever rings past the loop point is
folded back onto its start, so the seam is silent.

**The talk button's cues** (GitHub #71, ADR 2026-12.9f2t). Ten short ones, `knit_ptt_*`, heard from a pocket: the
microphone opening is "Go", a short-long step up to A5 that is over within 0.2 s because the microphone waits for
it; nothing to talk to is "Not now", two low muted taps; a note sent is the message's K at about twice the speed; and
a disarm is the open-to-chat chord backwards. Up means open, down means closed. They are WAVs, 24 kHz mono 16-bit,
so `PttCuePlayer` hands the samples to the speaker with no decoder between a press and its tone.

**Loudness.** Integrated loudness (ITU-R BS.1770, measured here): -16 LUFS for the message and the mention, the
message's peak near -5 dBFS, on purpose quieter than most notification sounds; -19 LUFS for the open-to-chat
cue, a nudge rather than a message; -13 LUFS for the ring over three loops, since a call has
to reach the next room. A button cue is shorter than one gated block, so its loudest 400 ms is what is measured: -14
LUFS for the microphone opening down to -19 for the button connecting. Raise a target a few dB if it gets missed.

**Reproducible.** The noise in the mallet's contact and the room is drawn from a fixed seed per sound (the one
its auditioned take was rendered with), and ffmpeg runs bit-exact, so the same numpy, scipy and ffmpeg give the
same bytes. Other versions may differ in the last bits, which is why the output is committed.
"""

import argparse
import os
import subprocess
import sys
import tempfile

import numpy as np
from scipy.io import wavfile
from scipy.signal import butter, fftconvolve, lfilter, resample_poly, sosfilt

SR = 48_000
OUT_DIR = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "raw")

# A soft felt mallet on a marimba-like bar: (partial ratio, amplitude, decay as a fraction of the note's tau).
FELT = [(1.0, 1.0, 1.0), (2.0, 0.07, 0.5), (3.93, 0.16, 0.22), (9.6, 0.025, 0.08)]
# The same felt with more octave and a third partial: the ring's, for presence in a pocket.
BRIGHT_FELT = [(1.0, 1.0, 1.0), (2.0, 0.16, 0.55), (3.0, 0.05, 0.35), (3.93, 0.18, 0.25), (9.6, 0.03, 0.08)]
# The felt with its overtones all but gone: a hand resting on the bar, the button cues' "no".
MUTED_FELT = [(1.0, 1.0, 1.0), (2.0, 0.10, 0.4), (3.93, 0.06, 0.12)]

A4, CS5 = 440.0, 554.37
E5, FS5, A5, B5, CS6, D6, E6, FS6, A6 = 659.26, 739.99, 880.0, 987.77, 1108.73, 1174.66, 1318.51, 1479.98, 1760.0


def note(rng, freq, tau, gain, gate=None, timbre=FELT, length=1.4):
    """One struck note. `gate` damps it after that many seconds, which is how a dah outlasts a dit."""
    t = np.arange(int(length * SR)) / SR
    phase = 2 * np.pi * np.cumsum(np.full_like(t, freq)) / SR
    out = np.zeros_like(t)
    for ratio, amp, decay in timbre:
        out += amp * np.sin(ratio * phase) * np.exp(-t / (tau * decay))
    env = 0.5 - 0.5 * np.cos(np.pi * np.clip(t / 0.004, 0, 1))
    if gate is not None:
        env *= np.where(t < gate, 1.0, np.exp(-(t - gate) / 0.022))
    # The felt's contact: a few ms of band-limited noise, about 32 dB under the tone.
    n = int(0.006 * SR)
    tick = rng.standard_normal(n) * np.hanning(n) * 0.025
    out[:n] += sosfilt(butter(2, [1800, 4200], "bandpass", fs=SR, output="sos"), tick)
    return gain * out * env


def place(events, length):
    buf = np.zeros(length)
    for onset, sig in events:
        i = int(onset * SR)
        seg = sig[: len(buf) - i]
        buf[i : i + len(seg)] += seg
    return buf


def room(rng, buf):
    """A small soft room, 10 % wet, then the 320 Hz to 7 kHz band a phone speaker plays."""
    ir_t = np.arange(int(0.45 * SR)) / SR
    ir = rng.standard_normal(len(ir_t)) * np.exp(-ir_t / 0.09)
    ir = sosfilt(butter(2, 4500, fs=SR, output="sos"), ir)
    ir /= np.sqrt(np.sum(ir**2))
    wet = fftconvolve(buf, ir)[: len(buf)]
    buf = buf + 0.10 * wet / (np.max(np.abs(wet)) + 1e-9) * np.max(np.abs(buf))
    buf = sosfilt(butter(2, 320, "highpass", fs=SR, output="sos"), buf)
    return sosfilt(butter(2, 7000, fs=SR, output="sos"), buf)


def message():
    rng = np.random.default_rng(3353598296)
    events = [
        (0.000, note(rng, A5, 0.30, 0.85, gate=0.165)),  # dah
        (0.220, note(rng, E5, 0.30, 0.60, gate=0.055)),  # dit
        (0.330, note(rng, CS6, 0.34, 1.00)),  # dah, left to ring
    ]
    buf = room(rng, place(events, int((0.330 + 0.9) * SR)))
    fade = int(0.08 * SR)
    buf[-fade:] *= np.linspace(1, 0, fade) ** 2
    return buf / np.max(np.abs(buf))


def fade_out(buf):
    fade = int(0.08 * SR)
    buf[-fade:] *= np.linspace(1, 0, fade) ** 2
    return buf / np.max(np.abs(buf))


def mention():
    rng = np.random.default_rng(13)
    events = [
        (0.000, note(rng, A5, 0.30, 0.85, gate=0.165)),  # the message's K
        (0.220, note(rng, E5, 0.30, 0.60, gate=0.055)),
        (0.330, note(rng, CS6, 0.34, 1.00)),
        (0.620, note(rng, A6, 0.22, 0.75)),  # the pip: "you"
    ]
    return fade_out(room(rng, place(events, int(1.5 * SR))))


def open_to_chat():
    rng = np.random.default_rng(22)
    events = [
        (0.00, note(rng, A5, 0.30, 0.60)),
        (0.16, note(rng, CS6, 0.30, 0.70)),
        (0.32, note(rng, E6, 0.45, 0.90)),
    ]
    return fade_out(room(rng, place(events, int(1.4 * SR))))


def ring():
    rng = np.random.default_rng(2028935855)
    step = 0.15
    # (step, pitch, length in steps, gain): the K and a turn round it, then the same shape a step up, home on A5.
    line = [
        (0, A5, 2, 0.90), (2, E5, 1, 0.60), (3, CS6, 2, 0.85), (5, E6, 1, 0.80), (6, CS6, 1, 0.65), (7, B5, 1, 0.60),
        (8, A5, 3, 0.85), (12, B5, 2, 0.80), (14, FS5, 1, 0.60), (15, D6, 2, 0.85), (17, FS6, 1, 0.80),
        (18, E6, 1, 0.65), (19, CS6, 1, 0.60), (20, A5, 4, 1.00),
    ]
    events = [
        (s * step, note(rng, f, 0.18 * d + 0.12, g, gate=d * step * 0.9, timbre=BRIGHT_FELT, length=1.6))
        for s, f, d, g in line
    ]
    n = int(4.6 * SR)
    buf = room(rng, place(events, n + 2 * SR))
    out = buf[:n].copy()
    out[: len(buf) - n] += buf[n:]  # fold the tail onto the start: a seamless loop
    return out / np.max(np.abs(out))


# file name, title tag, render, target LUFS, how many copies the loudness is measured over
SOUNDS = [
    ("knit.ogg", "Knit", message, -16.0, 1),
    ("knit_mention.ogg", "Knit mention", mention, -16.0, 1),
    ("knit_open_to_chat.ogg", "Knit open to chat", open_to_chat, -19.0, 1),
    ("knit_ring.ogg", "Knit ring", ring, -13.0, 3),
]


def k_weighted(x):
    """A mono 48 kHz signal through ITU-R BS.1770-4's K-weighting."""
    shelf = ([1.53512485958697, -2.69169618940638, 1.19839281085285], [1.0, -1.69065929318241, 0.73248077421585])
    high_pass = ([1.0, -2.0, 1.0], [1.0, -1.99004745483398, 0.99007225036621])
    return lfilter(*high_pass, lfilter(*shelf, x))


def loudness(x):
    """Integrated loudness of a mono 48 kHz signal, ITU-R BS.1770-4 (K-weighting, 400 ms blocks, both gates)."""
    y = k_weighted(x)
    size, step = int(0.4 * SR), int(0.1 * SR)
    power = np.array([np.mean(y[i : i + size] ** 2) for i in range(0, len(y) - size + 1, step)])
    block = -0.691 + 10 * np.log10(power + 1e-20)
    power = power[block > -70]
    relative = -0.691 + 10 * np.log10(np.mean(power)) - 10
    power = power[-0.691 + 10 * np.log10(power) > relative]
    return -0.691 + 10 * np.log10(np.mean(power))


def momentary(x):
    """The loudest 400 ms of a sound that may be shorter than that, BS.1770 K-weighted and ungated."""
    size = int(0.4 * SR)
    power = np.cumsum(np.concatenate([[0], k_weighted(np.concatenate([np.zeros(size), x, np.zeros(size)])) ** 2]))
    return -0.691 + 10 * np.log10(np.max(power[size:] - power[:-size]) / size + 1e-20)


PTT_RATE = 24_000

# The talk button's cues, one per `PttCue`: seed, seconds, target loudness (the loudest 400 ms), and the notes as
# (onset, pitch, tau, gain, gate or None to ring, timbre). The seeds are the ones the auditioned takes were made with.
PTT_CUES = {
    "start": (7100, 0.20, -14.0, [(0, E5, 0.25, 0.75, 0.050, BRIGHT_FELT), (0.065, A5, 0.30, 1, 0.105, BRIGHT_FELT)]),
    "nothing": (7104, 0.38, -18.0, [(0, CS5, 0.10, 1, 0.070, MUTED_FELT), (0.140, CS5, 0.11, 0.85, 0.090, MUTED_FELT)]),
    "connected": (7108, 0.55, -19.0, [(0, A5, 0.18, 0.7, 0.080, FELT), (0.110, E6, 0.22, 1, None, FELT)]),
    "sent": (7109, 0.50, -16.0, [
        (0, A5, 0.22, 0.85, 0.085, FELT), (0.112, E5, 0.20, 0.6, 0.030, FELT), (0.168, CS6, 0.18, 1, None, FELT),
    ]),
    "capped": (7110, 0.55, -15.0, [
        (0, A6, 0.12, 0.8, 0.050, BRIGHT_FELT), (0.100, A6, 0.12, 0.8, 0.050, BRIGHT_FELT),
        (0.200, CS6, 0.18, 1, None, BRIGHT_FELT),
    ]),
    "too_short": (7111, 0.18, -18.0, [(0, E5, 0.10, 1, 0.060, MUTED_FELT)]),
    "cancelled": (7112, 0.38, -18.0, [(0, A5, 0.15, 0.9, 0.070, FELT), (0.100, E5, 0.12, 1, 0.120, MUTED_FELT)]),
    "link_lost": (7113, 0.75, -15.0, [
        (0, E6, 0.18, 0.9, 0.070, BRIGHT_FELT), (0.095, A5, 0.18, 1, 0.090, BRIGHT_FELT),
        (0.300, E6, 0.18, 0.7, 0.070, BRIGHT_FELT), (0.395, A5, 0.18, 0.9, None, BRIGHT_FELT),
    ]),
    "failed": (7114, 0.75, -17.0, [
        (0, E5, 0.18, 0.9, 0.100, FELT), (0.140, CS5, 0.18, 0.95, 0.100, FELT), (0.280, A4, 0.20, 1, None, FELT),
    ]),
    "disarmed": (7115, 1.10, -16.0, [
        (0, E6, 0.26, 0.8, None, FELT), (0.150, CS6, 0.26, 0.85, None, FELT), (0.300, A5, 0.30, 1, None, FELT),
    ]),
}


def ptt_cue(seed, secs, target, notes):
    rng = np.random.default_rng(seed)
    events = [(at, note(rng, f, tau, gain, gate=gate, timbre=timbre)) for at, f, tau, gain, gate, timbre in notes]
    buf = room(rng, place(events, int(secs * SR)))
    fade = int(min(0.08, secs * 0.25) * SR)
    buf[-fade:] *= np.linspace(1, 0, fade) ** 2
    buf *= 10 ** ((target - momentary(buf)) / 20)
    # The shortest cue reaches full scale at its target: a hair quieter beats clipped.
    return buf * min(1.0, 10 ** (-1.0 / 20) / np.max(np.abs(buf)))


def write_ptt_cues(out_dir):
    for cue, (seed, secs, target, notes) in PTT_CUES.items():
        sig = ptt_cue(seed, secs, target, notes)
        out = os.path.abspath(os.path.join(out_dir, f"knit_ptt_{cue}.wav"))
        # The sounds are band-limited to 7 kHz, so half the rate loses nothing.
        pcm = np.clip(np.round(resample_poly(sig, 1, SR // PTT_RATE) * 32767), -32767, 32767).astype("<i2")
        wavfile.write(out, PTT_RATE, pcm)
        print(f"{os.path.relpath(out)}: {secs:.2f} s, {momentary(sig):.1f} LUFS at its loudest, "
              f"peak {20 * np.log10(np.max(np.abs(pcm)) / 32768):.1f} dBFS")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--out-dir", default=OUT_DIR, help="where to write the sounds (default: the app's res/raw)")
    args = parser.parse_args()

    for name, title, render, target, copies in SOUNDS:
        sig = render()
        sig *= 10 ** ((target - loudness(np.tile(sig, copies))) / 20)
        peak = 20 * np.log10(np.max(np.abs(sig)))
        if peak > -1.0:
            sys.exit(f"{name}: peak {peak:.1f} dBFS would clip after encoding; lower its target")
        out = os.path.abspath(os.path.join(args.out_dir, name))
        with tempfile.TemporaryDirectory() as tmp:
            wav = os.path.join(tmp, "sound.wav")
            wavfile.write(wav, SR, sig.astype(np.float32))
            subprocess.run(
                ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", wav, "-map_metadata", "-1",
                 "-metadata", f"title={title}", "-c:a", "libvorbis", "-q:a", "5",
                 "-fflags", "+bitexact", "-flags:a", "+bitexact", out],
                check=True,
            )
        print(f"{os.path.relpath(out)}: {len(sig) / SR:.2f} s, {loudness(np.tile(sig, copies)):.1f} LUFS, "
              f"peak {peak:.1f} dBFS")
    write_ptt_cues(args.out_dir)


if __name__ == "__main__":
    main()
