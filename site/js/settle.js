// Settle up: a knot of debts is worked down to the fewest payments, and those are then paid.

import { g, h, money, script, tween, easeInOut, COLOUR } from "./util.js";

const PEOPLE = ["Dev", "Meera", "Raj", "Sara", "Vik"];
const DEBTS = [
  ["Dev", "Meera", 900], ["Meera", "Raj", 300], ["Sara", "Raj", 400], ["Sara", "Vik", 300], ["Vik", "Dev", 200],
  ["Dev", "Raj", 500], ["Vik", "Meera", 400], ["Meera", "Sara", 200],
];

/** Pairs the largest debt with the largest credit until nobody owes anything, as the app does. */
function fewest(debts) {
  const net = Object.fromEntries(PEOPLE.map((p) => [p, 0]));
  for (const [from, to, rupees] of debts) { net[from] -= rupees; net[to] += rupees; }
  const payments = [];
  for (;;) {
    const order = PEOPLE.slice().sort((a, b) => net[a] - net[b] || (a < b ? -1 : 1));
    const [from, to] = [order[0], order.at(-1)];
    const rupees = Math.min(-net[from], net[to]);
    if (rupees <= 0) return payments;
    payments.push([from, to, rupees]);
    net[from] += rupees;
    net[to] -= rupees;
  }
}
const PAYMENTS = fewest(DEBTS);

export default function settle({ stage }) {
  const box = stage.querySelector(".v-settle");
  const svg = g("svg");
  const count = h("div.count");
  box.append(svg, count);

  let view;
  let radius = 40;
  let people = {};
  let raw = [];
  let few = [];
  let stops = [];

  /** A curved arrow from one person to another, bowing away from the middle. */
  function arrow([from, to, rupees], thick, bend, type) {
    const [a, b] = [people[from], people[to]];
    const mid = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    const [dx, dy] = [b.x - a.x, b.y - a.y];
    const away = (mid.x - view.w / 2) * -dy + (mid.y - view.h / 2) * dx > 0 ? 1 : -1;
    const c = { x: mid.x - dy * bend * away, y: mid.y + dx * bend * away };
    const trim = (p, d) => { const l = Math.hypot(c.x - p.x, c.y - p.y); return { x: p.x + ((c.x - p.x) / l) * d, y: p.y + ((c.y - p.y) / l) * d }; };
    const head = 8 + thick * 1.5;
    const s = trim(a, radius + 6);
    const e = trim(b, radius + 6 + head);
    const line = g("path.line", { d: `M${s.x} ${s.y}Q${c.x} ${c.y} ${e.x} ${e.y}`, "stroke-width": thick, pathLength: 1 });
    const angle = (Math.atan2(b.y - c.y, b.x - c.x) * 180) / Math.PI;
    const tip = g("path.tip", { d: `M${head} 0L${-head * 0.45} ${head * 0.72}V${-head * 0.72}Z` });
    const label = g("text.owed", { "font-size": type }, money(rupees * 100));
    const along = (t) => ({ x: (1 - t) ** 2 * s.x + 2 * t * (1 - t) * c.x + t * t * e.x, y: (1 - t) ** 2 * s.y + 2 * t * (1 - t) * c.y + t * t * e.y, rx: thick / 2, ry: thick / 2 });
    const el = g("g.debt", {}, line, g("g", { transform: `translate(${e.x} ${e.y}) rotate(${angle})` }, tip));
    return { el, line, label, from, to, along, head: { ...e, rx: head * 0.75, ry: head * 0.75 } };
  }

  /** Puts each amount on its arrow where it's clearest of the other arrows, amounts, people and the number in the middle. */
  function label(arrows, type) {
    const steps = Array.from({ length: 25 }, (_, k) => 0.14 + k * 0.03);
    const small = Math.min(view.w, view.h);
    const taken = [...Object.values(people).map((p) => ({ ...p, rx: radius, ry: radius })), { x: view.w / 2, y: view.h / 2, rx: small * 0.06, ry: small * 0.075 }];
    for (const a of arrows) {
      const half = { rx: a.label.textContent.length * type * 0.29, ry: type * 0.42 };
      const near = [...taken, ...arrows.filter((b) => b !== a).flatMap((b) => [b.head, ...steps.map(b.along)])];
      const room = (p) => Math.min(...near.map((q) => Math.max(Math.abs(p.x - q.x) - q.rx - half.rx, Math.abs(p.y - q.y) - q.ry - half.ry)));
      // enough room is enough: past that, the nearer to the middle of the arrow the better
      const score = (t) => Math.min(room(a.along(t)), type) - Math.abs(t - 0.5) * type * 0.4;
      const { x, y } = a.along(steps.reduce((best, t) => (score(t) > score(best) ? t : best)));
      a.label.setAttribute("x", x);
      a.label.setAttribute("y", y);
      taken.push({ x, y, ...half });
    }
  }

  function build() {
    const { w, h: height, wide } = view;
    svg.setAttribute("viewBox", `0 0 ${w} ${height}`);
    radius = Math.max(29, Math.min(w, height) * (wide ? 0.088 : 0.1));
    const r = wide ? { x: Math.min(w * 0.4, height * 0.4), y: Math.min(w * 0.4, height * 0.39) } : { x: w * 0.5 - radius - 14, y: height * 0.5 - radius - 6 };
    people = {};
    const dots = PEOPLE.map((name, i) => {
      const a = (i / PEOPLE.length) * Math.PI * 2 - Math.PI / 2;
      const p = { x: w / 2 + Math.cos(a) * r.x, y: height / 2 + Math.sin(a) * r.y + r.y * 0.05 };
      const el = g("g.person", { transform: `translate(${p.x} ${p.y})` },
        g("g.pop", { style: `--i:${i}` },
          g("circle", { r: radius, fill: COLOUR[name] }),
          g("text.initial", { "font-size": radius * 0.54 }, name),
          g("path.done", { d: `M${-radius * 0.42} ${radius * 0.02}L${-radius * 0.1} ${radius * 0.34}L${radius * 0.46} ${-radius * 0.32}`, pathLength: 1 })));
      people[name] = { ...p, el };
      return el;
    });
    // the more money, the thicker the arrow
    const size = Math.min(1, Math.min(w, height) / 700);
    const thick = (rupees) => (1.8 + rupees / 95) * (0.25 + 0.75 * size);
    const type = { raw: Math.max(14, radius * 0.36), few: Math.max(19, radius * 0.5) };
    raw = DEBTS.map((d) => arrow(d, thick(d[2]), 0.07, type.raw));
    few = PAYMENTS.map((d) => arrow(d, thick(d[2]) * 1.15 + 1.5 * size, 0.09, type.few));
    label(raw, type.raw);
    label(few, type.few);
    // amounts go on top of every arrow, so none is crossed out
    svg.replaceChildren(
      ...[["raw", raw], ["few", few]].flatMap(([name, list]) => [g(`g.${name}`, {}, ...list.map((d) => d.el)), g(`g.${name}`, {}, ...list.map((d) => d.label))]),
      ...dots, g("g.cashes"));
    for (const list of [raw, few]) list.forEach((d, i) => [d.el, d.label].forEach((e) => e.style.setProperty("--i", i)));
  }

  const say = (n) => {
    if (count.textContent === String(n)) return;
    count.replaceChildren(h("b", {}, String(n)));
  };

  function pay({ line, from, to }) {
    const cash = g("g.cash", {}, g("circle", { r: radius * 0.52 }), g("text", { "font-size": radius * 0.62 }, "₹"));
    svg.lastChild.append(cash);
    const length = line.getTotalLength();
    stops.push(tween(820, (t) => {
      const p = line.getPointAtLength(length * easeInOut(t));
      cash.setAttribute("transform", `translate(${p.x} ${p.y}) scale(${1 + Math.sin(Math.PI * t) * 0.35})`);
      line.style.strokeDashoffset = -easeInOut(t);
    }, () => {
      cash.remove();
      people[to].el.classList.add("hit");
      people[from].el.classList.add("paid");
      setTimeout(() => people[to].el.classList.remove("hit"), 500);
    }));
  }

  const scene = script(async (wait, step) => {
    stops.forEach((s) => s());
    stops = [];
    svg.lastChild.replaceChildren();
    box.classList.remove("settled");
    few.forEach((d) => { d.line.style.strokeDashoffset = ""; d.el.classList.remove("gone"); d.label.classList.remove("gone"); });
    PEOPLE.forEach((p) => people[p].el.classList.remove("paid", "hit"));
    if (step === 0) {
      box.dataset.step = "raw";
      say(DEBTS.length);
      return;
    }
    if (step === 1) {
      say(DEBTS.length);
      box.dataset.step = "gather";
      await wait(520);
      box.dataset.step = "few";
      for (let n = DEBTS.length - 1; n >= PAYMENTS.length; n--) { say(n); await wait(95); }
      return;
    }
    box.dataset.step = "few";
    say(PAYMENTS.length);
    await wait(700);
    for (let i = 0; i < few.length; i++) {
      few[i].el.classList.add("gone");
      few[i].label.classList.add("gone");
      pay(few[i]);
      await wait(620);
      say(PAYMENTS.length - i - 1 || "");
    }
    await wait(420);
    PEOPLE.forEach((p) => people[p].el.classList.add("paid"));
    box.classList.add("settled");
  });

  return {
    ms: [3600, 4200, 5600],
    size(v) { view = v; build(); },
    enter() { box.classList.add("on"); },
    leave() { scene.stop(); box.classList.remove("on", "settled"); box.dataset.step = ""; count.replaceChildren(); },
    place(t) {
      box.style.visibility = Math.abs(t) >= 1 ? "hidden" : "visible";
      box.style.transform = `translate3d(0, ${(-t * view.H * 0.9).toFixed(1)}px, 0) scale(${(1 - Math.abs(t) * 0.25).toFixed(3)}) rotate(${(t * -14).toFixed(2)}deg)`;
    },
    show(i) { scene.play(i); },
  };
}
