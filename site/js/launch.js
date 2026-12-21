// The app's launch animation, played once per visit: currencies orbit the mark and spiral
// into its seam, the mark splits in brand colours on a white stage, the name rises, and both
// fly to their place on the page while the stage opens onto it. Any key, tap or scroll skips it.
// Shapes and timings are the app's own (Launch.kt), on its 200-unit board.

import { $, clamp, lerp, lite } from "./util.js";

const HALF = "M58 32H142C156 32 166 42 166 56V69C166 80 158 86 148 86H134C125 86 121 77 126 69L131 62H76C71 62 68.5 66.5 71.5 70.5L91 95.5H60L38 63C30 50 38 32 58 32Z";
const NAVY = [13, 33, 73], GREEN = [0, 168, 107], MINT = [52, 211, 153], SNOW = [248, 250, 252], WHITE = [255, 255, 255];
const GLYPHS = ["$", "€", "£", "₹", "¥", "₩", "₺"];
const END = 2450; // the animation's own length, in its own milliseconds
const EXIT = 820;
const SPEED = 1.25;
const SPARKS = [
  [54, 98, 2.8, GREEN, 1475, -34, -22], [46, 100, 2.6, NAVY, 1490, -42, 2], [56, 102, 2.2, MINT, 1480, -30, 24], [68, 96, 2, GREEN, 1485, -16, -32],
  [154, 98, 2.8, MINT, 1475, 34, -22], [160, 100, 2.6, GREEN, 1490, 42, -1], [152, 102, 2.2, NAVY, 1480, 31, 22], [144, 104, 2, MINT, 1485, 18, 31],
];

/** A CSS-style cubic-bezier. */
function bezier(x1, y1, x2, y2) {
  const at = (a, b, t) => 3 * a * t * (1 - t) ** 2 + 3 * b * t * t * (1 - t) + t ** 3;
  return (x) => {
    let [lo, hi] = [0, 1];
    for (let i = 0; i < 22; i++) { const m = (lo + hi) / 2; if (at(x1, x2, m) < x) lo = m; else hi = m; }
    return at(y1, y2, (lo + hi) / 2);
  };
}
const out = bezier(0, 0, 0.58, 1);
const charge = bezier(0.22, 1, 0.36, 1);
const burst = bezier(0.16, 1, 0.3, 1);
const spring = bezier(0.34, 1.56, 0.64, 1);
const rise = bezier(0.22, 1.35, 0.36, 1);
const dockX = bezier(0.62, 0, 0.18, 1);
const dockY = bezier(0.78, 0, 0.22, 1);
const iris = bezier(0.55, 0, 0.25, 1);

/** A property through its keyframes [when 0..1, value], eased between each pair. */
function key(t, start, length, ease, ...stops) {
  const p = clamp((t - start) / length);
  for (let i = 1; i < stops.length; i++) {
    const [[a, from], [b, to]] = [stops[i - 1], stops[i]];
    if (p <= b) return lerp(from, to, ease((p - a) / (b - a)));
  }
  return stops.at(-1)[1];
}
const mix = (a, b, t) => a.map((v, i) => lerp(v, b[i], clamp(t)));
const css = (c, alpha = 1) => `rgba(${c.map(Math.round).join(",")},${alpha})`;

export async function launch(wanted) {
  const root = document.documentElement;
  let seen = false;
  try { seen = sessionStorage.getItem("launched"); sessionStorage.setItem("launched", "1"); } catch { /* private window */ }
  if (!wanted || seen) return;

  const canvas = document.createElement("canvas");
  canvas.className = "launch";
  document.body.append(canvas);
  root.classList.add("launching");
  await Promise.race([document.fonts.load('800 40px "Jakarta"', "Checksum"), new Promise((go) => setTimeout(go, 900))]);

  const c = canvas.getContext("2d");
  const W = innerWidth, H = innerHeight;
  const dpr = Math.min(devicePixelRatio || 1, 2);
  canvas.width = W * dpr;
  canvas.height = H * dpr;
  const half = new Path2D(HALF);

  // the lockup in the middle, and where it lands
  const size = Math.min(260, W * 0.68);
  const type = clamp(W * 0.08, 34, 46);
  const mark = { x: (W - size) / 2, y: H / 2 - (size + type) / 2, s: size };
  c.font = `800 ${type}px Jakarta, sans-serif`;
  c.letterSpacing = "0px";
  const letters = [..."Checksum"].map((ch) => ({ ch, w: c.measureText(ch).width - type * 0.04 }));
  const wide = letters.reduce((s, l) => s + l.w, 0);
  const word = { x: (W - wide) / 2, y: mark.y + size + type * 0.86 };
  const toMark = $(".brand img").getBoundingClientRect();
  const toWord = $(".brand span").getBoundingClientRect();
  const u = size / 200;
  const seam = { x: mark.x + 76 * u, y: mark.y + 100 * u };

  function ring(x, y, r, width, style) {
    c.beginPath(); c.arc(x, y, Math.max(0, r), 0, 7); c.lineWidth = width; c.strokeStyle = style; c.stroke();
  }
  function disc(x, y, r, style) { c.beginPath(); c.arc(x, y, Math.max(0, r), 0, 7); c.fillStyle = style; c.fill(); }

  function draw(t, e) {
    c.setTransform(dpr, 0, 0, dpr, 0, 0);
    c.clearRect(0, 0, W, H);

    // the stage: night, then white
    c.fillStyle = "#0B1120";
    c.fillRect(0, 0, W, H);
    const glow = c.createRadialGradient(W / 2, H * 0.42, 0, W / 2, H * 0.42, Math.hypot(W, H) * 0.6);
    glow.addColorStop(0, css(MINT, 0.14));
    glow.addColorStop(0.55, css(MINT, 0));
    c.fillStyle = glow;
    c.fillRect(0, 0, W, H);
    const blast = key(t, 1430, 620, burst, [0, 0], [1, 1]);
    if (blast > 0) { const r = 1.3 * Math.max(W, H) * blast; ring(seam.x, seam.y, r + 2, 4, css(MINT, 0.45)); disc(seam.x, seam.y, r, "#fff"); }

    // the mark
    c.save();
    const [fx, fy] = [dockX(e), dockY(e)];
    const scale = lerp(size, toMark.width, fy) / 200;
    c.translate(lerp(mark.x, toMark.left, fx), lerp(mark.y, toMark.top, fy));
    c.scale(scale, scale);
    if (e > 0) {
      c.globalAlpha = key(e, 0.25, 0.6, out, [0, 0], [1, 1]);
      const tile = c.createLinearGradient(0, 0, 0, 200);
      tile.addColorStop(0, "#fff"); tile.addColorStop(1, "#E9F5EE");
      c.fillStyle = tile;
      c.beginPath(); c.roundRect ? c.roundRect(2, 2, 196, 196, 58) : c.rect(2, 2, 196, 196); c.fill();
      c.globalAlpha = 1;
    }
    const halo = key(t, 1430, 600, out, [0, 0], [0.25, 0.68], [1, 0]);
    if (halo > 0) {
      const r = 76 * key(t, 1430, 600, out, [0, 0.35], [0.25, 1.15], [1, 1.58]);
      const fill = c.createRadialGradient(76, 100, 0, 76, 100, r);
      fill.addColorStop(0, css(GREEN, 0.56 * halo)); fill.addColorStop(0.55, css(NAVY, 0.2 * halo)); fill.addColorStop(1, css(NAVY, 0));
      disc(76, 100, r, fill);
    }
    const wave = key(t, 1430, 560, burst, [0, 0], [1, 1]);
    if (wave > 0 && wave < 1) ring(76, 100, 68 * (0.32 + 1.3 * wave), 5.5 - 5 * wave, css(GREEN, 0.88 * (1 - wave)));

    c.save();
    const sx = key(t, 0, 1850, charge, [0, 0.74], [0.15, 0.88], [0.56, 0.9], [0.75, 0.84], [0.83, 1.08], [0.91, 0.985], [1, 1]);
    const sy = key(t, 0, 1850, charge, [0, 0.74], [0.15, 0.88], [0.56, 0.9], [0.75, 0.85], [0.83, 1.05], [0.91, 1.01], [1, 1]);
    c.translate(100, 100); c.scale(sx, sy); c.translate(-100, -100);
    c.globalAlpha = key(t, 0, 1850, charge, [0, 0], [0.15, 1], [1, 1]);
    const dx = key(t, 1475, 460, spring, [0, 0], [0.35, -3.5], [0.68, 1.2], [1, 0]);
    const dy = key(t, 1475, 460, spring, [0, 4.5], [0.35, -4.5], [0.68, 1.2], [1, 0]);
    const flip = clamp((t - 1430) / 220);
    const top = flip < 0.25 ? mix(MINT, WHITE, flip * 4) : mix(WHITE, NAVY, (flip - 0.25) / 0.75);
    const low = flip < 0.25 ? mix(SNOW, MINT, flip * 4) : mix(MINT, GREEN, (flip - 0.25) / 0.75);
    c.save(); c.translate(dx, dy); c.fillStyle = css(top); c.fill(half); c.restore();
    c.save(); c.translate(-dx, 200 - dy); c.scale(1, -1); c.fillStyle = css(low); c.fill(half); c.restore();
    c.restore();

    // currencies orbit, then spiral into the seam
    if (t < 1430) {
      c.font = "800 28px Jakarta, sans-serif";
      c.textAlign = "center";
      c.textBaseline = "middle";
      GLYPHS.forEach((ch, i) => {
        const b = (i / GLYPHS.length) * Math.PI * 2 - Math.PI / 2;
        let x, y, s, o;
        if (t <= 1050) {
          const k = t / 1050, a = b + 1.65 * k + 1.85 * k * k, r = 104 - 12 * (1 - (1 - k) ** 2);
          [x, y, s, o] = [100 + Math.cos(a) * r, 100 + Math.sin(a) * r, 0.65 + 0.35 * Math.min(1, t / 260), Math.min(1, t / 220)];
        } else {
          const k = (t - 1050) / 380, pull = k ** 2.1, a = b + 3.5 + 2.2 * k + 1.7 * k * k, r = 92 * (1 - pull);
          [x, y, s, o] = [100 - 24 * k ** 1.3 + Math.cos(a) * r, 100 + Math.sin(a) * r, Math.max(0.18, 1 - 0.8 * pull), k < 0.84 ? 1 : 1 - (k - 0.84) / 0.16];
        }
        const colour = i % 2 ? MINT : SNOW;
        c.save();
        c.globalAlpha = o; c.translate(x, y); c.scale(s, s);
        if (!lite) { c.shadowColor = css(colour, 0.5); c.shadowBlur = 10 * scale * dpr; }
        c.fillStyle = css(colour); c.fillText(ch, 0, 0);
        c.restore();
      });
    }

    // the flash, the blade of light and its sparks
    const flash = key(t, 1350, 280, out, [0, 0], [0.32, 0.95], [1, 0]);
    if (flash > 0) {
      const r = 22 * key(t, 1350, 280, out, [0, 0.2], [0.32, 1.15], [1, 2.1]);
      const fill = c.createRadialGradient(76, 100, 0, 76, 100, r);
      fill.addColorStop(0, css(WHITE, flash)); fill.addColorStop(0.45, css(MINT, 0.85 * flash)); fill.addColorStop(1, css(GREEN, 0));
      disc(76, 100, r, fill);
    }
    const blade = key(t, 1475, 340, burst, [0, 0], [0.26, 1], [1, 0]);
    if (blade > 0) {
      c.save();
      c.translate(76, 100); c.scale(key(t, 1475, 340, burst, [0, 0.08], [0.26, 1.22], [1, 1.55]), key(t, 1475, 340, burst, [0, 2], [0.26, 1.2], [1, 0.15])); c.translate(-76, -100);
      const fill = c.createLinearGradient(14, 0, 186, 0);
      fill.addColorStop(0, css(MINT, 0)); fill.addColorStop(0.22, css(MINT, 0.95 * blade)); fill.addColorStop(0.5, css(WHITE, blade)); fill.addColorStop(0.78, css(MINT, 0.95 * blade)); fill.addColorStop(1, css(MINT, 0));
      c.fillStyle = fill; c.fillRect(14, 97.5, 172, 5);
      c.restore();
    }
    for (const [x, y, r, colour, start, ex, ey] of SPARKS) {
      const o = key(t, start, 480, burst, [0, 0], [0.22, 1], [1, 0]);
      const k = key(t, start, 480, burst, [0, 0], [1, 1]);
      if (o > 0) disc(x + ex * k, y + ey * k, r * (1.1 - k), css(colour, o));
    }
    c.restore();

    // the name, a letter at a time, then "sum" turns emerald
    if (e === 0) {
      c.save();
      c.translate(word.x, word.y);
      c.font = `800 ${type}px Jakarta, sans-serif`;
      c.textAlign = "left";
      c.textBaseline = "alphabetic";
      c.beginPath(); c.rect(-type, -type * 1.1, wide + type * 2, type * 1.42); c.clip();
      let x = 0;
      letters.forEach(({ ch, w }, i) => {
        const start = 1580 + i * 35;
        const o = key(t, start, 460, rise, [0, 0], [0.65, 1], [1, 1]);
        if (o > 0) {
          c.globalAlpha = clamp(o);
          c.fillStyle = css(i >= 5 ? mix(NAVY, GREEN, (t - 1950 - (i - 5) * 55) / 170) : NAVY);
          c.fillText(ch, x, key(t, start, 460, rise, [0, 1.15], [1, 0]) * type);
        }
        x += w;
      });
      c.restore();
      return;
    }

    // on the way out the stage opens like an iris onto the page. The name is navy on the
    // white stage and white inside the opening, so it changes exactly at the edge.
    fly(fx, fy, "#0D2149", css(GREEN));
    const open = iris(clamp((e - 0.12) / 0.88));
    if (open <= 0) return;
    const [ox, oy] = [mark.x + size / 2, mark.y + size / 2];
    const r = Math.hypot(Math.max(ox, W - ox), Math.max(oy, H - oy)) * 1.04 * open;
    c.save();
    c.beginPath(); c.arc(ox, oy, r, 0, 7); c.clip();
    c.clearRect(0, 0, W, H);
    fly(fx, fy, "#fff", css(MINT));
    c.restore();
    ring(ox, oy, r + 5, 10, css(MINT, 0.55 * (1 - open)));
    ring(ox, oy, r + 1, 2, css(GREEN, 0.9 * (1 - open)));
  }

  /** The finished logo on its way to its place on the page. */
  function fly(fx, fy, ink, sum) {
    const s = lerp(size, toMark.width, fy) / 200;
    c.save();
    c.translate(lerp(mark.x, toMark.left, fx), lerp(mark.y, toMark.top, fy));
    c.scale(s, s);
    c.fillStyle = "#F4FAF7";
    c.beginPath(); c.roundRect ? c.roundRect(2, 2, 196, 196, 58) : c.rect(2, 2, 196, 196); c.fill();
    c.fillStyle = css(NAVY); c.fill(half);
    c.translate(0, 200); c.scale(1, -1); c.fillStyle = css(GREEN); c.fill(half);
    c.restore();
    c.save();
    const k = lerp(1, toWord.width / wide, fy);
    // (kept to the right of the mark while that is still big, so they never overlap)
    c.translate(lerp(word.x, toWord.left, fx) + (200 * s - toMark.width) * fx * fx, lerp(word.y, toWord.top + toWord.height * 0.735, fy));
    c.scale(k, k);
    c.font = `800 ${type}px Jakarta, sans-serif`;
    c.textAlign = "left";
    c.textBaseline = "alphabetic";
    let x = 0;
    letters.forEach(({ ch, w }, i) => { c.fillStyle = i >= 5 ? sum : ink; c.fillText(ch, x, 0); x += w; });
    c.restore();
  }

  await new Promise((finish) => {
    let start = performance.now();
    let leaving = 0;
    const skip = () => { if (!leaving) leaving = performance.now(); };
    const events = ["pointerdown", "keydown", "wheel", "touchstart"];
    for (const n of events) addEventListener(n, skip, { passive: true });
    requestAnimationFrame(function frame(now) {
      const t = leaving ? END : Math.min(END, (now - start) * SPEED);
      if (!leaving && t >= END) leaving = now + 120;
      const e = leaving ? clamp(((now - leaving) * SPEED) / EXIT) : 0;
      if (e > 0) root.classList.add("arriving");
      draw(t, e);
      if (e < 1) { requestAnimationFrame(frame); return; }
      for (const n of events) removeEventListener(n, skip);
      canvas.remove();
      root.classList.remove("launching", "arriving");
      finish();
    });
  });
}
