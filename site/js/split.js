// Split any bill: one bill is cut into five bands, each as tall as that person's share.
// Tapping a band leaves that person out.

import { h, icon, allot, money, tween, lerp, easeOut, clamp, script, COLOUR } from "./util.js";

const BILL = 240000;
const PEOPLE = [
  { name: "Dev", items: ["bowl"] },
  { name: "Meera", items: ["fish", "glass"] },
  { name: "Raj", items: ["cup"] },
  { name: "Sara", items: ["slice", "glass"] },
  { name: "Vik", items: ["cake"] },
];
const WAYS = [
  { shares: [1, 1, 1, 1, 1] },
  { shares: [1, 2, 1, 3, 1], with: "heads" }, // Meera came as two, Sara as three
  { shares: [80000, 25000, 60000, 35000, 40000], typed: true },
  { shares: [42000, 69000, 38000, 51000, 40000], with: "items" },
];
const HEAD = "M12 11.6a4.1 4.1 0 1 0 0-8.2 4.1 4.1 0 0 0 0 8.2ZM3.8 21c.3-4.3 3.7-6.6 8.2-6.6s7.9 2.3 8.2 6.6";
const ICONS = {
  bowl: "M3 11h18a9 9 0 0 1-6 8.4V21H9v-1.6A9 9 0 0 1 3 11ZM9.5 7.5c0-1.6 1.4-1.6 1.4-3.2M14 7.5c0-1.6 1.4-1.6 1.4-3.2",
  cup: "M5 8h11v6a5 5 0 0 1-5 5h-1a5 5 0 0 1-5-5V8ZM16 10h2a2.5 2.5 0 0 1 0 5h-2.2M4.5 22h12",
  glass: "M6 4h12l-1.6 16H7.6L6 4ZM6.7 10.5h10.6",
  slice: "M3.5 7.5C8.5 4 15.5 4 20.5 7.5L12 21 3.5 7.5ZM10 10.6h.01M14 11h.01M12 15h.01",
  fish: "M3 12c3-5 9-6.5 14-2.5L21 6.5v11l-4-3C12 18.5 6 17 3 12ZM7.8 11.2h.01",
  cake: "M4 20v-6.5a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2V20H4ZM4 15.8c2.7 2 5.3 2 8 0s5.3-2 8 0M12 11.5V8M12 5.2v-.7",
};

export default function split({ section, stage }) {
  const box = stage.querySelector(".v-split");
  const bands = PEOPLE.map((p, i) => {
    const amount = h("em");
    const heads = Array.from({ length: WAYS[1].shares[i] }, () => icon(HEAD));
    const items = p.items.map((n) => icon(ICONS[n]));
    const el = h("button.band", { type: "button", style: `--c:${COLOUR[p.name]};--i:${i}`, onclick: () => tap(i) },
      h("span.bill", { "aria-hidden": "true" }, money(BILL)), h("i.skin"),
      h("b", {}, p.name), h("span.icons.heads", {}, ...heads), h("span.icons.items", {}, ...items), amount);
    return { ...p, el, amount, icons: { heads, items }, has: 0 };
  });
  const slashes = [1, 2, 3, 4].map((i) => h("i.slash", { style: `--i:${i}` }));
  box.append(...bands.map((b) => b.el), ...slashes);
  box.classList.add("whole");

  let way = 0;
  let out = new Set();
  let stopCount = () => {};
  let opened = false;

  function share() {
    const { shares } = WAYS[way];
    const weights = shares.map((s, i) => (out.has(i) ? 0 : s));
    return allot(BILL, weights);
  }

  /** Lays the bands out for the current way and counts the amounts over to it. */
  function lay() {
    const { with: icons, typed } = WAYS[way];
    const to = share();
    const from = bands.map((b) => b.has);
    stopCount();
    box.classList.toggle("by-heads", icons === "heads");
    box.classList.toggle("by-items", icons === "items");
    bands.forEach((b, i) => {
      const gone = out.has(i);
      b.el.style.flexGrow = Math.max(to[i] / BILL, 0.0001);
      b.el.style.setProperty("--len", money(to[i]).length + (icons && !gone ? 1.6 * b.icons[icons].length : 0)); // the longer the line, the smaller its amount
      b.el.classList.toggle("out", gone);
      b.el.setAttribute("aria-pressed", !gone);
      b.el.setAttribute("aria-label", `${b.name}, ${money(to[i])}`);
    });
    if (typed) {
      // typed in figure by figure, the way you'd enter them
      const text = to.map((v) => money(v));
      box.classList.add("typing");
      stopCount = tween(900, (t) => bands.forEach((b, i) => { b.amount.textContent = text[i].slice(0, 1 + Math.ceil(clamp(t * 1.15 - i * 0.03) * (text[i].length - 1))); }), () => { box.classList.remove("typing"); });
    } else {
      box.classList.remove("typing");
      stopCount = tween(750, (t) => bands.forEach((b, i) => { b.amount.textContent = money(t < 1 ? Math.round(lerp(from[i], to[i], easeOut(t)) / 100) * 100 : to[i]); }));
    }
    bands.forEach((b, i) => { b.has = to[i]; });
  }

  function toggle(i) {
    if (out.has(i)) out.delete(i);
    else if (out.size < PEOPLE.length - 1) out.add(i);
    lay();
  }

  function tap(i) {
    if (!opened) return;
    demo.stop();
    stage.dispatchEvent(new Event("hold"));
    toggle(i);
  }

  function reset() {
    stopCount();
    box.className = "v v-split whole";
    opened = false;
    bands.forEach((b) => { b.has = 0; b.amount.textContent = "₹0"; b.el.style.flexGrow = 0.2; b.el.classList.remove("out"); });
  }

  // the bill lands whole, is cut, and the pieces take their colours
  const open = script(async (wait) => {
    reset();
    await wait(420);
    box.classList.add("slashed");
    await wait(330);
    box.classList.add("cut");
    await wait(380);
    box.classList.remove("whole", "cut");
    opened = true;
    lay();
    demo.play();
  });

  // someone wasn't there: a tap leaves them out, another brings them back
  const demo = script(async (wait) => {
    await wait(1500);
    press(4);
    await wait(260);
    toggle(4);
    await wait(1500);
    press(4);
    await wait(260);
    toggle(4);
  });

  function press(i) {
    const dot = h("i.press");
    bands[i].el.append(dot);
    setTimeout(() => dot.remove(), 900);
  }

  return {
    ms: [5600, 3800, 3800, 4400],
    enter() { way = 0; out = new Set(); open.play(); },
    leave() { open.stop(); demo.stop(); },
    place(t) {
      if (Math.abs(t) >= 1) reset();
      box.style.visibility = Math.abs(t) >= 1 ? "hidden" : "visible";
      box.style.transform = `translate3d(0, ${(-t * 100).toFixed(2)}%, 0)`;
      bands.forEach((b, i) => { b.el.style.translate = t < 0 ? `0 ${(-t * i * 70).toFixed(1)}px` : ""; }); // the bands arrive spread out
    },
    show(i, byHand) {
      if (i === 0 && !byHand) return; // the opening shows this one
      demo.stop();
      way = i;
      out = new Set();
      if (!opened) { open.stop(); box.className = "v v-split"; opened = true; }
      lay();
    },
  };
}
