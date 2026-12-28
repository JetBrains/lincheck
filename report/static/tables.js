"use strict";
(() => {
  document.querySelectorAll("table.grid").forEach(table => {
    const id = table.id;
    const search = document.querySelector(`.table-filter[data-table="${id}"]`);
    const chipSets = [...document.querySelectorAll(`.chips[data-table="${id}"]`)];
    const count = document.querySelector(`[data-count="${id}"]`);
    const rows = [...table.tBodies[0].rows];
    const text = rows.map(r => r.textContent.toLowerCase());
    function apply() {
      const terms = (search ? search.value : "").toLowerCase().split(/\s+/).filter(Boolean);
      const wanted = chipSets.map(set => [set.dataset.col,
        [...set.querySelectorAll("button[aria-pressed=true]")].map(b => b.dataset.v)]);
      let shown = 0;
      rows.forEach((r, i) => {
        const ok = terms.every(t => text[i].includes(t)) &&
          wanted.every(([col, values]) => !values.length || values.includes(r.dataset[col]));
        r.hidden = !ok;
        shown += ok ? 1 : 0;
      });
      if (count) count.textContent = `${shown} of ${rows.length}`;
    }
    if (search) search.addEventListener("input", apply);
    chipSets.forEach(set => set.querySelectorAll("button").forEach(b => {
      b.setAttribute("aria-pressed", "false");
      b.addEventListener("click", () => { b.setAttribute("aria-pressed", String(b.getAttribute("aria-pressed") !== "true")); apply(); });
    }));
    apply();
  });
})();
