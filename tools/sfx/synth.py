"""
Checksum's sound set, synthesised from nothing: no samples, no third-party audio, so
nothing to license or credit. Run it and it writes the app's sounds into
android/app/src/main/res/raw/:

    python tools/sfx/synth.py

Design
------
Sounds mark outcomes, never ordinary taps (haptics cover those, privately). Six of them:

  launch   the boot animation's score, timed to its keyframes (see Launch.kt)
  saved    an expense saved: the brand's two-note "check" motif, B5 -> E6
  settled  a payment recorded: the motif opened into a full rising arpeggio, with a glint
  synced   a sync you started worked: two soft notes answering each other
  error    something you did failed: two muted notes falling a minor third
  deleted  something removed for good: a short soft swoop down, no alarm

They share one voice, a two-operator FM "tine" (the glassy electric-piano timbre), one key
(E major) and one small room (a Schroeder reverb), so they read as a family. The launch
ends on the same two notes "saved" plays: the first thing you hear in the app is the
sound of a sum checking out.

Everything is kept short, soft-attacked and mid-high in pitch: audible to you, not to the
room. Loudness is set again at playback (SoundManager), under the phone's own volume.
"""
import math
import os
import random
import struct
import wave

SR = 44100
TAU = 2 * math.pi

# E major, the notes used
B3, E4, Gs4, B4 = 246.94, 329.63, 415.30, 493.88
E5, Gs5, B5 = 659.26, 830.61, 987.77
E6, Gs6, B6 = 1318.51, 1661.22, 1975.53
G4, E4_ = 392.00, 329.63


def silence(sec):
    return [0.0] * int(sec * SR)


def tine(f, dur, *, ratio=1.0, index=1.8, index_tau=0.06, amp_tau=0.35, attack=0.003, detune=0.0015, bright=0.0):
    """Two-operator FM: a sine whose phase is pushed by another sine. A large, quickly
    fading modulation gives the glassy strike; what's left rings like a struck tine.
    A second voice a hair sharp adds warmth; [bright] adds an inharmonic glint on top."""
    n = int(dur * SR)
    out = [0.0] * n
    a_n = max(1, int(attack * SR))
    for i in range(n):
        t = i / SR
        env = (i / a_n if i < a_n else 1.0) * math.exp(-t / amp_tau)
        ix = index * math.exp(-t / index_tau)
        v = math.sin(TAU * f * t + ix * math.sin(TAU * f * ratio * t))
        v += 0.5 * math.sin(TAU * f * (1 + detune) * t + ix * 0.8 * math.sin(TAU * f * (1 + detune) * ratio * t))
        if bright:
            v += bright * math.exp(-t / 0.03) * math.sin(TAU * f * 3.5 * t + 1.2 * math.sin(TAU * f * 7.0 * t))
        out[i] = v * env / 1.5
    return out


def boom(dur, *, f_hi=95.0, f_lo=44.0, pitch_tau=0.045, amp_tau=0.22):
    """A soft, deep thump: a sine dropping fast in pitch. Felt more than heard."""
    n = int(dur * SR)
    out = [0.0] * n
    ph = 0.0
    for i in range(n):
        t = i / SR
        f = f_lo + (f_hi - f_lo) * math.exp(-t / pitch_tau)
        ph += TAU * f / SR
        out[i] = math.sin(ph) * min(1.0, i / (0.004 * SR)) * math.exp(-t / amp_tau)
    return out


def air(dur, *, cut_from, cut_to, seed=0, amp=None):
    """Noise through a one-pole low-pass whose cutoff glides: a breath, a swell, a swoop.
    [amp] maps 0..1 progress to loudness."""
    rnd = random.Random(seed)
    n = int(dur * SR)
    out = [0.0] * n
    y = 0.0
    for i in range(n):
        p = i / n
        fc = cut_from * (cut_to / cut_from) ** p
        a = math.exp(-TAU * fc / SR)
        y = (1 - a) * rnd.uniform(-1, 1) + a * y
        out[i] = y * (amp(p) if amp else 1.0)
    return out


def pad(freqs, dur, *, rise, fall_at, fall):
    """Sustained soft sines: a slow chord that swells in and fades."""
    n = int(dur * SR)
    out = [0.0] * n
    for i in range(n):
        t = i / SR
        g = min(1.0, t / rise) if t < fall_at else max(0.0, 1 - (t - fall_at) / fall)
        g = g * g * (3 - 2 * g)  # smoothstep: no corners in the swell
        v = sum(math.sin(TAU * f * t + k) for k, f in enumerate(freqs)) / len(freqs)
        out[i] = v * g
    return out


def place(dst, src, at, gain=1.0):
    start = int(at * SR)
    if start + len(src) > len(dst):
        dst.extend([0.0] * (start + len(src) - len(dst)))
    for i, v in enumerate(src):
        dst[start + i] += v * gain
    return dst


class Room:
    """A small Schroeder reverb: four damped combs in parallel, two all-passes in series.
    Just enough space that the sounds stop feeling like test tones."""

    def __init__(self, size=1.0, feedback=0.76, damp=0.35):
        self.combs = [int(ms * size * SR / 1000) for ms in (29.7, 37.1, 41.1, 43.7)]
        self.aps = [int(ms * SR / 1000) for ms in (5.0, 1.7)]
        self.fb, self.damp = feedback, damp

    def __call__(self, x, wet=0.18, tail=0.6):
        x = x + silence(tail)
        n = len(x)
        acc = [0.0] * n
        for d in self.combs:
            buf = [0.0] * d
            j = 0
            lp = 0.0
            for i in range(n):
                o = buf[j]
                lp = o * (1 - self.damp) + lp * self.damp
                buf[j] = x[i] + lp * self.fb
                acc[i] += o
                j = (j + 1) % d
        y = [v / len(self.combs) for v in acc]
        for d in self.aps:
            buf = [0.0] * d
            j = 0
            g = 0.7
            out = [0.0] * n
            for i in range(n):
                b = buf[j]
                v = y[i] + b * g
                out[i] = b - v * g
                buf[j] = v
                j = (j + 1) % d
            y = out
        return [dry + wet * w for dry, w in zip(x, y)]


def finish(x, *, peak=0.89, fade_ms=30, floor_db=-60):
    """Trim the inaudible tail, fade both ends, normalise."""
    m = max(abs(v) for v in x) or 1.0
    floor = m * 10 ** (floor_db / 20)
    end = len(x)
    while end > 0 and abs(x[end - 1]) < floor:
        end -= 1
    x = x[: min(len(x), end + int(0.01 * SR))]
    k = int(fade_ms / 1000 * SR)
    for i in range(min(k, len(x))):
        x[-1 - i] *= i / k
    for i in range(min(int(0.002 * SR), len(x))):
        x[i] *= i / (0.002 * SR)
    m = max(abs(v) for v in x) or 1.0
    return [v * peak / m for v in x]


def write(name, x):
    here = os.path.dirname(os.path.abspath(__file__))
    out = os.path.normpath(os.path.join(here, "..", "..", "android", "app", "src", "main", "res", "raw", f"sfx_{name}.wav"))
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with wave.open(out, "w") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(b"".join(struct.pack("<h", max(-32768, min(32767, int(v * 32767)))) for v in x))
    print(f"{name:8s} {len(x) / SR:5.2f}s  {os.path.getsize(out) // 1024:4d} KB  {out}")


room = Room()


def check_motif(x, at, gain=1.0):
    """The brand's two notes: B5, then E6 a beat later. Rising a fourth: settled, done."""
    place(x, tine(B5, 0.5, index=1.6, amp_tau=0.22, bright=0.15), at, 0.55 * gain)
    place(x, tine(E6, 0.9, index=1.8, amp_tau=0.38, bright=0.2), at + 0.095, 0.62 * gain)
    return x


def make_saved():
    write("saved", finish(room(check_motif([], 0.0), wet=0.16, tail=0.5)))


def make_settled():
    # the motif opened out: E5 G#5 B5 E6 rising, then a high glint, like a coin catching light
    x = []
    for k, (f, g) in enumerate([(E5, 0.42), (Gs5, 0.44), (B5, 0.48), (E6, 0.6)]):
        place(x, tine(f, 0.9, index=1.7, amp_tau=0.3 + 0.08 * k, bright=0.15), 0.07 * k, g)
    place(x, tine(B6, 0.5, ratio=3.5, index=1.1, index_tau=0.03, amp_tau=0.12), 0.30, 0.16)
    place(x, tine(E6 * 2, 0.4, ratio=3.5, index=0.9, index_tau=0.02, amp_tau=0.08), 0.34, 0.1)
    write("settled", finish(room(x, wet=0.2, tail=0.7)))


def make_synced():
    # one phone, then the other answering a fifth up: softer and rounder than "saved"
    x = []
    place(x, tine(E5, 0.45, index=1.0, amp_tau=0.16), 0.0, 0.5)
    place(x, tine(B5, 0.6, index=1.1, amp_tau=0.22), 0.11, 0.5)
    write("synced", finish(room(x, wet=0.16, tail=0.45)))


def make_error():
    # two muted notes falling a minor third: "not quite". Low index = little glass, no edge
    x = []
    place(x, tine(G4, 0.35, index=0.7, index_tau=0.03, amp_tau=0.09, attack=0.004), 0.0, 0.62)
    place(x, tine(E4_, 0.45, index=0.7, index_tau=0.03, amp_tau=0.12, attack=0.004), 0.12, 0.62)
    write("error", finish(room(x, wet=0.1, tail=0.3)))


def make_deleted():
    # a soft swoop down (breath through a closing filter) over a low, muted note
    x = air(0.26, cut_from=5200, cut_to=420, seed=7, amp=lambda p: math.sin(math.pi * min(1.0, p * 1.4)) ** 1.5)
    place(x, tine(B3, 0.4, index=0.6, index_tau=0.03, amp_tau=0.1, attack=0.006), 0.05, 0.5)
    write("deleted", finish(room(x, wet=0.12, tail=0.35)))


def make_launch():
    """Scored to Launch.kt's clock (ms):
       0-1350  glyphs orbit and spiral into the seam: a breath and a low chord swell in
       1350    flash: the swell pulls back for a beat
       1430    the halves flip colour, a white shockwave floods out: a deep soft bloom
       1475    the halves split on a blade of light, sparks fly: glass sparkles
       1950    "sum" turns emerald: the check motif, B5 -> E6
    """
    x = silence(3.2)
    # the swell: air rising and a quiet E chord, both pulling back just before the hit
    place(x, air(1.4, cut_from=300, cut_to=3800, seed=3, amp=lambda p: (p ** 2.2) * (1 - max(0.0, (p - 0.94) / 0.06))), 0.0, 0.22)
    place(x, pad([E4 / 2, B3, E4], 1.42, rise=1.25, fall_at=1.33, fall=0.09), 0.0, 0.16)
    # the bloom: a felt thump, a wide E major chord struck at once, a puff of air
    place(x, boom(0.9), 1.43, 0.55)
    for f, g in [(E4, 0.22), (Gs4, 0.18), (B4, 0.2), (E5, 0.18)]:
        place(x, tine(f, 1.6, index=1.4, index_tau=0.05, amp_tau=0.55), 1.43, g)
    place(x, air(0.35, cut_from=6000, cut_to=900, seed=5, amp=lambda p: (1 - p) ** 3), 1.43, 0.18)
    # sparks off the blade: a few glass pings scattering and fading
    rnd = random.Random(11)
    for k in range(7):
        at = 1.475 + 0.035 * k + rnd.uniform(0, 0.03)
        f = rnd.choice([E6, Gs6, B6, E6 * 2])
        place(x, tine(f, 0.25, ratio=3.5, index=0.9, index_tau=0.02, amp_tau=0.05), at, 0.1 * (0.82 ** k))
    # "sum" turns emerald: the motif
    check_motif(x, 1.95, gain=0.66)
    write("launch", finish(Room(size=1.2, feedback=0.74)(x, wet=0.2, tail=0.6), fade_ms=60))


if __name__ == "__main__":
    make_launch()
    make_saved()
    make_settled()
    make_synced()
    make_error()
    make_deleted()
