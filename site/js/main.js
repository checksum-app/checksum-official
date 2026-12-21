// The deck: one screen at a time, and everything on stage follows the scroll position.
// Each scene is an object with some of these:
//   size(view)   the stage changed size
//   place(t)     where it is: -1 one screen below, 0 in place, 1 one screen above
//   enter()      it's now the screen in view        leave()  it no longer is
//   show(i)      one of its options was picked, by hand or in turn

import { $, $$, calm, lite, clamp, easeInOut, easeOut, lerp, smooth, tween } from "./util.js";
import { makePhones } from "./phone.js";
import { launch } from "./launch.js";
import { release } from "./release.js";
import { video } from "./video.js";
import start from "./start.js";
import split from "./split.js";
import scan from "./scan.js";
import sync from "./sync.js";
import settle from "./settle.js";
import insights from "./insights.js";
import looks from "./looks.js";
import compare from "./compare.js";

const deck = $(".deck");
const stage = $(".stage");
const bg = $(".bg");
const nav = $(".rail nav");
const marker = $(".marker");
const brand = $(".brand");
const themeColour = $('meta[name="theme-color"]');
const sections = $$(".scene");
const names = sections.map((s) => s.id);
const links = names.map((n) => $(`.rail nav a[href="#${n}"]`));
const colours = sections.map((s) => s.dataset.bg);

const phones = makePhones($(".phones"), names);
const make = { start, split, scan, sync, settle, insights, looks, compare };
const scenes = names.map((n, i) => make[n]({ section: sections[i], stage, phones, bg, tone: (t) => { sections[i].dataset.tone = t; if (at === i) paint(); } }));

let view = {};
let at = -1; // the screen in view
let started = false; // it has (nearly) come to rest, and its own animation is under way
let top = 0; // how far down the deck is, kept here: asking the page after every move makes it lay itself out again
let nudge = 0; // a small push added to the scroll position, to show there's more below

// ---- options: big words that take turns until someone picks one

const groups = sections.map((section, i) => {
  const box = $(".opts", section);
  if (!box || !scenes[i].show) return null;
  const buttons = $$("button", box);
  let timer = 0;
  let on = 0;
  const pick = (k, byHand) => {
    on = k;
    buttons.forEach((b, j) => b.setAttribute("aria-pressed", j === k));
    centre(box, buttons[k]);
    clearTimeout(timer);
    const ms = scenes[i].ms?.[k] ?? 4000;
    box.style.setProperty("--ms", `${ms}ms`);
    if (byHand) box.classList.add("held");
    else if (!calm) timer = setTimeout(() => pick((k + 1) % buttons.length), ms);
    scenes[i].show(k, byHand);
  };
  buttons.forEach((b, k) => b.addEventListener("click", () => pick(k, true)));
  return {
    start: () => { box.classList.remove("held"); pick(0); },
    stop: () => { clearTimeout(timer); buttons.forEach((b) => b.setAttribute("aria-pressed", "false")); },
    hold: () => { clearTimeout(timer); box.classList.add("held"); },
    next: () => pick((on + 1) % buttons.length, true),
  };
});
/** Brings an item to the middle of its strip, where the strip is too narrow for all of them. */
function centre(strip, item) {
  if (strip.scrollWidth <= strip.clientWidth) return;
  strip.scrollTo({ left: item.offsetLeft - (strip.clientWidth - item.offsetWidth) / 2, behavior: calm ? "auto" : "smooth" });
}
stage.addEventListener("hold", () => groups[at]?.hold());

// ---- drawing

const rgb = (hex) => [1, 3, 5].map((k) => parseInt(hex.slice(k, k + 2), 16));
const mix = (a, b, t) => { const [x, y] = [rgb(a), rgb(b)]; return `rgb(${x.map((v, k) => Math.round(lerp(v, y[k], t))).join(" ")})`; };

function measure() {
  const H = deck.getBoundingClientRect().height; // often a fraction on phones; rounded, every screen would stop a little off
  const W = deck.clientWidth;
  document.documentElement.style.setProperty("--h", `${H}px`);
  const r = $(".region").getBoundingClientRect();
  const button = $("#start .buttons");
  view = {
    W, H, x: r.left, y: r.top, w: r.width, h: r.height,
    cx: r.left + r.width / 2, cy: r.top + r.height / 2,
    wide: matchMedia("(min-width: 1000px), (orientation: landscape) and (max-height: 520px)").matches,
    startText: button.offsetTop + button.offsetHeight,
  };
  for (const k of ["x", "y", "w", "h", "cx", "cy"]) stage.style.setProperty(`--${k}`, `${view[k]}px`);
  phones.size(view);
  for (const s of scenes) s.size?.(view);
}

const marks = [];
let dock = false; // the rail lies along the bottom
function measureMarks() {
  dock = getComputedStyle(nav).flexDirection === "row";
  names.forEach((_, i) => {
    const a = links[i];
    marks[i] = a ? { x: a.offsetLeft, y: a.offsetTop, w: a.offsetWidth, h: a.offsetHeight } : null;
  });
}

let drawn = -1;
function draw(now) {
  let p = clamp(top / view.H + nudge, 0, names.length - 1);
  if (Math.abs(p - Math.round(p)) * view.H < 1.5) p = Math.round(p); // in place: the neighbours are put away
  phones.draw(p, now);
  if (p === drawn) return;
  drawn = p;
  const i = Math.min(Math.floor(p), names.length - 1);
  const f = smooth(p - i);
  bg.style.backgroundColor = mix(colours[i], colours[Math.min(i + 1, names.length - 1)], f);
  scenes.forEach((s, k) => { if (Math.abs(p - k) < 1.05 || s.near) { s.near = Math.abs(p - k) < 1.05; s.place?.(clamp(p - k, -1, 1)); } });
  moveMarker(p);
  const nearest = Math.round(p);
  if (nearest !== at) change(nearest);
  if (Math.abs(p - at) < 0.25) sections[at].classList.add("on"); // its title comes in once the last screen has made room
  if (!started && Math.abs(p - at) < 0.05) begin();
  if (dock) brand.style.transform = p ? `translate3d(0, ${(-Math.min(p, 1) * view.H).toFixed(1)}px, 0)` : ""; // the logo leaves with the first screen
}

function moveMarker(p) {
  const i = Math.floor(p);
  const a = marks[i];
  const b = marks[Math.min(i + 1, names.length - 1)];
  const f = smooth(p - i);
  const from = a || b;
  if (!from) return;
  const to = b || a;
  marker.style.opacity = a ? 1 : f;
  marker.style.transform = dock
    ? `translateX(${lerp(from.x + from.w / 2, to.x + to.w / 2, f) - 15}px)`
    : `translateY(${lerp(from.y + from.h / 2, to.y + to.h / 2, f) - 13}px)`;
}

function change(to) {
  const from = at;
  at = to;
  if (from >= 0) {
    if (started) { groups[from]?.stop(); scenes[from].leave?.(); }
    sections[from].classList.remove("on");
  }
  document.body.dataset.scene = names[to];
  if (dock) nav.scrollTo({ left: marks[to] ? marks[to].x + marks[to].w / 2 - nav.clientWidth / 2 : 0, behavior: calm || from < 0 ? "auto" : "smooth" });
  links.forEach((a, i) => (i === to ? a?.setAttribute("aria-current", "true") : a?.removeAttribute("aria-current")));
  paint();
  started = false;
}

/** Starts a screen's own animation: once it's there, so it doesn't make the way there stutter. */
function begin() {
  started = true;
  scenes[at].enter?.();
  groups[at]?.start();
  history.replaceState(null, "", at ? `#${names[at]}` : location.pathname);
}

function paint() {
  document.body.dataset.tone = sections[at].dataset.tone;
  themeColour.content = colours[at];
}

const root = document.documentElement.classList;
function loop(now) {
  const covered = root.contains("launching") && !root.contains("arriving"); // the opening hides the page
  if (!playing() && !(lite && covered)) draw(now);
  requestAnimationFrame(loop);
}

// ---- moving

let moving = null; // stops the glide under way
function scrollTo(y) { top = clamp(y, 0, (names.length - 1) * view.H); deck.scrollTop = top; }
function halt() { moving?.(); moving = null; }

function glide(target, ms, ease) {
  halt();
  if (calm) { scrollTo(target); return; }
  deck.classList.add("driven"); // snapping would fight the glide
  const from = top;
  moving = tween(ms, (t) => scrollTo(lerp(from, target, ease(t))), () => { moving = null; deck.classList.remove("driven"); });
}

/** Goes to a screen: a glide to the one next door, a cut to one further away. */
function go(to) {
  to = clamp(to, 0, names.length - 1);
  seen();
  const target = to * view.H;
  if (Math.abs(to - at) < 2) { glide(target, 900, easeInOut); return; }
  if (!calm) deck.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 420, easing: "ease-out" });
  deck.classList.add("driven");
  scrollTo(target - Math.sign(to - at) * view.H * 0.3);
  glide(target, 620, easeOut);
}

for (const a of $$('a[href^="#"]')) {
  a.addEventListener("click", (e) => {
    const i = names.indexOf(a.hash.slice(1));
    if (i < 0) return;
    e.preventDefault();
    go(i);
  });
}

// One push of the wheel is one screen. A trackpad keeps sending the tail of a push for a
// while, so only a fresh push counts: after a pause, or clearly stronger than the last event.
let lastWheel = 0;
let lastPush = 0;
addEventListener("wheel", (e) => {
  if (e.ctrlKey || $("dialog[open]")) return;
  if (Math.abs(e.deltaX) > Math.abs(e.deltaY) && e.target.closest?.(".chips, .opts")) return;
  e.preventDefault();
  const push = Math.abs(e.deltaY);
  const notch = push >= 80 && push === lastPush;
  const fresh = notch || e.timeStamp - lastWheel > 160 || push > lastPush * 1.7 + 6;
  lastWheel = e.timeStamp;
  lastPush = push;
  if (!moving && fresh && push > 3) go(at + Math.sign(e.deltaY));
}, { passive: false });

addEventListener("keydown", (e) => {
  if ($("dialog[open]") || e.altKey || e.ctrlKey || e.metaKey) return;
  const onButton = e.target.closest?.("a, button");
  const step = { ArrowDown: 1, PageDown: 1, ArrowUp: -1, PageUp: -1 }[e.key] ?? (e.key === " " && !onButton ? (e.shiftKey ? -1 : 1) : 0);
  if (step) { e.preventDefault(); if (!moving) go(at + step); }
  else if (e.key === "Home" || e.key === "End") { e.preventDefault(); go(e.key === "Home" ? 0 : names.length - 1); }
});

// The deck follows a finger. Letting go after a flick, or a seventh of the way, turns the page;
// a sideways flick turns it too, like tabs do. (Strips of options keep their own sideways scroll.)
let drag = null;
const point = (e) => ({ x: e.clientX, y: e.clientY, at: e.timeStamp });
addEventListener("pointerdown", (e) => {
  if (e.pointerType === "mouse" || !e.isPrimary || visualViewport.scale > 1.01 || e.target.closest(".rail, dialog")) return;
  halt();
  drag = { id: e.pointerId, x: e.clientX, y: e.clientY, top, from: at, strip: e.target.closest(".chips, .opts"), axis: "", trail: [point(e)] };
});
addEventListener("pointermove", (e) => {
  if (e.pointerId !== drag?.id) return;
  const [dx, dy] = [e.clientX - drag.x, e.clientY - drag.y];
  if (!drag.axis) {
    if (Math.hypot(dx, dy) < 8) return;
    drag.axis = Math.abs(dx) > Math.abs(dy) ? "x" : "y";
    drag.slack = dy; // it starts from here, not with a jump
    deck.classList.add("driven");
  }
  drag.trail.push(point(e));
  if (drag.axis === "y") scrollTo(drag.top - (dy - drag.slack));
});
const drop = (e) => {
  if (e.pointerId !== drag?.id) return;
  const { axis, from, trail, strip, x, y } = drag;
  const end = e.type === "pointerup" ? point(e) : trail.at(-1);
  const before = trail.find((q) => end.at - q.at < 110) ?? trail.at(-1); // the last tenth of a second tells how fast it was
  drag = null;
  if (!axis) { if (Math.abs(top - from * view.H) > 1) glide(from * view.H, 420, easeOut); return; }
  const way = axis === "y" ? "y" : "x";
  const moved = end[way] - (axis === "y" ? y : x);
  const lately = (end[way] - before[way]) / Math.max(1, end.at - before.at); // px per ms
  const overall = moved / Math.max(1, end.at - trail[0].at);
  const flick = Math.abs(moved) > 24 && lately * moved >= 0 && Math.max(Math.abs(lately), Math.abs(overall)) > 0.22; // pulled back at the end, it doesn't count
  const turn = axis === "y" ? flick || Math.abs(moved) > view.H * 0.14 : flick && !strip;
  const to = clamp(turn && e.type === "pointerup" ? from - Math.sign(moved) : from, 0, names.length - 1);
  if (to !== from) seen();
  if (axis === "y") glide(to * view.H, 520, easeOut);
  else if (to !== from) go(to);
  else deck.classList.remove("driven");
};
addEventListener("pointerup", drop);
addEventListener("pointercancel", drop);
visualViewport.addEventListener("resize", () => { deck.style.touchAction = visualViewport.scale > 1.01 ? "auto" : ""; }); // zoomed in, a finger pans as usual

// Left alone on the first screen, the next one peeks up from below to show it's there.
let peeks = 0;
let peekTimer = 0;
function peek() {
  if (calm || at !== 0 || peeks > 2) return;
  peeks++;
  tween(1500, (t) => { nudge = at === 0 && top < 2 ? (innerWidth < innerHeight ? 0.06 : 0.12) * Math.sin(Math.PI * easeInOut(t)) : 0; }, () => { nudge = 0; peekTimer = setTimeout(peek, 5200); });
}
function seen() { peeks = 9; nudge = 0; clearTimeout(peekTimer); }
deck.addEventListener("scroll", () => {
  if (!moving && !drag) top = deck.scrollTop; // scrolled by the browser itself: a link, a find, zoomed in
  if (peeks < 9 && top > view.H * 0.3) seen();
}, { passive: true });

// ---- begin

function resize() {
  const keep = at < 0 ? first : at;
  measure();
  measureMarks();
  scrollTo(keep * view.H);
  drawn = -1;
}
const wanted = location.hash.slice(1);
const first = Math.max(0, names.indexOf(wanted));
const { watch, playing } = video();
for (const s of scenes) s.near = true; // so each is put away once, before anything shows
resize();
draw(performance.now());
new ResizeObserver(resize).observe(deck);
document.fonts.ready.then(resize);
requestAnimationFrame(loop);
release();
if (wanted === "video") watch();
addEventListener("hashchange", () => { if (location.hash === "#video") watch(); });
launch(first === 0 && !calm && wanted !== "video").then(() => { document.documentElement.classList.add("ready"); peekTimer = setTimeout(peek, 4200); });

// for the console and tests
window.checksum = { go, names, at: () => at, next: () => groups[at]?.next() };
