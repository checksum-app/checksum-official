// Pick a look: the app's looks take turns on the phone, and the whole screen takes on their colour.

import { $, h, calm, lite } from "./util.js";

// colour: what the screen floods with. foil: the look's own home card, from its lit corner to its dark one.
const LOOKS = [
  { id: "checksum", name: "Checksum", colour: "#0C214A", foil: ["#379B76", "#295661", "#183048"] },
  { id: "vermilion", name: "Vermilion", colour: "#DE5039", foil: ["#E3B75E", "#8E6727", "#C0913B"] },
  { id: "cobalt", name: "Cobalt", colour: "#1C40D1", foil: ["#D2D5DD", "#7C8187", "#ABB1B8"] },
  { id: "marigold", name: "Marigold", colour: "#F5B71D", light: true, foil: ["#5E6168", "#3B3F44", "#3A3D45"] },
  { id: "racing", name: "Racing green", colour: "#13412F", foil: ["#D79167", "#80461F", "#B1693D"] },
  { id: "petal", name: "Petal", colour: "#F3A9BB", light: true, foil: ["#E9B39F", "#946453", "#C68E7A"] },
  { id: "mono", name: "Mono", colour: "#17191A", foil: ["#D2D5DD", "#7E8288", "#ACB2B9"] },
  { id: "ivory", name: "Ivory", colour: "#F3E9D0", light: true, foil: ["#6462CE", "#424281", "#251F5C"] },
  { id: "onyx", name: "Onyx & Gold", colour: "#1C1A17", foil: ["#E3B95F", "#8D6728", "#C0913B"] },
  { id: "lagoon", name: "Lagoon", colour: "#0A6E9A", foil: ["#3BA0BD", "#2E6987", "#144A61"] },
  { id: "blossom", name: "Blossom", colour: "#9E2B7A", foil: ["#D2659B", "#7D3A6E", "#571C4E"] },
  { id: "sage", name: "Sage", colour: "#4A6B1E", foil: ["#829F4E", "#506335", "#2F4018"] },
  { id: "midnight", name: "Midnight", colour: "#111336", foil: ["#6564CE", "#464384", "#24245D"] },
  { id: "deepsea", name: "Deep Sea", colour: "#0C4A61", foil: ["#3FA4BE", "#2D6480", "#17445F"] },
];

export default function looks({ section, phones, bg, tone }) {
  const title = $(".look-name", section);
  const strip = $(".chips", section);
  const flood = $(".flood", bg);
  const screen = h("div.ui.looks");
  phones.main.screen.append(screen);
  let at = 0;
  let timer = 0;
  let near = false;
  let view;

  const src = (l) => `assets/looks/${l.id}.webp`;
  const chips = LOOKS.map((l, i) => h("button.chip", { type: "button", "aria-label": l.name, style: `--a:${l.foil[0]};--b:${l.foil[1]};--c:${l.foil[2]}`, onclick: () => { show(i); play(i, 7000); } }));
  strip.append(...chips);

  function show(i, still) {
    at = (i + LOOKS.length) % LOOKS.length;
    const l = LOOKS[at];
    chips.forEach((c, k) => c.setAttribute("aria-pressed", k === at));
    const chip = chips[at];
    if (strip.scrollWidth > strip.clientWidth) strip.scrollTo({ left: chip.offsetLeft - strip.clientWidth / 2 + chip.offsetWidth / 2, behavior: still || calm ? "auto" : "smooth" });

    const img = h("img", { src: src(l), alt: "", width: 540, height: 1200 });
    screen.append(img);
    const wave = h("i", { style: `background:${l.colour}` });
    flood.append(wave);
    const done = () => { while (screen.children.length > 1) screen.firstChild.remove(); while (flood.children.length > 1) flood.firstChild.remove(); };
    if (still || calm) { done(); }
    else {
      const reach = Math.hypot(view.W, view.H);
      const from = `${view.cx}px ${view.cy}px`;
      if (lite) {
        // a disc that grows, and a plain fade: both cost the phone next to nothing
        wave.style.cssText += `;inset:auto;left:${view.cx - reach}px;top:${view.cy - reach}px;width:${reach * 2}px;height:${reach * 2}px;border-radius:50%`;
        wave.animate([{ transform: "scale(0)" }, { transform: "none" }], { duration: 950, easing: "cubic-bezier(.3,.1,.2,1)" }).finished.then(done, () => {});
        img.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 420, easing: "ease-out" });
      } else {
        wave.animate([{ clipPath: `circle(0px at ${from})` }, { clipPath: `circle(${reach}px at ${from})` }], { duration: 950, easing: "cubic-bezier(.3,.1,.2,1)" }).finished.then(done, () => {});
        img.animate([{ clipPath: "circle(0% at 50% 45%)" }, { clipPath: "circle(120% at 50% 45%)" }], { duration: 620, easing: "cubic-bezier(.3,.1,.2,1)" });
        phones.main.screen.animate([{ filter: "brightness(1.25)" }, { filter: "none" }], 500);
      }
    }
    title.textContent = l.name;
    title.classList.remove("swap");
    void title.offsetWidth;
    title.classList.add("swap");
    tone(l.light ? "light" : "dark");
    new Image().src = src(LOOKS[(at + 1) % LOOKS.length]);
  }

  function play(i, first = 2300) {
    clearTimeout(timer);
    if (calm) return;
    timer = setTimeout(() => { show(i + 1); play(at); }, first);
  }

  phones.main.el.addEventListener("click", () => { if (near) { show(at + 1); play(at, 5000); } });

  return {
    size(v) { view = v; },
    place(t) { if (Math.abs(t) >= 1 && (at || !screen.firstChild)) show(0, true); }, // ready for the next visit
    enter() { near = true; phones.main.el.classList.add("tappable"); flood.style.display = "block"; show(0, true); play(0, 1500); },
    leave() { near = false; clearTimeout(timer); phones.main.el.classList.remove("tappable"); flood.replaceChildren(); flood.style.display = ""; },
  };
}
