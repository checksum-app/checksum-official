// See where it went: the same six expenses as a map, by who paid, and by day. Each shape
// changes into the next, so you can follow an expense from one view to another.

import { g, money, tween, easeInOut, lerp, COLOUR } from "./util.js";

// The app's spending map of this trip, on a 1000-unit square: each tile's area is its amount.
const TILES = [
  { name: "Hotel", by: "Raj", day: "Thu", paise: 1840000, map: [[13, 13], [675, 13], [770, 240], [764, 416], [614, 594], [343, 671], [13, 521]] },
  { name: "Dinner", by: "Raj", day: "Sat", paise: 684000, map: [[987, 462], [987, 987], [790, 987], [636, 607], [782, 435]] },
  { name: "Beach lunch", by: "Meera", day: "Fri", paise: 545000, map: [[762, 987], [325, 987], [354, 695], [614, 621]] },
  { name: "Cruise", by: "Meera", day: "Sat", paise: 520000, map: [[299, 987], [13, 987], [13, 550], [329, 693]] },
  { name: "Scooters", by: "Vik", day: "Fri", paise: 240000, map: [[703, 13], [987, 13], [987, 193], [791, 223]] },
  { name: "Fuel", by: "Vik", day: "Sun", paise: 190000, map: [[987, 220], [987, 436], [790, 409], [796, 248]] },
];
const TOTAL = TILES.reduce((sum, t) => sum + t.paise, 0);
const PAYERS = ["Raj", "Meera", "Vik"];
const DAYS = ["Thu", "Fri", "Sat", "Sun"];
const sumOf = (test) => TILES.filter(test).reduce((sum, t) => sum + t.paise, 0);

const N = 84; // points on every outline, so any shape can turn into any other

/** Walks an outline and puts N points on it, evenly spaced. */
function outline(points) {
  const sides = points.map((a, i) => { const b = points[(i + 1) % points.length]; return { a, b, l: Math.hypot(b[0] - a[0], b[1] - a[1]) }; });
  const all = sides.reduce((s, e) => s + e.l, 0);
  const out = [];
  let k = 0;
  let before = 0;
  for (let i = 0; i < N; i++) {
    const d = (all * i) / N;
    while (d > before + sides[k].l) before += sides[k++].l;
    const { a, b, l } = sides[k];
    const t = l ? (d - before) / l : 0;
    out.push([lerp(a[0], b[0], t), lerp(a[1], b[1], t)]);
  }
  return out;
}

/** Starts `to` at the point that makes the change from `from` shortest, so shapes don't twist. */
function align(from, to) {
  let best = 0;
  let least = Infinity;
  for (let k = 0; k < N; k++) {
    let cost = 0;
    for (let i = 0; i < N; i += 4) cost += (from[i][0] - to[(i + k) % N][0]) ** 2 + (from[i][1] - to[(i + k) % N][1]) ** 2;
    if (cost < least) { least = cost; best = k; }
  }
  return to.map((_, i) => to[(i + best) % N]);
}

/** How far a shape reaches, left to right, at height y. */
function across(points, y) {
  const xs = points.flatMap((a, i) => {
    const b = points[(i + 1) % points.length];
    return a[1] > y === b[1] > y ? [] : [lerp(a[0], b[0], (y - a[1]) / (b[1] - a[1]))];
  });
  return [Math.min(...xs), Math.max(...xs)];
}

const middle = (pts) => pts.reduce((m, p) => [m[0] + p[0] / pts.length, m[1] + p[1] / pts.length], [0, 0]);

export default function insights({ stage }) {
  const box = stage.querySelector(".v-insights");
  const svg = g("svg");
  box.append(svg);
  let view;
  let views = [];
  let exact = [];
  let shapes = [];
  let words = [];
  let stop = () => {};
  let step = 0;

  /** Every tile's outline in each of the three views, plus the words that go with each. */
  function plan() {
    const { w, h, wide } = view;
    const pad = wide ? 0.05 : 0.055;
    const area = { x: w * pad, y: wide ? h * 0.09 : 0, w: w * (1 - 2 * pad), h: wide ? h * 0.82 : h };
    const big = Math.min(area.w, area.h);
    const text = (x, y, size, str, cls) => g(`text.${cls}`, { x, y, "font-size": size }, str);

    // map
    const map = TILES.map((t) => t.map.map(([x, y]) => [area.x + (x * area.w) / 1000, area.y + (y * area.h) / 1000]));
    const mapWords = TILES.flatMap((t, i) => {
      const y = middle(outline(map[i]))[1];
      const [from, to] = across(map[i], y);
      const x = (from + to) / 2;
      const longest = Math.max(t.name.length, money(t.paise).length);
      const size = Math.min(Math.max(15, Math.sqrt((t.paise / TOTAL) * area.w * area.h) * 0.15), ((to - from) * 0.84) / (longest * 0.56));
      return [text(x, y - size * 0.15, size, t.name, "name"), text(x, y + size * 1.05, size * 0.98, money(t.paise), "sum")];
    });

    // ring: who paid
    const [cx, cy] = [w / 2, area.y + area.h / 2];
    const R = big * 0.49;
    const r = R * 0.56;
    const ring = [];
    const ringWords = [];
    let turn = -Math.PI / 2;
    for (const payer of PAYERS) {
      const start = turn;
      const own = (sumOf((t) => t.by === payer) / TOTAL) * Math.PI * 2;
      TILES.forEach((t, i) => {
        if (t.by !== payer) return;
        const sweep = (t.paise / TOTAL) * Math.PI * 2;
        const arc = (radius, a, b) => Array.from({ length: 25 }, (_, k) => { const at = lerp(a, b, k / 24); return [cx + Math.cos(at) * radius, cy + Math.sin(at) * radius]; });
        // a gap between payers, none between one payer's own expenses
        const [open, shut] = [turn === start ? 0.024 : 0, turn + sweep > start + own - 0.001 ? 0.024 : 0];
        ring[i] = [...arc(R, turn + open, turn + sweep - shut), ...arc(r, turn + sweep - shut * 1.75, turn + open * 1.75)];
        turn += sweep;
      });
      const at = (start + turn) / 2;
      const [x, y] = [cx + Math.cos(at) * (R + r) / 2, cy + Math.sin(at) * (R + r) / 2];
      const size = Math.max(17, big * 0.05);
      const share = Math.round((sumOf((t) => t.by === payer) / TOTAL) * 100);
      ringWords.push(text(x, y - size * 0.12, size, payer, "name"), text(x, y + size * 1.0, size, `${share}%`, "sum"));
    }
    ringWords.push(text(cx, cy + big * 0.032, big * 0.095, money(TOTAL), "sum total"));

    // bars: day by day
    const bars = [];
    const barWords = [];
    const label = Math.max(17, big * 0.045);
    const floor = area.y + area.h - label * 1.9;
    const room = floor - area.y - label * 1.8;
    const most = Math.max(...DAYS.map((d) => sumOf((t) => t.day === d)));
    const slot = area.w / DAYS.length;
    DAYS.forEach((day, d) => {
      let y = floor;
      const x = area.x + slot * d + slot * 0.1;
      TILES.forEach((t, i) => {
        if (t.day !== day) return;
        const tall = (t.paise / most) * room;
        bars[i] = [[x, y - tall + 2], [x + slot * 0.8, y - tall + 2], [x + slot * 0.8, y - 2], [x, y - 2]];
        y -= tall;
      });
      barWords.push(text(x + slot * 0.4, floor + label * 1.4, label, day, "name ink"), text(x + slot * 0.4, y - label * 0.55, label, money(sumOf((t) => t.day === day)), "sum ink"));
    });

    const first = map.map(outline);
    const second = ring.map((s, i) => align(first[i], outline(s)));
    const third = bars.map((s, i) => align(second[i], outline(s)));
    views = [first, second, third];
    exact = [map, ring, bars].map((list) => list.map(path));
    words = [mapWords, ringWords, barWords].map((list) => g("g.words", {}, ...list));
    shapes = TILES.map((t, i) => ({ el: g("path.tile", { fill: COLOUR[t.by], stroke: COLOUR[t.by], "stroke-width": area.w * 0.016, style: `--i:${i}` }), now: views[step][i] }));
    svg.setAttribute("viewBox", `0 0 ${w} ${h}`);
    svg.replaceChildren(...shapes.map((s) => s.el), ...words);
    paint();
    words.forEach((el, i) => el.classList.toggle("on", i === step));
  }

  const path = (pts) => `M${pts.map(([x, y]) => `${x.toFixed(1)} ${y.toFixed(1)}`).join("L")}Z`;
  /** Settled shapes use their true corners; moving ones the evenly spaced points. */
  const paint = () => shapes.forEach((s, i) => s.el.setAttribute("d", s.now === views[step][i] ? exact[step][i] : path(s.now)));

  function turnTo(i) {
    stop();
    step = i;
    words.forEach((el, k) => el.classList.toggle("on", k === i));
    const from = shapes.map((s) => s.now);
    const to = views[i];
    // each tile sets off a little after the one before it
    stop = tween(1150, (t) => {
      shapes.forEach((s, k) => {
        const own = easeInOut(Math.min(1, Math.max(0, t * 1.35 - k * 0.07)));
        s.now = own >= 1 ? to[k] : from[k].map((p, j) => [lerp(p[0], to[k][j][0], own), lerp(p[1], to[k][j][1], own)]);
      });
      paint();
    });
  }

  return {
    ms: [3600, 3800, 3800],
    size(v) { view = v; stop(); plan(); },
    enter() { box.classList.add("on"); },
    leave() { box.classList.remove("on"); },
    place(t) {
      box.style.visibility = Math.abs(t) >= 1 ? "hidden" : "visible";
      box.style.transform = `translate3d(0, ${(-t * view.H).toFixed(1)}px, 0)`;
      if (Math.abs(t) >= 1 && step) { stop(); step = 0; shapes.forEach((s, i) => { s.now = views[0][i]; }); paint(); words.forEach((el, i) => el.classList.toggle("on", !i)); }
    },
    show(i) { if (i !== step) turnTo(i); },
  };
}
