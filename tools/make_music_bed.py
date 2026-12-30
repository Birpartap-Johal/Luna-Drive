#!/usr/bin/env python3
"""Original Luna Drive welcome background intro (v1.2.7).

Johal wanted the intro part of a song under the welcome voice, in
the premium airline-welcome style of the Ignis reel he shared.
That track is unidentifiable original audio, so this is a fresh
composition in that style -- no lifted audio: layered detuned
pads, soft piano-like arpeggio, gentle sub pulse, stereo reverb.
10 s seamless loop (Cmaj9 - Am9 - Fmaj9 - Gadd9), designed to sit
ducked under the voice and fade out after landing.

Usage: python3 tools/make_music_bed.py [out.wav]
Then:  ffmpeg -i out.wav -codec:a libmp3lame -b:a 96k music_bed.mp3
       base64 -w76 music_bed.mp3 > assets-b64/music_bed.mp3.b64
"""
import sys
import numpy as np
from scipy.io import wavfile
from scipy.signal import fftconvolve

SR = 48000
DUR = 10.0
N = int(SR * DUR)
rng = np.random.default_rng(7)


def midi(m):
    return 440.0 * 2 ** ((m - 69) / 12)


def env(n, attack, release):
    e = np.ones(n)
    a, r = int(attack * SR), int(release * SR)
    if a:
        e[:a] = 0.5 - 0.5 * np.cos(np.pi * np.arange(a) / a)
    if r:
        e[-r:] *= 0.5 + 0.5 * np.cos(np.pi * np.arange(r) / r)
    return e


def pad_note(m, start, dur, gain, pan):
    """Detuned additive pad voice with slow swell, loop-wrapped."""
    n = int(dur * SR)
    t = np.arange(n) / SR
    f = midi(m)
    sig = np.zeros(n)
    for det, g in ((-6, .5), (0, 1.0), (5, .5)):  # cents
        fd = f * 2 ** (det / 1200)
        for harm, hg in ((1, 1.0), (2, .35), (3, .12), (4, .04)):
            sig += g * hg * np.sin(2 * np.pi * fd * harm * t + rng.uniform(0, 6.28))
    # slow breathing so the pad never sits static
    sig *= 0.85 + 0.15 * np.sin(2 * np.pi * 0.11 * t + rng.uniform(0, 6.28))
    sig *= env(n, 1.1, 1.4) * gain
    out = np.zeros((N, 2))
    idx = (int(start * SR) + np.arange(n)) % N
    out[idx, 0] += sig * np.sqrt(1 - pan)
    out[idx, 1] += sig * np.sqrt(pan)
    return out


def pluck(m, start, gain, pan):
    """Soft piano-ish tone: harmonic stack, fast attack, long decay."""
    dur = 2.2
    n = int(dur * SR)
    t = np.arange(n) / SR
    f = midi(m)
    sig = np.zeros(n)
    for harm, hg, dec in ((1, 1.0, 1.6), (2, .45, 1.0), (3, .18, .6),
                          (4, .07, .35), (5, .03, .2)):
        sig += hg * np.sin(2 * np.pi * f * harm * t) * np.exp(-t / dec)
    sig *= env(n, 0.004, 0.25) * gain
    out = np.zeros((N, 2))
    idx = (int(start * SR) + np.arange(n)) % N
    out[idx, 0] += sig * np.sqrt(1 - pan)
    out[idx, 1] += sig * np.sqrt(pan)
    return out


def pulse(m, start, gain):
    """Gentle sub root pulse, felt more than heard."""
    dur = 1.1
    n = int(dur * SR)
    t = np.arange(n) / SR
    sig = np.sin(2 * np.pi * midi(m) * t) * np.exp(-t / 0.45)
    sig *= env(n, 0.01, 0.2) * gain
    out = np.zeros((N, 2))
    idx = (int(start * SR) + np.arange(n)) % N
    out[idx, 0] += sig
    out[idx, 1] += sig
    return out


# Cmaj9, Am9, Fmaj9, Gadd9 -- roots, pad voicings, arpeggio tops
CHORDS = [
    (36, [48, 55, 59, 62, 64], [72, 76, 79, 83]),
    (33, [45, 52, 55, 59, 60], [69, 72, 76, 79]),
    (29, [41, 48, 52, 55, 57], [65, 69, 72, 76]),
    (31, [43, 50, 55, 57, 59], [67, 71, 74, 79]),
]
mix = np.zeros((N, 2))
for i, (root, voicing, arp) in enumerate(CHORDS):
    t0 = i * 2.5
    for j, m in enumerate(voicing):
        mix += pad_note(m, t0 - 0.6, 3.7, 0.055, 0.25 + 0.125 * j)
    mix += pulse(root + 12, t0, 0.16)
    mix += pulse(root + 12, t0 + 1.25, 0.10)
    # sparse rising arpeggio, airline-chime soft, alternating sides
    for j, m in enumerate(arp):
        mix += pluck(m, t0 + 0.35 + j * 0.52, 0.11 - j * 0.012,
                     0.35 if j % 2 == 0 else 0.65)
    mix += pluck(arp[0] + 12, t0 + 2.15, 0.045, 0.5)  # shimmer top

# Stereo reverb: generated exponential-decay noise IR, loop-safe
# by convolving a doubled signal and keeping the middle loop.
ir_len = int(2.4 * SR)
ir = rng.standard_normal((ir_len, 2)) * np.exp(-np.arange(ir_len)[:, None] / (0.55 * SR))
ir *= env(ir_len, 0.005, 0.3)[:, None]
wet = np.stack([fftconvolve(np.concatenate([mix[:, c]] * 3), ir[:, c])
                for c in range(2)], axis=1)
wet = wet[N:2 * N]
mix = mix + wet * 0.16

# Gentle overall swell so the loop point breathes, then master:
# peak -9 dBFS; the player ducks it further under the voice.
mix *= (0.92 + 0.08 * np.sin(2 * np.pi * np.arange(N) / N - np.pi / 2))[:, None]
peak = np.abs(mix).max()
mix *= 10 ** (-9 / 20) / peak
rms = np.sqrt((mix ** 2).mean())
print(f"peak {20*np.log10(np.abs(mix).max()):.1f} dBFS  "
      f"rms {20*np.log10(rms):.1f} dBFS  dur {DUR}s")

out = sys.argv[1] if len(sys.argv) > 1 else "/tmp/music_bed.wav"
wavfile.write(out, SR, (mix * 32767).astype(np.int16))
print("wrote", out)
