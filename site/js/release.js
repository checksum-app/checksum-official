// The download: the APK of the latest GitHub release, and the dialog that offers it on a computer.

import { $, $$ } from "./util.js";

const REPO = "checksum-app/checksum-official";
// The newest version when this was written. GitHub answers only so many questions an hour from one
// address, and phones on mobile data share theirs, so the buttons have a file without asking.
const KNOWN = "0.1.4";
const apple = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
const android = /Android/.test(navigator.userAgent);

export async function release() {
  const dialog = $(".get-dialog");

  for (const a of $$("[data-get]")) {
    a.addEventListener("click", (e) => {
      if (android) return; // straight to the file
      e.preventDefault();
      dialog.showModal();
    });
  }
  $(".close", dialog).addEventListener("click", () => dialog.close());
  dialog.addEventListener("click", (e) => { if (e.target === dialog) dialog.close(); });

  if (apple) {
    dialog.classList.add("note");
    $("p", dialog).textContent = "There's no iPhone app yet. Open this page on an Android phone to get it.";
  }

  const point = (url) => { for (const a of $$("[data-apk], [data-get]")) a.href = url; };
  point(`https://github.com/${REPO}/releases/download/v${KNOWN}/checksum-${KNOWN}.apk`);
  const answer = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { Accept: "application/vnd.github+json" } }).catch(() => null);
  if (!answer?.ok) return;
  const { assets } = await answer.json();
  const apk = assets.find((a) => /^checksum-.*\.apk$/.test(a.name));
  if (apk) point(apk.browser_download_url);
}
