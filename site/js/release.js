// The download: the APK of the latest GitHub release, and the dialog that offers it on a computer.

import { $, $$ } from "./util.js";

const REPO = "checksum-app/checksum-official";
const apple = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
const android = /Android/.test(navigator.userAgent);

export async function release() {
  const dialog = $(".get-dialog");
  const say = $("p", dialog);
  let ready = true;

  for (const a of $$("[data-get]")) {
    a.addEventListener("click", (e) => {
      if (android && ready) return; // straight to the file
      e.preventDefault();
      dialog.showModal();
    });
  }
  $(".close", dialog).addEventListener("click", () => dialog.close());
  dialog.addEventListener("click", (e) => { if (e.target === dialog) dialog.close(); });

  if (apple) {
    dialog.classList.add("note");
    say.textContent = "There's no iPhone app yet. Open this page on an Android phone to get it.";
  }

  const answer = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { Accept: "application/vnd.github+json" } }).catch(() => null);
  if (answer?.ok) {
    const { assets } = await answer.json();
    const apk = assets.find((a) => /^checksum-.*\.apk$/.test(a.name));
    if (apk) for (const a of $$("[data-apk], [data-get]")) a.href = apk.browser_download_url;
    document.documentElement.classList.add("released"); // the links to GitHub lead somewhere now
  } else if (answer?.status === 404) {
    // nothing published yet: say so, rather than send people to a missing page
    ready = false;
    dialog.classList.add("note");
    say.textContent = "The first version is being tested. It will be here soon.";
  }
}
