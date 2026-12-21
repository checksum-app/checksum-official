// The 3D phones and where they stand in each scene.

import { h, lerp, smooth, clamp, calm, lite } from "./util.js";

const GLYPHS = ["$", "€", "£", "₹", "¥", "₩", "₺"];

/** What the travelling phone shows in each scene. */
const SCREENS = { start: "home", scan: "review", sync: "chat", looks: "looks" };

/** A phone built from stacked slabs. 1em is 1/36 of its screen's width. */
class Phone {
  constructor(name, layers) {
    this.screen = h("div.screen");
    const slabs = Array.from({ length: layers }, (_, i) => h("i.slab", { style: `--z:${(i + 1) / layers}` }));
    slabs.at(-1).classList.add("back");
    this.el = h(`div.phone.${name}`, {}, ...slabs, h("i.face"), this.screen, (this.glare = h("i.glare")));
  }

  /** x, y in px from the middle of the stage; angles in degrees. Each phone has a 3D space of its own. */
  put({ x, y, s, rx, ry, rz }) {
    this.el.style.transform =
      `translate(${x.toFixed(1)}px, ${y.toFixed(1)}px) perspective(1700px) scale(${s.toFixed(4)}) rotateX(${rx.toFixed(2)}deg) rotateY(${ry.toFixed(2)}deg) rotateZ(${rz.toFixed(2)}deg)`;
    if (!lite) this.glare.style.setProperty("--gx", `${(50 + ry * 1.7).toFixed(1)}%`);
  }

  show(on) {
    if (on !== this.on) { this.on = on; this.el.style.visibility = on ? "visible" : "hidden"; }
  }
}

/**
 * All the phones: one that travels through the scenes, and two that fan out from behind it
 * to sync. `names` is the order of the scenes.
 */
export function makePhones(root, names) {
  const main = new Phone("main", lite ? 1 : 7);
  const left = new Phone("left", lite ? 1 : 4);
  const right = new Phone("right", lite ? 1 : 4);
  const coins = GLYPHS.map((c, i) => h(`i.coin.${["green", "pale", "deep"][i % 3]}`, {}, c));
  root.append(left.el, right.el, main.el, ...coins);

  let poses = {};
  let view;
  let fan = { x: 0, s: 0 };
  let unit = 0;
  const tilt = { x: 0, y: 0, tx: 0, ty: 0 };
  /** How the side phones stand while syncing: how far out, and how much they turn to the sender. */
  const stand = { spread: 1, turn: [0, 0, 0], to: { spread: 1, turn: [0, 0, 0] } };

  function size(v) {
    view = v;
    const { w, h: height, wide } = v;
    // the biggest the phone ever gets, so scaling only ever shrinks it and it stays sharp
    const tall = wide ? Math.min(height * 0.87, w * 1.5) : Math.min(w * 1.78, v.H * 1.05);
    unit = tall / 81.8;
    root.style.setProperty("--u", `${unit}px`);
    const fit = Math.min(1, height / tall);
    const under = v.startText + tall / 2 + 34 - v.cy; // on a phone it stands under the first screen's button
    poses = wide
      ? {
          start: { x: 0, y: 0, s: 1, rx: 7, ry: -25, rz: 5 },
          scan: { x: 0, y: 0, s: 0.95, rx: 6, ry: -13, rz: -4 },
          sync: { x: 0, y: 0, s: Math.min(1, (w * 0.4) / (37.8 * unit)), rx: 3, ry: 0, rz: 0 },
          looks: { x: 0, y: 0, s: 0.98, rx: 6, ry: 18, rz: -4 },
        }
      : {
          start: { x: w * 0.02, y: under, s: 1, rx: 12, ry: -17, rz: 4 },
          scan: { x: 0, y: 0, s: fit * 0.97, rx: 6, ry: -11, rz: -3 },
          sync: { x: 0, y: 0, s: Math.min(fit * 0.92, 0.65), rx: 3, ry: 0, rz: 0 },
          looks: { x: 0, y: 0, s: fit * 0.9, rx: 5, ry: 15, rz: -3 },
        };
    // side by side when there is room, else tucked behind
    fan = wide ? { x: Math.min(w * 0.345, tall * 0.43), s: poses.sync.s * 0.82 } : { x: w * 0.325, s: poses.sync.s * 0.78 };
  }

  /** Between two scenes with a phone it glides; next to one without, it leaves upwards or rises from below. */
  function poseAt(p) {
    const i = Math.min(Math.floor(p), names.length - 1);
    const f = p - i;
    const a = poses[names[i]];
    const b = poses[names[i + 1]];
    if (a && (b || f === 0)) {
      if (f === 0) return { ...a };
      const t = smooth(f);
      return Object.fromEntries(Object.keys(a).map((k) => [k, lerp(a[k], b[k], t)]));
    }
    const away = view.H * 1.15;
    if (a) return { ...a, y: a.y - away * f, rx: a.rx + 16 * f };
    if (b) return { ...b, y: b.y + away * (1 - f), rx: b.rx - 16 * (1 - f) };
    return null;
  }

  /** p is the place in the deck: 0 is the first scene, 2.5 halfway from the third to the fourth. */
  function draw(p, now) {
    const pose = poseAt(p);
    main.show(!!pose);
    const sync = names.indexOf("sync");
    const open = clamp(1 - Math.abs(p - sync));
    const fanned = !!pose && open > 0;
    left.show(fanned);
    right.show(fanned);
    drawCoins(p, now);
    if (!pose) return;

    // on its way in or out it already shows, or still shows, that scene's screen
    const i = Math.floor(p);
    const [a, b] = [SCREENS[names[i]], SCREENS[names[i + 1]]];
    const ui = a && b ? (p - i < 0.5 ? a : b) : a || b;
    if (ui !== main.ui) { main.ui = ui; main.screen.dataset.ui = ui; }

    const sway = calm ? 0 : Math.sin(now / 1500);
    tilt.x = lerp(tilt.x, tilt.tx, 0.07);
    tilt.y = lerp(tilt.y, tilt.ty, 0.07);
    for (let i = 0; i < 3; i++) stand.turn[i] = lerp(stand.turn[i], stand.to.turn[i], 0.08);
    stand.spread = lerp(stand.spread, stand.to.spread, 0.08);
    const lift = sway * unit * 0.7;
    main.put({ ...pose, y: pose.y + lift, rx: pose.rx - tilt.y * 5, ry: pose.ry + sway * 1.6 + tilt.x * 8 + stand.turn[1] * open });

    if (fanned) {
      const t = smooth(open);
      const x = fan.x * stand.spread * t;
      const s = lerp(pose.s * 0.86, fan.s, t);
      const gone = p > sync ? (p - sync) * view.H * 0.25 : 0; // the outer two leave a little faster
      const side = (dir, turn) => ({
        x: pose.x + dir * x, y: pose.y - gone + unit * 2 * t - sway * unit * 0.6, s,
        rx: pose.rx, ry: -dir * 25 * t + turn * t + tilt.x * 6, rz: dir * 1.5 * t,
      });
      left.put(side(-1, stand.turn[0]));
      right.put(side(1, stand.turn[2]));
    }
  }

  /** Currencies ride around the phone on the first screen, and spiral in as it leaves. */
  function drawCoins(p, now) {
    const near = clamp(1 - p * 1.6);
    root.classList.toggle("orbit", near > 0);
    if (!near || !poses.start) return;
    const home = poses.start;
    const turn = (calm ? 0.4 : now / 5200) + (1 - near) * 3;
    const rx = unit * (view.wide ? 33 : 24) * near;
    coins.forEach((coin, i) => {
      const a = turn + (i / coins.length) * Math.PI * 2;
      const depth = Math.sin(a);
      const close = 1 / (1 - depth * 0.24); // nearer coins are bigger and further out
      const x = home.x + Math.cos(a) * rx * close;
      const y = home.y - (view.wide ? 0 : unit * 14) - Math.cos(a) * unit * 9 * near + depth * unit * 8 * near;
      coin.style.transform = `translate(${x.toFixed(1)}px, ${y.toFixed(1)}px) perspective(500px) rotateY(${(Math.cos(a) * 48).toFixed(1)}deg) scale(${(near * close * 0.92).toFixed(3)})`;
      coin.style.zIndex = depth > 0 ? 3 : 1;
      if (!lite) coin.style.filter = `brightness(${(0.8 + depth * 0.2).toFixed(2)})`;
    });
  }

  addEventListener("pointermove", (e) => {
    if (e.pointerType !== "mouse" || calm) return;
    tilt.tx = e.clientX / innerWidth - 0.5;
    tilt.ty = e.clientY / innerHeight - 0.5;
  });

  return {
    main, left, right, size, draw,
    /** Where the three phones stand while syncing, from the middle of the stage. */
    places: () => [-1, 0, 1].map((d) => ({ x: poses.sync.x + d * fan.x * stand.to.spread, y: poses.sync.y, w: 37.8 * unit * (d ? fan.s : poses.sync.s), h: 81.8 * unit * (d ? fan.s : poses.sync.s) })),
    stand: (spread, turn = [0, 0, 0]) => { stand.to = { spread, turn }; },
    has: (i) => !!poses[names[i]],
  };
}
