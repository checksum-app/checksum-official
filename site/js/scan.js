// Scan the receipt: a beam goes down a paper receipt and leaves the filled-in expense behind it.

import { h, icon, money, tween, script, easeOut, easeInOut, calm } from "./util.js";

const ITEMS = [["Masala dosa", 2, 9000], ["Filter coffee", 3, 4000], ["Paneer roll", 1, 16000], ["Lime soda", 2, 5000]];
const TAX = 2800;
const TOTAL = ITEMS.reduce((sum, [, n, each]) => sum + n * each, TAX);
const plain = (paise) => `${Math.trunc(paise / 100)}.${String(paise % 100).padStart(2, "0")}`;

export default function scan({ phones }) {
  const total = h("em", {}, "₹0");
  const rows = [
    ...ITEMS.map(([name, n, each]) => h("li", {}, h("b", {}, name, n > 1 ? h("small", {}, `×${n}`) : ""), h("span", {}, money(n * each)))),
    h("li.tax", {}, h("b", {}, "Tax"), h("span", {}, money(TAX))),
  ];
  const ui = h("div.ui.review", {},
    h("div.sum", {}, total, h("i.tick", {}, icon("M5 12.5 10 17.5 19.5 7"))),
    h("ul", {}, ...rows),
    h("i.save", {}, "Save"));
  phones.main.screen.append(ui);

  const line = (left, right, cls = "") => h(`p${cls}`, {}, h("span", {}, left), h("span", {}, right));
  const paper = h("div.paper", {},
    h("h3", {}, "CORNER CAFE"),
    h("div.lines", {},
      ...ITEMS.map(([name, n, each]) => line(`${n} ${name}`, plain(n * each))),
      line("GST 5%", plain(TAX))),
    line("TOTAL", plain(TOTAL), ".total"),
    h("i.barcode"));
  const beam = h("i.beam");
  phones.main.el.append(paper, beam);

  const el = phones.main.el;
  const cutTo = (y) => { for (const e of [paper, beam]) e.style.setProperty("--cut", y); };
  let stopTween = () => {};
  let here = false;

  const read = script(async (wait) => {
    el.classList.remove("read", "reading", "dropped");
    rows.forEach((r) => r.classList.remove("in"));
    total.textContent = "₹0";
    cutTo("0%");
    el.classList.add("scanning", "landing");
    await wait(900);
    el.classList.add("reading");
    stopTween = tween(1900, (t) => {
      const cut = easeInOut(t) * 0.6 + t * 0.4;
      cutTo(`${(cut * 104).toFixed(2)}%`);
      rows.forEach((r, i) => r.classList.toggle("in", cut > 0.36 + i * 0.105));
    });
    await wait(1900);
    el.classList.remove("reading");
    el.classList.add("read");
    stopTween = tween(650, (t) => { total.textContent = money(t < 1 ? Math.round((TOTAL * easeOut(t)) / 100) * 100 : TOTAL); });
    await wait(3600);
    if (!calm) read.play();
  });

  function tidy() {
    stopTween();
    el.classList.remove("scanning", "landing", "reading", "read", "dropped");
  }

  el.addEventListener("click", () => here && read.play());

  return {
    enter() { here = true; el.classList.add("tappable"); read.play(); },
    leave() {
      here = false;
      read.stop();
      stopTween();
      if (el.classList.contains("read")) el.classList.remove("scanning");
      el.classList.remove("tappable", "reading", "landing");
      el.classList.add("dropped"); // a receipt still being read falls off the phone
    },
    place(t) { if (Math.abs(t) >= 1) tidy(); },
  };
}
