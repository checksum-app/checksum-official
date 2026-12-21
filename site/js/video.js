// The video, played over the page. On a phone it fills the screen sideways.

import { $, $$ } from "./util.js";

export function video() {
  const box = $(".player");
  const film = $("video", box);
  const start = $(".start", box);
  const phone = matchMedia("(pointer: coarse)").matches;

  function play() {
    film.play().catch(() => { start.hidden = false; film.controls = false; }); // opened by a link, the browser wants a tap first
    // an iPhone does this by itself
    if (phone && film.requestFullscreen) film.requestFullscreen().then(() => screen.orientation?.lock?.("landscape")).catch(() => {});
  }

  function watch() {
    if (box.open) return;
    box.showModal();
    play();
  }

  for (const a of $$("[data-watch]")) a.addEventListener("click", (e) => { e.preventDefault(); watch(); });
  start.addEventListener("click", play);
  film.addEventListener("play", () => { start.hidden = true; film.controls = true; });
  $(".close", box).addEventListener("click", () => box.close());
  box.addEventListener("click", (e) => { if (e.target === box) box.close(); });
  box.addEventListener("close", () => film.pause());
  document.addEventListener("fullscreenchange", () => { if (phone && !document.fullscreenElement) box.close(); });
  film.addEventListener("ended", () => { if (document.fullscreenElement) document.exitFullscreen(); else box.close(); });
  return { watch, playing: () => box.open };
}
