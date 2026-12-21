// The comparison. On a phone it shows Checksum beside one other app at a time.

import { $$ } from "./util.js";

export default function compare({ section }) {
  const table = section.querySelector("table");
  $$("tbody tr", table).forEach((row, i) => row.style.setProperty("--i", i));
  return {
    ms: [4200, 4200, 4200, 4200],
    show(i) { table.dataset.app = i; },
  };
}
