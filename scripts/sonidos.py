#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Makes Corte's sound effects out of nothing but arithmetic, so there is no
recording in them and nobody to ask: they are the app's, free for any use.

    python3 scripts/sonidos.py android-native/app/src/main/assets/sonidos

Needs numpy. The files are kept in the repository; this is how they came to be.
"""
import sys, wave
from pathlib import Path
import numpy as np

R = 44100
rng = np.random.default_rng(7)
def t(s): return np.arange(int(R * s)) / R
def noise(s): return rng.standard_normal(int(R * s))
def decay(s, tau): return np.exp(-t(s) / tau)
def sweep(f0, f1, s, curve=1.0):
    f = f0 * (f1 / f0) ** ((t(s) / s) ** curve)
    return np.sin(2 * np.pi * np.cumsum(f) / R)
def band(x, lo, hi):
    """Between two frequencies, the edges rolled off."""
    X = np.fft.rfft(x); f = np.fft.rfftfreq(len(x), 1 / R)
    return np.fft.irfft(X / (1 + (lo / np.maximum(f, 1)) ** 4) / (1 + (f / hi) ** 4), len(x))
def moving(x, centre, width=0.6):
    """Noise through a band whose centre moves: a piece at a time, overlapped."""
    n = 1024; w = np.hanning(n); out = np.zeros(len(x) + n)
    for i in range(0, len(x) - n, n // 4):
        c = centre[i + n // 2]
        out[i:i + n] += band(x[i:i + n] * w, c * (1 - width / 2), c * (1 + width / 2)) * w
    return out[:len(x)]
def mix(*parts):
    n = max(int(R * at) + len(x) for at, x in parts); out = np.zeros(n)
    for at, x in parts: out[int(R * at):int(R * at) + len(x)] += x
    return out
def room(x, size=0.5, wet=0.25):
    tail = noise(size) * decay(size, size / 5); tail /= np.sqrt((tail ** 2).sum())
    n = len(x) + len(tail); y = np.fft.irfft(np.fft.rfft(x, n) * np.fft.rfft(tail, n), n)
    return np.pad(x, (0, len(tail))) + wet * y
def bell(f, s, tau, parts=((1, 1), (2.76, .5), (5.4, .25), (8.9, .12))):
    return sum(a * np.sin(2 * np.pi * f * k * t(s)) * decay(s, tau / k ** .6) for k, a in parts)
def whoosh(s, low, high, peak=0.55):
    u = t(s) / s; shape = np.where(u < peak, (u / peak) ** 2.2, ((1 - u) / (1 - peak)) ** 1.6)
    return moving(noise(s), low * (high / low) ** np.sin(np.pi * np.clip(u / (2 * peak), 0, 1)), 0.9) * shape

S = {
    "golpe": mix((0, sweep(160, 42, .5, .35) * decay(.5, .12)), (0, band(noise(.06), 300, 5000) * decay(.06, .012) * .5)),
    "golpe-seco": mix((0, sweep(240, 90, .18, .4) * decay(.18, .04)), (0, band(noise(.05), 800, 7000) * decay(.05, .01) * .6)),
    "impacto": room(mix((0, sweep(150, 36, 1.6, .4) * decay(1.6, .5) * 1.2), (0, band(noise(.5), 60, 2500) * decay(.5, .09) * .5)), 1.2, .5),
    "pop": sweep(380, 1150, .09, .7) * np.sin(np.pi * t(.09) / .09) ** .6,
    "burbuja": mix((0, sweep(320, 900, .08) * np.hanning(len(t(.08)))), (.09, sweep(480, 1400, .07) * np.hanning(len(t(.07))) * .8)),
    "clic": mix((0, band(noise(.012), 2000, 9000) * decay(.012, .002)), (.035, band(noise(.01), 2500, 10000) * decay(.01, .002) * .6)),
    "tecla": mix((0, band(noise(.03), 1200, 6000) * decay(.03, .005)), (0, np.sin(2 * np.pi * 190 * t(.04)) * decay(.04, .01) * .5), (.06, band(noise(.02), 1500, 7000) * decay(.02, .004) * .4)),
    "camara": mix((0, band(noise(.03), 1500, 9000) * decay(.03, .006)), (.02, band(noise(.07), 900, 5000) * decay(.07, .02) * .5), (.1, band(noise(.035), 1300, 8000) * decay(.035, .007) * .9)),
    "silbido": whoosh(.55, 350, 2600),
    "silbido-rapido": whoosh(.26, 700, 4200, .45),
    "silbido-grave": whoosh(.9, 120, 900),
    "subida": (moving(noise(2.2), 250 * 24 ** (t(2.2) / 2.2), .8) * 2 + .35 * sweep(110, 880, 2.2)) * (t(2.2) / 2.2) ** 2,
    "bajada": (.6 * sweep(700, 60, 1.1, .7) + .5 * moving(noise(1.1), 3000 * .05 ** (t(1.1) / 1.1))) * decay(1.1, .5) * np.minimum(1, t(1.1) / .01),
    "campana": room(bell(1318.5, 1.6, .45), .8, .15),
    "exito": room(mix((0, bell(784, .5, .18)), (.11, bell(988, .5, .18)), (.22, bell(1318.5, 1.1, .35))), .7, .15),
    "error": mix(*[(at, np.sign(np.sin(2 * np.pi * 150 * t(.17))) * .5 * np.hanning(len(t(.17))) ** .3 + .3 * np.sin(2 * np.pi * 75 * t(.17)) * np.hanning(len(t(.17))) ** .3) for at in (0, .22)]),
    "fallo-digital": mix(*[(i * .045, np.sign(np.sin(2 * np.pi * f * t(d))) * np.round(noise(d) * 1.2) * .4 * np.hanning(len(t(d))) ** .2) for i, (f, d) in enumerate([(220, .04), (1800, .02), (90, .05), (2600, .015), (640, .04), (120, .06), (3100, .02), (400, .05)])]),
    "latido": mix((0, sweep(150, 65, .16) * np.hanning(len(t(.16)))), (.24, sweep(130, 60, .2) * np.hanning(len(t(.2))) * .75)),
}

if __name__ == "__main__":
    out = Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
    for name, x in S.items():
        x = x - x.mean(); x = x / np.abs(x).max() * .84
        n = int(R * .004); x[:n // 4] *= np.linspace(0, 1, n // 4); x[-n:] *= np.linspace(1, 0, n)
        with wave.open(str(out / f"{name}.wav"), "w") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(R); w.writeframes((x * 32767).astype("<i2").tobytes())
        # how it is spread: seconds, where it is loudest, its middle frequency
        X = np.abs(np.fft.rfft(x)) ** 2; f = np.fft.rfftfreq(len(x), 1 / R)
        print(f"{name:16} {len(x) / R:5.2f} s  peak at {np.abs(x).argmax() / R:4.2f}  rms {20 * np.log10(np.sqrt((x ** 2).mean())):6.1f} dB  centre {(X * f).sum() / X.sum():6.0f} Hz")
