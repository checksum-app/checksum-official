// Fills in the download buttons from the latest GitHub release, shows the video tour if the
// release has one, and fades sections in as they scroll into view.

const REPO = "Anshveer-Singh/checksum-official";

async function latestRelease() {
  try {
    const r = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, {
      headers: { Accept: "application/vnd.github+json" },
    });
    return r.ok ? await r.json() : null;
  } catch {
    return null;
  }
}

function megabytes(bytes) {
  return `${(bytes / 1e6).toFixed(1)} MB`;
}

latestRelease().then((release) => {
  if (!release) return;
  const apk = release.assets.find((a) => /^checksum-.*\.apk$/.test(a.name));
  if (apk) {
    for (const a of document.querySelectorAll("[data-apk]")) a.href = apk.browser_download_url;
    for (const m of document.querySelectorAll("[data-meta]")) {
      m.textContent = `Version ${release.tag_name.replace(/^v/, "")} · ${megabytes(apk.size)} · Android 8.0 or newer`;
    }
  }
  const promo = release.assets.find((a) => a.name === "checksum-promo.mp4");
  if (promo) {
    const tour = document.querySelector("[data-tour]");
    tour.querySelector("video").src = promo.browser_download_url;
    tour.hidden = false;
  }
});

const seen = new IntersectionObserver((entries) => {
  for (const e of entries) {
    if (e.isIntersecting) {
      e.target.classList.add("in");
      seen.unobserve(e.target);
    }
  }
}, { threshold: 0.15 });

for (const el of document.querySelectorAll(".pillars > div, .feature, .steps li, .privacy > *, .faq details, .download > *")) {
  el.classList.add("reveal");
  seen.observe(el);
}
