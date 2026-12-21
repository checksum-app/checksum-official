// First screen: the app's home, scrolling by itself on the phone.

import { h } from "./util.js";

export default function start({ phones }) {
  const home = h("div.ui.home", {},
    h("div.roll", {}, h("img", { src: "assets/shots/home_tall.webp", alt: "", width: 540, height: 2024 }), h("i.foil")),
    h("img.bar", { src: "assets/shots/status.webp", alt: "", width: 540, height: 64 }),
    h("i.fab", {}, "New group"));
  phones.main.screen.append(home);
  return {
    enter() { phones.main.screen.dataset.ui = "home"; },
    place(t) { home.classList.toggle("live", Math.abs(t) < 1); },
  };
}
