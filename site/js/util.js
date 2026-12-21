// Small helpers the scenes share.

export const $ = (s, root = document) => root.querySelector(s);
export const $$ = (s, root = document) => [...root.querySelectorAll(s)];

/** The visitor asked their system for less motion. */
export const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;

/** A phone or small tablet: the same scenes, drawn with fewer and smaller layers (.lite in the styles). */
export const lite = matchMedia("(max-width: 999px), (pointer: coarse)").matches;
document.documentElement.classList.toggle("lite", lite);

export const clamp = (v, lo = 0, hi = 1) => Math.min(hi, Math.max(lo, v));
export const lerp = (a, b, t) => a + (b - a) * t;
export const smooth = (t) => { t = clamp(t); return t * t * (3 - 2 * t); };
export const easeOut = (t) => 1 - (1 - t) ** 3;
export const easeInOut = (t) => (t < 0.5 ? 4 * t ** 3 : 1 - (2 - 2 * t) ** 3 / 2);

/** The five friends keep their colours in every scene. */
export const COLOUR = { Dev: "#E87BA4", Meera: "#EDA100", Raj: "#4C8FE6", Sara: "#EB6834", Vik: "#1BAF7A" };

/** h("div.card.big", { onclick }, "text", child): an element with classes, properties and children. */
export function h(spec, props = {}, ...kids) {
  const [tag, ...classes] = spec.split(".");
  const el = document.createElement(tag);
  if (classes.length) el.className = classes.join(" ");
  fill(el, props, kids);
  return el;
}

/** The same for SVG. */
export function g(spec, props = {}, ...kids) {
  const [tag, ...classes] = spec.split(".");
  const el = document.createElementNS("http://www.w3.org/2000/svg", tag);
  if (classes.length) el.setAttribute("class", classes.join(" "));
  fill(el, props, kids);
  return el;
}

function fill(el, props, kids) {
  for (const [k, v] of Object.entries(props)) {
    if (k.startsWith("on")) el.addEventListener(k.slice(2), v);
    else el.setAttribute(k, v);
  }
  el.append(...kids);
}

/** An icon drawn with one stroke, on a 24-unit board. */
export const icon = (d, spec = "svg") => g(spec, { viewBox: "0 0 24 24", "aria-hidden": "true" }, g("path", { d }));

/** Rupees from whole paise, never through a fraction: 61250 → ₹612.50, 49000 → ₹490. */
export function money(paise) {
  const rupees = Math.trunc(paise / 100).toLocaleString("en-IN");
  const rest = paise % 100;
  return `₹${rupees}${rest ? "." + String(rest).padStart(2, "0") : ""}`;
}

/**
 * Shares a total out by weight, in whole paise. What's left after rounding down goes to the
 * largest remainders first, so the parts always add up to the total. The app does the same.
 */
export function allot(total, weights) {
  const sum = weights.reduce((a, b) => a + b, 0);
  const parts = weights.map((w) => Math.floor((total * w) / sum));
  let left = total - parts.reduce((a, b) => a + b, 0);
  const byRemainder = weights.map((w, i) => [(total * w) % sum, i]).sort((a, b) => b[0] - a[0] || a[1] - b[1]);
  for (const [, i] of byRemainder) if (left-- > 0) parts[i]++;
  return parts;
}

/** Runs fn(0..1) over ms. Returns a function that stops it. */
export function tween(ms, fn, done) {
  if (calm) { fn(1); done?.(); return () => {}; }
  const start = performance.now();
  let frame = requestAnimationFrame(function step(now) {
    const t = clamp((now - start) / ms);
    fn(t);
    if (t < 1) frame = requestAnimationFrame(step);
    else done?.();
  });
  return () => cancelAnimationFrame(frame);
}

/**
 * Timed steps that can be dropped halfway. `steps` is an async function given wait(ms);
 * playing again or stopping leaves the earlier run waiting for ever, and it goes no further.
 */
export function script(steps) {
  let run = 0;
  return {
    play(...args) {
      const id = ++run;
      steps((ms) => new Promise((go) => setTimeout(() => id === run && go(), ms)), ...args);
    },
    stop() { run++; },
  };
}
