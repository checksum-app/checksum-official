// The pages that are read: the download button, this page's place in the rail, a link that opens
// one question, and the parts of the video.

import { $, $$ } from "./util.js";
import { release } from "./release.js";

release();

const nav = $(".rail nav");
const here = $("[aria-current]", nav);
const marker = $(".marker");
function mark() {
  marker.style.opacity = here?.offsetWidth ? 1 : 0; // on a wide screen this page may be in the list under the features instead
  if (!here?.offsetWidth) return;
  if (getComputedStyle(nav).flexDirection === "row") {
    marker.style.transform = `translateX(${here.offsetLeft + here.offsetWidth / 2 - 15}px)`;
    nav.scrollLeft = here.offsetLeft + here.offsetWidth / 2 - nav.clientWidth / 2;
  } else marker.style.transform = `translateY(${here.offsetTop + here.offsetHeight / 2 - 13}px)`;
}
mark();
document.fonts.ready.then(mark);
addEventListener("resize", mark);

function open() {
  const asked = location.hash && document.getElementById(location.hash.slice(1));
  if (asked?.tagName !== "DETAILS") return;
  asked.open = true;
  asked.scrollIntoView();
}
open();
addEventListener("hashchange", open);

const film = $(".film video");
for (const part of $$(".parts button")) {
  part.addEventListener("click", () => {
    film.currentTime = +part.value;
    film.play();
    film.scrollIntoView({ behavior: "smooth", block: "center" });
  });
}
