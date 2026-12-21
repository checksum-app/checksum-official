// Sync without internet: an expense added on one phone turns up on the other two, carried
// the way the chosen method carries it.

import { h, icon, money, script, COLOUR, calm } from "./util.js";

const OWNERS = ["Meera", "Raj", "Vik"]; // left, middle, right
const EARLIER = [
  { by: "Vik", what: "Taxi", paise: 90000 },
  { by: "Meera", what: "Breakfast", paise: 120000 },
  { by: "Raj", what: "Hotel", paise: 1840000 },
  { by: "Vik", what: "Scooters", paise: 240000 },
];
const EXPENSES = [
  { by: "Raj", what: "Dinner", paise: 684000 },
  { by: "Meera", what: "Sunset cruise", paise: 520000 },
  { by: "Vik", what: "Fuel", paise: 190000 },
  { by: "Raj", what: "Ferry", paise: 160000 },
  { by: "Meera", what: "Beach lunch", paise: 545000 },
  { by: "Vik", what: "Snorkelling", paise: 320000 },
];
const FILE = "M7 3h7l5 5v13H7V3ZM14 3v5h5";

/** One phone's group chat, seen by its owner: their own expenses sit on the right. */
function chat(owner) {
  const list = h("div.list");
  const el = h("div.ui.chat", {}, h("header", {}, "Goa trip"), list, h("div.over"));
  function add({ by, what, paise }, still) {
    const bubble = h(`div.bubble${by === owner ? ".mine" : ""}`, { style: `--c:${COLOUR[by]}` },
      by === owner ? "" : h("i", {}, by[0]), h("p", {}, what, h("em", {}, money(paise))));
    list.append(bubble);
    while (list.children.length > 6) list.firstChild.remove();
    if (still || calm) return;
    const up = bubble.offsetHeight + parseFloat(getComputedStyle(list).rowGap || 0);
    for (const b of list.children) if (b !== bubble) b.animate([{ transform: `translateY(${up}px)` }, { transform: "none" }], { duration: 520, easing: "cubic-bezier(.2,.9,.3,1.1)" });
    bubble.animate([{ transform: "scale(.3)", opacity: 0 }, { transform: "scale(1.06)", opacity: 1, offset: 0.6 }, { transform: "none" }], { duration: 560, easing: "ease-out" });
  }
  return { el, list, add, over: el.lastChild };
}

export default function sync({ stage, phones }) {
  const layer = stage.querySelector(".v-sync");
  const set = [phones.left, phones.main, phones.right];
  const chats = OWNERS.map(chat);
  chats.forEach((c, i) => set[i].screen.append(c.el));

  const reset = () => chats.forEach((c) => { c.list.replaceChildren(); EARLIER.forEach((e) => c.add(e, true)); });
  reset();

  let next = 0;
  let method = 0;
  let view;

  const spot = (i) => { const p = phones.places()[i]; return { ...p, x: view.cx + p.x, y: view.cy + p.y }; };
  const fly = (el, frames, options) => { if (calm) return; layer.append(el); el.animate(frames, { fill: "both", ...options }).finished.then(() => el.remove(), () => {}); };
  const bump = (i) => set[i].screen.animate([{ boxShadow: "inset 0 0 0 0 #34D399" }, { boxShadow: "inset 0 0 0 .7em #34D399", offset: 0.3 }, { boxShadow: "inset 0 0 0 0 #34D399" }], 800);

  /** The frames of a flight from a to b that arches `high` px above the straight way; `turn` adds a spin or a size. */
  const arc = (a, b, high, turn) => Array.from({ length: 17 }, (_, k) => {
    const t = k / 16;
    return { transform: `translate(${(b.x - a.x) * t}px, ${(b.y - a.y) * t - high * 4 * t * (1 - t)}px) ${turn(t)}`, opacity: k % 16 ? 1 : 0 };
  });

  /** How each method travels. Every one resolves when it reaches the other phones. */
  const carry = [
    // Wi-Fi: rings spread from the phone and wash over the others
    async (from, to, wait) => {
      const a = spot(from);
      const reach = Math.max(...to.map((i) => Math.abs(spot(i).x - a.x))) * 2.7;
      for (let k = 0; k < 4; k++) fly(h("i.ring", { style: `left:${a.x}px;top:${a.y}px;width:${reach}px;height:${reach}px` }), [{ transform: "scale(.08)", opacity: 1 }, { transform: "scale(1)", opacity: 0 }], { duration: 1500, delay: k * 200, easing: "cubic-bezier(.2,.6,.4,1)" });
      await wait(760);
    },
    // Bluetooth: the phones move close and strings of beads hop from one to the others
    async (from, to, wait) => {
      phones.stand(0.9, [7, 0, -7]);
      await wait(380);
      const top = (i) => { const p = spot(i); return { x: p.x, y: p.y - p.h * 0.47 }; };
      const a = top(from);
      for (const i of to) {
        const b = top(i);
        const frames = arc(a, b, 36 + Math.abs(b.x - a.x) * 0.16, (t) => `scale(${0.4 + 2.4 * t * (1 - t)})`);
        for (let k = 0; k < 12; k++) fly(h("i.bead", { style: `left:${a.x}px;top:${a.y}px` }), frames, { duration: 760, delay: k * 66, easing: "linear" });
      }
      await wait(1000);
    },
    // QR code: one phone shows it, the others turn to it and read it
    async (from, to, wait) => {
      const turn = [0, 0, 0];
      for (const i of to) turn[i] = from < i ? -24 : 24;
      if (from !== 1) turn[1] = from === 0 ? -16 : 16;
      phones.stand(1, turn);
      chats[from].over.append(h("div.code", {}, h("img", { src: "assets/qr.svg", alt: "" })));
      await wait(420);
      for (const i of to) chats[i].over.append(h("div.finder", {}, h("img", { src: "assets/qr.svg", alt: "" }), h("i.corners"), h("i.scanline")));
      await wait(1250);
      for (const i of to) chats[i].over.firstChild?.classList.add("got");
      await wait(420);
      chats.forEach((c) => c.over.replaceChildren());
    },
    // File: it's sent over like any other attachment
    async (from, to, wait) => {
      const a = spot(from);
      for (const i of to) {
        const b = spot(i);
        const frames = arc(a, b, view.h * 0.3, (t) => `rotate(${(b.x > a.x ? 1 : -1) * (t * 380 - 10)}deg) scale(${0.5 + 2.2 * t * (1 - t)})`);
        fly(h("i.file", { style: `left:${a.x}px;top:${a.y}px` }, icon(FILE)), frames, { duration: 1050, easing: "cubic-bezier(.45,.05,.55,.95)" });
      }
      await wait(1000);
    },
  ];

  const run = script(async (wait, sender) => {
    clear();
    let item = EXPENSES[next % EXPENSES.length];
    if (sender !== undefined) { while (item.by !== OWNERS[sender]) item = EXPENSES[++next % EXPENSES.length]; }
    next++;
    const from = OWNERS.indexOf(item.by);
    const to = [0, 1, 2].filter((i) => i !== from);
    await wait(420);
    chats[from].add(item);
    await wait(620);
    await carry[method](from, to, wait);
    to.forEach((i) => { chats[i].add(item); bump(i); });
    await wait(500);
    phones.stand(1);
    await wait(1700);
    if (!calm) run.play(); // keep sending with this method until another is picked
  });

  function clear() {
    layer.replaceChildren();
    chats.forEach((c) => c.over.replaceChildren());
    phones.stand(1);
  }

  set.forEach((p, i) => p.el.addEventListener("click", () => {
    if (!p.el.classList.contains("sends")) return;
    stage.dispatchEvent(new Event("hold"));
    run.play(i);
  }));

  return {
    ms: [4200, 4400, 4900, 4300],
    size(v) { view = v; },
    enter() {
      set.forEach((p) => p.el.classList.add("sends"));
      next = 0;
    },
    place(t) { if (Math.abs(t) >= 1) reset(); },
    leave() { run.stop(); clear(); set.forEach((p) => p.el.classList.remove("sends")); },
    show(i) { method = i; run.play(); },
  };
}
