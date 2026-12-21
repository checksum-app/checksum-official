// The questions page: the download button, and the dock scrolled to this page's tab.

import { $ } from "./util.js";
import { release } from "./release.js";

release();
const nav = $(".rail nav");
const here = $("[aria-current]", nav);
const marker = $(".marker");
function mark() {
  if (!here.offsetWidth) return; // the wide layout lists this page under the features instead
  marker.style.opacity = 1;
  marker.style.transform = `translateX(${here.offsetLeft + here.offsetWidth / 2 - 15}px)`;
  nav.scrollLeft = here.offsetLeft + here.offsetWidth / 2 - nav.clientWidth / 2;
}
mark();
document.fonts.ready.then(mark);
addEventListener("resize", mark);
