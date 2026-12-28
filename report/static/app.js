"use strict";
(() => {
  const D = JSON.parse(document.getElementById("data").textContent);
  const SEV = ["critical", "high", "medium", "low"];
  const MODEL = {"interleaving": "Interleaving", "single-thread": "Single thread",
                 "relaxed-x86": "Relaxed memory, x86", "relaxed-arm": "Relaxed memory, Arm"};
  const CLASSIC = {found: "Finds it", missed: "Passes", other: "Not run, timeout, error"};
  const KNOWN = {new: "Not known upstream", known: "Known upstream"};
  const CHK = {FAIL: "fails", PASS: "passes", TIMEOUT: "timeout", ERROR: "error"};
  const clusters = Object.fromEntries(D.clusters.map(c => [c.id, c]));
  const repos = Object.fromEntries(D.repos.map(r => [r.slug, r]));
  const bugsOf = {};
  D.bugs.forEach(b => (bugsOf[b.slug] = bugsOf[b.slug] || []).push(b));
  const FACETS = ["classic", "model", "sev", "cause", "known"];
  const defaults = {q: "", group: "repo", classic: "", model: "", sev: "", cause: "", known: "", top100: false, empty: false};
  let state = readHash();

  const $ = id => document.getElementById(id);
  const esc = s => String(s).replace(/[&<>"']/g, c => ({"&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"}[c]));
  const md = s => esc(s).replace(/`([^`]+)`/g, "<code>$1</code>");
  const kstars = n => n >= 1000 ? (n / 1000).toFixed(n >= 10000 ? 0 : 1).replace(/\.0$/, "") + "k" : String(n);

  function readHash() {
    const s = {...defaults};
    for (const [k, v] of new URLSearchParams(location.hash.slice(1))) {
      if (k === "top100" || k === "empty") s[k] = v === "1";
      else if (k in s) s[k] = v;
    }
    return s;
  }

  function writeHash() {
    const p = new URLSearchParams();
    for (const k in state) {
      const v = state[k];
      if (typeof v === "boolean") { if (v) p.set(k, "1"); }
      else if (v !== defaults[k]) p.set(k, v);
    }
    const h = p.toString();
    history.replaceState(null, "", h ? "#" + h : location.pathname + location.search);
  }

  const classicOf = b => b.c === "FAIL" ? "found" : b.c === "PASS" ? "missed" : "other";
  const value = {classic: classicOf, model: b => b.model, sev: b => b.sev, cause: b => b.cause, known: b => b.known ? "known" : "new"};

  function queryMatch(b) {
    if (!state.q) return true;
    const hay = `${b.id} ${b.title} ${b.struct} ${repos[b.slug].repo} ${b.slug}`.toLowerCase();
    return state.q.toLowerCase().split(/\s+/).filter(Boolean).every(t => hay.includes(t));
  }

  function matches(b, except) {
    if (!queryMatch(b)) return false;
    if (state.top100 && !repos[b.slug].rank) return false;
    return FACETS.every(f => f === except || !state[f] || value[f](b) === state[f]);
  }

  // ---- totals -------------------------------------------------------------------------------------------
  function tiles(bugs) {
    const repoCount = new Set(bugs.map(b => b.slug)).size;
    const scope = state.top100 ? D.repos.filter(r => r.rank).length : D.repos.length;
    const found = bugs.filter(b => b.c === "FAIL").length;
    const pct = n => bugs.length ? ` (${Math.round(100 * n / bugs.length)}%)` : "";
    const items = [
      [bugs.length, bugs.length === D.bugs.length ? "bugs" : `of ${D.bugs.length} bugs`],
      [repoCount, `of ${scope} repositories have bugs`],
      [found, `found by the classic checker${pct(found)}`],
      [bugs.length - found, "not found by it"],
      [bugs.filter(b => b.sev === "critical").length, "critical"],
      [bugs.filter(b => b.known).length, "known upstream"],
    ];
    $("tiles").innerHTML = items.map(([n, l]) => `<div class="tile"><span class="tile-n">${n}</span><span class="tile-l">${esc(l)}</span></div>`).join("");
  }

  // ---- facets: bar charts that filter --------------------------------------------------------------------
  const tip = document.createElement("div");
  tip.className = "tip";
  document.body.appendChild(tip);

  function facet(key, keys, label, opts = {}) {
    const rows = Object.fromEntries(keys.map(k => [k, {found: 0, missed: 0, other: 0}]));
    D.bugs.filter(b => matches(b, key)).forEach(b => { const r = rows[value[key](b)]; if (r) r[classicOf(b)]++; });
    let list = keys.map(k => ({key: k, ...rows[k], total: rows[k].found + rows[k].missed + rows[k].other}));
    if (opts.sort) list.sort((a, b) => b.total - a.total);
    const max = Math.max(1, ...list.map(r => r.total));
    $("f-" + key).innerHTML = list.map(r => {
      const seg = (cls, v) => v ? `<span class="seg ${cls}" style="width:${(100 * v / max).toFixed(2)}%"></span>` : "";
      const bar = key === "classic" ? seg(r.key, r.total) : seg("found", r.found) + seg("missed", r.missed) + seg("other", r.other);
      const val = key === "classic" ? `${r.total}` : `${r.found}<span class="muted"> / ${r.total}</span>`;
      const name = label(r.key);
      return `<button type="button" role="listitem" class="bar-row${state[key] === r.key ? " sel" : ""}${r.total ? "" : " zero"}"
        data-k="${esc(r.key)}" aria-pressed="${state[key] === r.key}"
        data-tip="${esc(`<b>${esc(name)}</b><br>${r.total} bugs: classic finds ${r.found}, passes ${r.missed}, not run, timeout or error ${r.other}`)}">
        <span class="bar-label">${opts.dot ? `<i class="dot sev-${r.key}"></i>` : ""}${esc(name)}</span>
        <span class="bar-track">${bar}</span><span class="bar-val">${val}</span></button>`;
    }).join("");
  }

  function facets() {
    facet("classic", Object.keys(CLASSIC), k => CLASSIC[k]);
    facet("model", Object.keys(MODEL), k => MODEL[k]);
    facet("sev", SEV, k => k, {dot: true});
    facet("cause", D.clusters.map(c => c.id), k => clusters[k].name, {sort: true});
    facet("known", Object.keys(KNOWN), k => KNOWN[k]);
  }

  // ---- list ----------------------------------------------------------------------------------------------
  function chk(b) {
    return `<span class="chk">${[["C", "classic", b.c], ["S", "sc", b.s], ["J", "jmm", b.j]].map(([l, n, v]) =>
      `<b class="ck ${v || ""}" title="${n}: ${CHK[v] || "not run"}">${l}</b>`).join("")}</span>`;
  }

  function row(b, withRepo, withCause = true) {
    const r = repos[b.slug];
    const sub = [withRepo ? esc(r.repo) : "", b.struct ? `<span class="mono">${esc(b.struct)}</span>` : "",
                 withCause && clusters[b.cause] ? esc(clusters[b.cause].name) : "", b.known ? `<span class="known">known upstream</span>` : ""]
      .filter(Boolean).join('<span class="sep">·</span>');
    return `<a class="bug" href="bugs/${b.id}.html">
      <span class="b-sev" title="${b.sev}"><i class="dot sev-${b.sev}"></i><span>${b.sev}</span></span>
      <span class="b-id">${b.id}</span>
      <span class="b-main"><span class="b-title" title="${esc(b.title)}">${md(b.title)}</span><span class="b-sub">${sub}</span></span>
      ${chk(b)}</a>`;
  }

  function repoHead(r, shown, total) {
    const [owner, name] = r.repo.split("/");
    const meta = [r.lang, /^[0-9a-f]{10}$/.test(r.version) ? "@" + r.version : r.version, r.rank ? `top 100 #${r.rank}` : ""].filter(Boolean).map(esc).join('<span class="sep">·</span>');
    const count = total ? (shown === total ? `${total} bug${total > 1 ? "s" : ""}` : `${shown} of ${total}`) : "no bugs";
    return `<div class="repo-h"><span class="r-stars" title="${r.stars.toLocaleString()} stars">★ ${kstars(r.stars)}</span>
      <a class="r-name" href="https://github.com/${esc(r.repo)}">${esc(owner)}/<b>${esc(name)}</b></a>
      <span class="r-meta">${meta}</span><span class="r-count${total ? "" : " none"}">${count}</span></div>`;
  }

  function group(head, items, withRepo, cls = "", withCause = true) {
    return `<section class="group ${cls}">${head}${items.map(b => row(b, withRepo, withCause)).join("")}</section>`;
  }

  function list(bugs) {
    const out = [];
    if (state.group === "repo") {
      const facetsOff = FACETS.every(f => !state[f]);
      for (const r of D.repos) {
        if (state.top100 && !r.rank) continue;
        const all = bugsOf[r.slug] || [];
        const shown = all.filter(b => matches(b));
        if (shown.length) out.push(group(repoHead(r, shown.length, all.length), shown, false));
        else if (state.empty && !all.length && facetsOff &&
                 (!state.q || `${r.repo} ${r.slug}`.toLowerCase().includes(state.q.toLowerCase()))) {
          out.push(group(repoHead(r, 0, 0), [], false, "empty"));
        }
      }
    } else if (state.group === "cause") {
      D.clusters.map(c => ({c, items: bugs.filter(b => b.cause === c.id)})).filter(g => g.items.length)
        .sort((a, b) => b.items.length - a.items.length)
        .forEach(g => out.push(group(`<div class="group-h"><span class="g-name">${esc(g.c.name)}</span>
          <span class="g-def">${esc(g.c.definition)}</span><span class="r-count">${g.items.length}</span></div>`, g.items, true, "", false)));
    } else if (state.group === "sev") {
      SEV.map(s => ({s, items: bugs.filter(b => b.sev === s)})).filter(g => g.items.length)
        .forEach(g => out.push(group(`<div class="group-h"><span class="g-name"><i class="dot sev-${g.s}"></i>${g.s}</span>
          <span class="r-count">${g.items.length}</span></div>`, g.items, true)));
    } else {
      out.push(group("", bugs, true));
    }
    $("list").innerHTML = out.join("") || `<p class="empty-note">No bug matches these filters.</p>`;
  }

  function activeFilters() {
    const names = {classic: k => "classic: " + CLASSIC[k].toLowerCase(), model: k => MODEL[k], sev: k => k,
                   cause: k => clusters[k].name, known: k => KNOWN[k]};
    const chips = FACETS.filter(f => state[f]).map(f => `<button type="button" data-clear="${f}">${esc(names[f](state[f]))} ✕</button>`);
    if (state.q) chips.unshift(`<button type="button" data-clear="q">“${esc(state.q)}” ✕</button>`);
    if (state.top100) chips.push(`<button type="button" data-clear="top100">top 100 ✕</button>`);
    if (chips.length > 1) chips.push(`<button type="button" class="clear-all" data-clear="all">clear all</button>`);
    $("active").innerHTML = chips.join("");
  }

  function update() {
    const bugs = D.bugs.filter(b => matches(b));
    tiles(bugs);
    facets();
    list(bugs);
    activeFilters();
    $("q").value = state.q;
    document.querySelectorAll(".seg[data-key] button").forEach(btn =>
      btn.setAttribute("aria-pressed", String(state[btn.closest(".seg").dataset.key] === btn.dataset.v)));
    $("top100").checked = state.top100;
    $("empty").checked = state.empty;
    $("empty").disabled = state.group !== "repo";
    $("count").textContent = `${bugs.length} bug${bugs.length === 1 ? "" : "s"}`;
    writeHash();
  }

  $("q").addEventListener("input", e => { state.q = e.target.value.trim(); update(); });
  document.querySelectorAll(".seg[data-key] button").forEach(btn => btn.addEventListener("click", () => {
    state[btn.closest(".seg").dataset.key] = btn.dataset.v; update();
  }));
  $("top100").addEventListener("change", e => { state.top100 = e.target.checked; update(); });
  $("empty").addEventListener("change", e => { state.empty = e.target.checked; update(); });
  $("active").addEventListener("click", e => {
    const k = e.target.closest("[data-clear]")?.dataset.clear;
    if (!k) return;
    if (k === "all") state = {...defaults, group: state.group, empty: state.empty};
    else state[k] = defaults[k];
    update();
  });
  for (const key of FACETS) {
    const el = $("f-" + key);
    el.addEventListener("click", e => {
      const btn = e.target.closest(".bar-row");
      if (btn) { state[key] = state[key] === btn.dataset.k ? "" : btn.dataset.k; update(); }
    });
    el.addEventListener("mousemove", e => {
      const btn = e.target.closest(".bar-row");
      if (!btn) { tip.style.opacity = 0; return; }
      tip.innerHTML = btn.dataset.tip;
      tip.style.opacity = 1;
      tip.style.left = Math.min(e.clientX + 14, innerWidth - tip.offsetWidth - 8) + "px";
      tip.style.top = (e.clientY + 16) + "px";
    });
    el.addEventListener("mouseleave", () => { tip.style.opacity = 0; });
  }
  addEventListener("keydown", e => {
    if (e.key === "/" && document.activeElement !== $("q")) { e.preventDefault(); $("q").focus(); }
    if (e.key === "Escape" && document.activeElement === $("q")) { state.q = ""; update(); $("q").blur(); }
  });
  document.querySelector(".facets-toggle").addEventListener("click", e => {
    e.currentTarget.setAttribute("aria-expanded", $("facets").classList.toggle("open"));
  });
  addEventListener("hashchange", () => { state = readHash(); update(); });
  update();
})();
