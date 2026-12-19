// The download buttons and video tour come from the latest GitHub release. The rest is the
// page's motion: the hero phone's looks, the split you can try, and the feature tour.

const REPO = "checksum-app/checksum-official";
const reduce = matchMedia("(prefers-reduced-motion: reduce)").matches;
const $ = (s, root = document) => root.querySelector(s);
const $$ = (s, root = document) => [...root.querySelectorAll(s)];

// latest release
fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { Accept: "application/vnd.github+json" } })
  .then((r) => (r.ok ? r.json() : null))
  .then((release) => {
    if (!release) return;
    const apk = release.assets.find((a) => /^checksum-.*\.apk$/.test(a.name));
    if (apk) {
      for (const a of $$("[data-apk]")) a.href = apk.browser_download_url;
      const mb = (apk.size / 1e6).toFixed(1);
      for (const m of $$("[data-meta]")) m.textContent = `Version ${release.tag_name.replace(/^v/, "")} · ${mb} MB · Android 8.0 or newer`;
    }
    const promo = release.assets.find((a) => a.name === "checksum-promo.mp4");
    if (promo) {
      const tour = $("[data-tour]");
      $("video", tour).src = promo.browser_download_url;
      tour.hidden = false;
    }
  })
  .catch(() => {});

// header turns solid once the page scrolls
const bar = $(".bar");
const onScroll = () => bar.classList.toggle("solid", scrollY > 24);
addEventListener("scroll", onScroll, { passive: true });
onScroll();

// hero: the phone steps through the app's looks
const hero = $("[data-hero]");
const device = $("[data-device]");
const looks = $$("[data-look]");
const lookName = $(".look-name");
let at = 0;
let timer = 0;

function showLook(i) {
  looks[at].classList.remove("on");
  at = (i + looks.length) % looks.length;
  const img = looks[at];
  if (!img.src && img.dataset.src) img.src = img.dataset.src;
  img.classList.add("on");
  hero.style.setProperty("--look", img.dataset.color);
  $("[data-look-name]").textContent = img.dataset.name;
  $("[data-look-card]").textContent = `${img.dataset.card} card`;
  lookName.classList.remove("swap");
  void lookName.offsetWidth;
  lookName.classList.add("swap");
}
function play() {
  clearInterval(timer);
  if (!reduce) timer = setInterval(() => { if (looks[(at + 1) % looks.length].complete) showLook(at + 1); }, 2600);
}
addEventListener("load", () => {
  for (const img of looks) if (!img.src) img.src = img.dataset.src;
  play();
});
device.addEventListener("click", () => { showLook(at + 1); play(); });
new IntersectionObserver(([e]) => (e.isIntersecting ? play() : clearInterval(timer))).observe(hero);

// the phone leans toward the pointer, and the glass catches the light
if (!reduce && matchMedia("(pointer: fine)").matches) {
  hero.addEventListener("pointermove", (e) => {
    const r = hero.getBoundingClientRect();
    const x = (e.clientX - r.left) / r.width - 0.5;
    const y = (e.clientY - r.top) / r.height - 0.5;
    device.style.setProperty("--ry", `${-18 + x * 18}deg`);
    device.style.setProperty("--rx", `${5 - y * 10}deg`);
    device.style.setProperty("--gx", `${35 + x * 70}%`);
  });
  hero.addEventListener("pointerleave", () => {
    for (const p of ["--ry", "--rx", "--gx"]) device.style.removeProperty(p);
  });
}

// the split you can try: equal shares in whole paise, odd paise to the first names (as the app does)
const NAMES = ["Asha", "Dev", "Ira", "Meera", "Neha", "Raj", "Sara", "Vik"];
const amountInput = $("[data-amount]");
const countOut = $("[data-count]");
const stamp = $("[data-stamp]");
let people = 3;

function rupees(paise) {
  const whole = String(Math.floor(paise / 100));
  const grouped = whole.length > 3 ? `${whole.slice(0, -3).replace(/\B(?=(\d{2})+$)/g, ",")},${whole.slice(-3)}` : whole;
  return `₹${grouped}.${String(paise % 100).padStart(2, "0")}`;
}
function toPaise(text) {
  const m = text.replace(/[,\s₹]/g, "").match(/^(\d{0,9})(?:\.(\d{0,2}))?$/);
  if (!m || (!m[1] && !m[2])) return 0;
  return Number(m[1] || 0) * 100 + Number((m[2] || "").padEnd(2, "0"));
}
function renderSplit() {
  const total = toPaise(amountInput.value);
  const base = Math.floor(total / people);
  const odd = total - base * people;
  const rows = NAMES.slice(0, people).map((name, i) => ({ name, paise: base + (i < odd ? 1 : 0), extra: i < odd }));
  $("[data-rows]").innerHTML = rows
    .map((r, i) => `<li style="animation-delay:${i * 40}ms"><span class="who">${r.name}${r.extra ? "<small>+1 paisa</small>" : ""}</span><span class="amt">${rupees(r.paise)}</span></li>`)
    .join("");
  const sum = rows.reduce((s, r) => s + r.paise, 0);
  $("[data-total]").textContent = rupees(sum);
  $("[data-lines]").textContent = `${people} lines`;
  $("[data-check]").textContent = total ? (sum === total ? "adds up ✓" : "doesn't add up") : "enter an amount";
  countOut.textContent = people;
  stamp.classList.toggle("off", !total);
  stamp.classList.remove("thump");
  void stamp.offsetWidth;
  if (total) stamp.classList.add("thump");
}
amountInput.addEventListener("input", renderSplit);
for (const b of $$("[data-step]")) {
  b.addEventListener("click", () => {
    people = Math.min(NAMES.length, Math.max(2, people + Number(b.dataset.step)));
    renderSplit();
  });
}
renderSplit();

// feature tour: the sticky phone shows whichever feature is in the middle of the screen
const steps = $$(".step");
const shots = $$("[data-shot]");
const tourIo = new IntersectionObserver((entries) => {
  for (const e of entries) {
    if (!e.isIntersecting) continue;
    const id = e.target.dataset.stepId;
    for (const s of steps) s.classList.toggle("on", s === e.target);
    for (const img of shots) img.classList.toggle("on", img.dataset.shot === id);
  }
}, { rootMargin: "-45% 0px -45% 0px" });
for (const s of steps) tourIo.observe(s);

// still diagrams for people who'd rather not have motion
if (reduce) for (const svg of $$("svg.anim")) svg.pauseAnimations();

// things fade, rise or print in as they reach the screen
$$("tbody tr").forEach((tr, i) => tr.style.setProperty("--i", i));
const seen = new IntersectionObserver((entries) => {
  for (const e of entries) {
    if (e.isIntersecting) {
      e.target.classList.add("in");
      seen.unobserve(e.target);
    }
  }
}, { threshold: 0.15 });
for (const el of $$(".reveal, .mask, .print")) seen.observe(el);
